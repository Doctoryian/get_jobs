package com.getjobspreview;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.net.CookieManager;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

public final class DesktopSettingsIntegration {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SETTINGS = "/api/desktop/settings";
    private static final String CHECK = "/api/desktop/update/check";
    private static final String DISMISS = "/api/desktop/update/dismiss";
    private static int cases;

    public static void main(String[] args) throws Exception {
        run("close choice and opt-in persist across process lifetimes", DesktopSettingsIntegration::preferences);
        run("a malformed file fails closed without losing manual checking", DesktopSettingsIntegration::invalidPreferences);
        run("manual check does not opt in or produce an automatic reminder", DesktopSettingsIntegration::manual);
        run("offline results are distinct and manual retry drops stale update links", DesktopSettingsIntegration::offlineRetry);
        run("multiple manual requests share the same in-flight check", DesktopSettingsIntegration::coalesced);
        run("startup and periodic checks retain one reminder per version after restart", DesktopSettingsIntegration::automatic);
        run("opting out cancels an active automatic check without losing manual check", DesktopSettingsIntegration::cancelAutomatic);
        run("unknown versions never contact the provider", DesktopSettingsIntegration::unknownVersion);
        run("desktop settings are protected by real loopback and session checks", DesktopSettingsIntegration::httpBoundary);
        run("regular preview does not expose desktop settings", DesktopSettingsIntegration::normalPreview);
        System.out.printf("Desktop settings: %d passed, 0 failed%n", cases);
    }

    private static void preferences() throws Exception {
        var file = data("preferences");
        var calls = new AtomicInteger();
        try (var state = state(file, "2.0.4", new AtomicInteger(), "[]", Duration.ofHours(1), calls)) {
            require(!state.snapshot().autoCheck() && state.snapshot().closeAction() == DesktopPreferences.CloseAction.ASK,
                    "clean install starts with both settings in safe defaults");
            state.changeSettings(null, DesktopPreferences.CloseAction.TRAY);
            state.setTrayAvailable(true);
            require(state.snapshot().trayAvailable(), "desktop tray capability is reflected");
            state.changeSettings(true, null);
        }
        try (var state = state(file, "2.0.4", new AtomicInteger(), "[]", Duration.ofHours(1), calls)) {
            require(state.snapshot().autoCheck() && state.snapshot().closeAction() == DesktopPreferences.CloseAction.TRAY,
                    "the two user preferences reopen together");
            state.changeSettings(false, DesktopPreferences.CloseAction.EXIT);
        }
        var reopened = DesktopPreferences.read(file);
        require(!reopened.autoCheck() && reopened.closeAction() == DesktopPreferences.CloseAction.EXIT,
                "off and exit are also persisted");
    }

    private static void invalidPreferences() throws Exception {
        var file = data("bad");
        Files.writeString(file, "autoCheck=true\ncloseAction=invalid\n");
        var calls = new AtomicInteger();
        try (var state = state(file, "2.0.4", calls, "[]", Duration.ofMillis(50), new AtomicInteger())) {
            state.start();
            require(!state.snapshot().autoCheck() && state.snapshot().closeAction() == DesktopPreferences.CloseAction.ASK
                    && state.snapshot().preferenceError() != null, "bad preferences report a safe fallback");
            require(calls.get() == 0, "invalid preferences do not start a request");
            state.manualCheck();
            await(() -> state.snapshot().updateStatus() == DesktopUpdateService.Status.CURRENT);
            require(calls.get() == 1, "manual operation still works");
        }
    }

    private static void manual() throws Exception {
        var calls = new AtomicInteger();
        var notices = new AtomicInteger();
        try (var state = state(data("manual"), "2.0.4", calls, release("2.0.5"), Duration.ofHours(1), notices)) {
            state.start();
            require(calls.get() == 0, "starting with checking off makes no request");
            state.manualCheck();
            await(() -> state.snapshot().updateStatus() == DesktopUpdateService.Status.AVAILABLE);
            var view = state.snapshot();
            require("2.0.4".equals(view.version()) && "trial".equals(view.channel()), "version and channel come from the package");
            require("2.0.5".equals(view.latestVersion()) && view.releasePage().endsWith("/v2.0.5-trial"),
                    "a manual check points to the fixed release page without running anything");
            require(!view.autoCheck() && notices.get() == 0 && view.noticeVersion() == null && calls.get() == 1,
                    "a manual check neither opts in nor raises a background notice");
        }
    }

    private static void automatic() throws Exception {
        var file = data("automatic");
        DesktopPreferences.write(file, new DesktopPreferences(true, DesktopPreferences.CloseAction.TRAY, null));
        var calls = new AtomicInteger();
        var notices = new AtomicInteger();
        try (var state = state(file, "2.0.4", calls, release("2.0.5"), Duration.ofMillis(100), notices)) {
            state.start();
            await(() -> notices.get() == 1 && calls.get() >= 2 && "2.0.5".equals(state.snapshot().noticeVersion()));
            state.dismissNotice("2.0.5");
            require(state.snapshot().noticeVersion() == null && "2.0.5".equals(state.snapshot().latestVersion()),
                    "later hides the notification but does not hide the newer version in Settings");
        }
        var reopened = new AtomicInteger();
        try (var state = state(file, "2.0.4", reopened, release("2.0.5"), Duration.ofMillis(100), notices)) {
            state.start();
            await(() -> reopened.get() >= 2 && "2.0.5".equals(state.snapshot().latestVersion()));
            require(notices.get() == 1 && state.snapshot().noticeVersion() == null, "the same version is not announced again");
        }
    }

    private static void offlineRetry() throws Exception {
        var calls = new AtomicInteger();
        var feed = new DesktopReleaseCheck((request, timeout) -> {
            require(!SwingUtilities.isEventDispatchThread(), "release IO does not run on the Swing thread");
            return switch (calls.incrementAndGet()) {
                case 1 -> release("2.0.5").getBytes(StandardCharsets.UTF_8);
                case 2 -> throw new IOException("offline fixture");
                default -> new byte[]{'[', ']'};
            };
        });
        try (var state = new DesktopUpdateService("2.0.4", data("offline"), feed, Clock.systemUTC(),
                Duration.ofHours(1), update -> {})) {
            SwingUtilities.invokeAndWait(state::manualCheck);
            await(() -> state.snapshot().updateStatus() == DesktopUpdateService.Status.AVAILABLE);
            state.manualCheck();
            await(() -> state.snapshot().updateStatus() == DesktopUpdateService.Status.FAILED);
            require(state.snapshot().releasePage() == null && state.snapshot().checkedAt() != null,
                    "failure does not keep a stale download link or masquerade as up to date");
            state.manualCheck();
            await(() -> state.snapshot().updateStatus() == DesktopUpdateService.Status.CURRENT);
            require(calls.get() == 3, "the subsequent manual request succeeds");
        }
    }

    private static void coalesced() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var feed = new DesktopReleaseCheck((request, timeout) -> {
            calls.incrementAndGet();
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("fixture wasn't released");
            return new byte[]{'[', ']'};
        });
        try (var state = new DesktopUpdateService("2.0.4", data("coalesce"), feed, Clock.systemUTC(),
                Duration.ofHours(1), update -> {})) {
            state.manualCheck();
            require(entered.await(5, TimeUnit.SECONDS), "check reached the feed");
            require(state.manualCheck().updateStatus() == DesktopUpdateService.Status.CHECKING, "second action shares state");
            release.countDown();
            await(() -> state.snapshot().updateStatus() == DesktopUpdateService.Status.CURRENT);
            require(calls.get() == 1, "one provider request");
        }
    }

    private static void cancelAutomatic() throws Exception {
        var file = data("cancel");
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var trips = new AtomicInteger();
        var feed = new DesktopReleaseCheck((request, timeout) -> {
            if (trips.incrementAndGet() == 1) {
                started.countDown();
                try {
                    Thread.sleep(Duration.ofSeconds(8));
                } catch (InterruptedException problem) {
                    interrupted.countDown();
                    throw problem;
                }
            }
            return new byte[]{'[', ']'};
        });
        try (var state = new DesktopUpdateService("2.0.4", file, feed, Clock.systemUTC(), Duration.ofHours(1), available -> {})) {
            state.start();
            state.changeSettings(true, null);
            require(started.await(5, TimeUnit.SECONDS), "opt-in starts an automatic request");
            state.changeSettings(false, null);
            require(interrupted.await(5, TimeUnit.SECONDS), "turning it off cancels the automatic request");
            state.manualCheck();
            await(() -> state.snapshot().updateStatus() == DesktopUpdateService.Status.CURRENT && trips.get() == 2);
            require(!DesktopPreferences.read(file).autoCheck(), "opt-out survives restart");
        }
    }

    private static void unknownVersion() throws Exception {
        var calls = new AtomicInteger();
        try (var state = state(data("unknown"), "dev", calls, "[]", Duration.ofMillis(25), new AtomicInteger())) {
            state.start();
            state.changeSettings(true, null);
            require(state.manualCheck().updateStatus() == DesktopUpdateService.Status.UNAVAILABLE && calls.get() == 0,
                    "an unknown installed version cannot produce network traffic");
        }
    }

    private static void httpBoundary() throws Exception {
        var file = data("http");
        var calls = new AtomicInteger();
        String key = UUID.randomUUID().toString();
        try (var state = state(file, "2.0.4", calls, release("2.0.5"), Duration.ofHours(1), new AtomicInteger());
             var app = LocalPreviewApplication.openPackaged(file.resolveSibling("test.sqlite"), 0, key, ZoneOffset.UTC, state);
             var browser = browser()) {
            state.start();
            String base = "http://127.0.0.1:" + app.getWebServer().getPort();
            request(browser, base, SETTINGS, "GET", null, null, 401);
            request(browser, base, CHECK, "POST", base, null, 401);
            request(browser, base, "/api/ai/providers", "GET", null, null, 401);
            request(browser, base, "/api/notify/config", "GET", null, null, 401);
            var health = request(browser, base, "/api/health", "GET", null, null, 200);
            require("UP".equals(health.path("status").asText()) && "desktop".equals(health.path("mode").asText()),
                    "desktop health endpoint reports UP in desktop mode");
            request(browser, base, "/api/local-access/session", "POST", base, "{\"code\":\"" + key + "\"}", 200);
            request(browser, base, SETTINGS, "PUT", "https://fixture.invalid", "{\"autoCheck\":true}", 403);
            request(browser, base, CHECK, "POST", "https://fixture.invalid", null, 403);
            request(browser, base, "/api/ai/providers", "PUT", "https://fixture.invalid", "{\"provider\":\"deepseek\"}", 403);
            request(browser, base, SETTINGS, "PUT", base, "{\"closeAction\":\"erase\"}", 400);
            request(browser, base, SETTINGS, "PUT", base, "{\"autoCheck\":\"true\"}", 400);
            request(browser, base, SETTINGS, "PUT", base, "{\"releasePage\":\"https://fixture.invalid\"}", 400);
            request(browser, base, SETTINGS, "PUT", base, "{\"autoCheck\":null}", 400);
            require(!Files.exists(file) && calls.get() == 0, "rejected requests have no effect");
            var status = request(browser, base, SETTINGS, "PUT", base, "{\"closeAction\":\"TRAY\"}", 200);
            require("TRAY".equals(status.path("closeAction").asText()), "authorized update is durable");
            request(browser, base, CHECK, "POST", base, null, 200);
            await(() -> state.snapshot().updateStatus() == DesktopUpdateService.Status.AVAILABLE);
            var view = request(browser, base, SETTINGS, "GET", null, null, 200);
            require(view.path("releasePage").asText().endsWith("/v2.0.5-trial"), "API reports only validated official URL");
            require(!view.toString().contains(key) && !view.toString().contains("test.sqlite"), "state does not expose access or job data");
            request(browser, base, DISMISS, "POST", base, "{\"version\":\"invalid\"}", 400);

            var providers = request(browser, base, "/api/ai/providers", "GET", null, null, 200);
            require(providers.path("success").asBoolean() && providers.path("providers").isArray() && !providers.path("providers").isEmpty(),
                    "desktop exposes AI providers list after local authorization");
            var savedProvider = request(browser, base, "/api/ai/providers", "PUT", base,
                    "{\"provider\":\"deepseek\",\"baseUrl\":\"https://api.deepseek.com/v1\",\"model\":\"deepseek-chat\",\"apiKey\":\"fixture-desktop-key-987654\",\"activate\":\"true\"}", 200);
            require(savedProvider.path("success").asBoolean()
                    && "deepseek".equals(savedProvider.path("activeProvider").asText())
                    && !savedProvider.toString().contains("fixture-desktop-key-987654"),
                    "desktop saves AI provider durably without echoing secrets");
            require(!savedProvider.path("providers").get(0).path("apiKeyUpdatedAt").asText().isBlank(),
                    "portable repository records the time, never the key");
            request(browser, base, "/api/ai/providers/test", "POST", base,
                    "{\"provider\":\"deepseek\",\"baseUrl\":\"http://127.0.0.1:1/v1\"}", 400);
            var database = app.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
            database.execute("CREATE TRIGGER reject_key BEFORE UPDATE ON gj_desktop_config "
                    + "WHEN NEW.config_value='fixture-reject' BEGIN SELECT RAISE(ABORT, 'fixture rollback'); END");
            request(browser, base, "/api/ai/providers", "PUT", base,
                    "{\"provider\":\"deepseek\",\"model\":\"changed\",\"apiKey\":\"fixture-reject\"}", 500);
            require("deepseek-chat".equals(database.queryForObject(
                    "SELECT config_value FROM gj_desktop_config WHERE config_key='AI_DEEPSEEK_MODEL'", String.class)),
                    "portable transaction rolls back failed key change");
            var savedContent = request(browser, base, "/api/ai/config", "POST", base,
                    "{\"introduce\":\"后端开发\",\"prompt\":\"按岗位生成要点\"}", 200);
            require(savedContent.path("success").asBoolean() && "后端开发".equals(savedContent.path("data").path("introduce").asText()),
                    "desktop saves AI strategy content durably");
            var notifyView = request(browser, base, "/api/notify/config", "GET", null, null, 200);
            require(notifyView.path("success").asBoolean() && notifyView.path("data").isObject(),
                    "desktop exposes unified notification settings after local authorization");
            var savedNotify = request(browser, base, "/api/notify/config", "PUT", base,
                    "{\"feishuEnabled\":true,\"feishuWebhook\":\"https://open.feishu.cn/open-apis/bot/v2/hook/fixture-demo\"}", 200);
            require(savedNotify.path("success").asBoolean()
                    && savedNotify.path("data").path("feishuConfigured").asBoolean()
                    && !savedNotify.toString().contains("fixture-demo"),
                    "desktop saves notification settings without echoing webhook secrets");
        }
    }

    private static void normalPreview() throws Exception {
        var file = data("normal");
        String key = UUID.randomUUID().toString();
        try (var app = LocalPreviewApplication.open(file.resolveSibling("test.sqlite"), 0, key, ZoneOffset.UTC);
             var browser = browser()) {
            String base = "http://127.0.0.1:" + app.getWebServer().getPort();
            request(browser, base, "/api/local-access/session", "POST", base, "{\"code\":\"" + key + "\"}", 200);
            request(browser, base, SETTINGS, "GET", null, null, 404);
        }
    }

    private static HttpClient browser() {
        return HttpClient.newBuilder().proxy(ProxySelector.of(null)).cookieHandler(new CookieManager()).build();
    }

    private static JsonNode request(HttpClient browser, String base, String route, String method,
                                    String origin, String value, int status) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + route)).timeout(Duration.ofSeconds(8));
        if (origin != null) request.header("Origin", origin);
        if (value != null) request.header("Content-Type", "application/json");
        request.method(method, value == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(value));
        var reply = browser.send(request.build(), HttpResponse.BodyHandlers.ofString());
        require(reply.statusCode() == status, method + " " + route + " expected " + status + " got " + reply.statusCode());
        require(reply.headers().firstValue("Cache-Control").orElse("").contains("no-store"), "desktop state cannot be cached");
        return status == 200 ? JSON.readTree(reply.body()) : null;
    }

    private static Path data(String label) throws IOException {
        return Files.createTempDirectory("getjob-desktop-" + label + "-").resolve("desktop-settings.properties");
    }

    private static DesktopUpdateService state(Path file, String version, AtomicInteger calls, String result,
                                              Duration interval, AtomicInteger notices) {
        return new DesktopUpdateService(version, file, new DesktopReleaseCheck((request, timeout) -> {
            calls.incrementAndGet();
            return result.getBytes(StandardCharsets.UTF_8);
        }), Clock.systemUTC(), interval, available -> notices.incrementAndGet());
    }

    private static String release(String version) {
        return """
                [{"tag_name":"v%s-trial","draft":false,"prerelease":true,"assets":[
                {"name":"GetJob-%s-windows-x64-trial.msi","state":"uploaded","size":4096}]}]
                """.formatted(version, version);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("timed out waiting for the desktop state");
            Thread.sleep(15);
        }
    }

    private static void require(boolean value, String detail) {
        if (!value) throw new AssertionError(detail);
    }

    private static void run(String label, Case test) throws Exception {
        test.run();
        System.out.println("PASS " + label);
        cases++;
    }

    @FunctionalInterface
    private interface Case {
        void run() throws Exception;
    }
}
