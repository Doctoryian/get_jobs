package com.getjobs.application.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.getjobs.application.controller.AiConfigController;
import com.getjobs.application.controller.BossConfigController;
import com.getjobs.application.controller.BossController;
import com.getjobs.application.controller.CompanyDossierController;
import com.getjobs.application.controller.ConfigController;
import com.getjobs.application.controller.CookieController;
import com.getjobs.application.controller.HealthController;
import com.getjobs.application.controller.JevReviewController;
import com.getjobs.application.controller.NotificationController;
import com.getjobs.application.controller.ResumeMatchController;
import com.getjobs.application.service.ScheduledDeliveryService;
import com.getjobs.worker.service.JobStartGate;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.mapper.ConfigMapper;
import com.getjobs.application.mapper.JobMatchCandidateMapper;
import com.getjobs.application.service.AiService;
import com.getjobs.application.service.AiProviderSettings;
import com.getjobs.application.service.BossResumeImageService;
import com.getjobs.application.service.CompanyDossierService;
import com.getjobs.application.service.ConfigService;
import com.getjobs.application.service.CookieService;
import com.getjobs.application.service.JevReviewService;
import com.getjobs.application.service.NotificationService;
import com.getjobs.application.service.ResumeMatchService;
import org.apache.catalina.connector.Connector;
import org.apache.coyote.AbstractProtocol;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.web.embedded.tomcat.TomcatWebServer;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.imageio.ImageIO;
import javax.sql.DataSource;
import java.awt.image.BufferedImage;
import java.net.CookieManager;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class LocalAccessIntegration {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SESSION = "/api/local-access/session";
    private static final String CONFIG = "/api/config";
    private static final String PROVIDERS = "/api/ai/providers";
    private static final String REGISTRY = "/api/company/registry-config";
    private static final String JEV = "/api/match/jev";
    private static final String NOTIFY = "/api/notify/config";
    private static final String COOKIE = "/api/cookie?platform=boss";
    private static final String RESUME = "/api/boss/config/resume-image/content";
    private static final String STREAM = "/api/boss/stream";
    private static final String SYNTHETIC_VALUE = "fixture-value-not-a-credential-Z9Y8X7";
    private static final String SYNTHETIC_CLAWBOT_BOT_ID = "fixture-bot@example.invalid";
    private static final String SYNTHETIC_CLAWBOT_USER_ID = "fixture-user@example.invalid";
    private static int passed;

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("getjobs-access-fixture-");
        String code = UUID.randomUUID().toString();
        try {
            ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", temp.resolve("resume.png").toFile());
            verifyDefault(temp, code);
            verifyDevAndUnconfigured(temp);
            System.out.printf("Local HTTP contract: %d passed, 0 failed%n", passed);
        } finally {
            Files.deleteIfExists(temp.resolve("resume.png"));
            Files.deleteIfExists(temp.resolve("config.sqlite"));
            Files.deleteIfExists(temp);
        }
    }

    private static ServletWebServerApplicationContext start(Path folder, String code, boolean dev) {
        return (ServletWebServerApplicationContext) SpringApplication.run(Fixture.class,
                "--server.port=0", "--getjobs.static.port=0", "--getjobs.local-access.code=" + code,
                "--getjobs.local-access.dev-proxy-enabled=" + dev,
                "--getjobs.notify.allow-loopback-override=true",
                "--spring.profiles.active=local-access-test", "--spring.mvc.async.request-timeout=2s",
                "--fixture.directory=" + folder, "--logging.file.name=", "--spring.main.banner-mode=off",
                "--logging.level.root=ERROR", "--spring.output.ansi.enabled=never", "--mybatis-plus.global-config.banner=false");
    }

    private static void verifyDefault(Path folder, String code) throws Exception {
        try (var context = start(folder, code, false);
             var anonymous = client();
             var browser = client()) {
            var tomcat = (TomcatWebServer) context.getWebServer();
            Connector[] connectors = tomcat.getTomcat().getService().findConnectors();
            check(connectors.length == 2 && Arrays.stream(connectors).allMatch(connector ->
                    ((AbstractProtocol<?>) connector.getProtocolHandler()).getAddress().getHostAddress().equals("127.0.0.1")),
                    "both Tomcat connectors bind to IPv4 loopback");
            String base = "http://127.0.0.1:" + tomcat.getPort();
            String secondary = "http://127.0.0.1:" + Arrays.stream(connectors).mapToInt(Connector::getLocalPort)
                    .filter(port -> port != tomcat.getPort()).findFirst().orElseThrow();

            ConfigService config = context.getBean(ConfigService.class);
            for (String key : new String[]{"API_KEY", "BASE_URL", "MODEL", "HOOK_URL", "AI_DEEPSEEK_BASE_URL",
                    "AI_DEEPSEEK_MODEL", "AI_DEEPSEEK_API_KEY", "NOTIFY_FEISHU_WEBHOOK", "NOTIFY_WECHAT_WEBHOOK",
                    "NOTIFY_FEISHU_APP_ID", "NOTIFY_FEISHU_APP_SECRET", "NOTIFY_FEISHU_APP_RECEIVE_ID",
                    "NOTIFY_CLAWBOT_TOKEN", "NOTIFY_CLAWBOT_TO_USER_ID", "NOTIFY_CLAWBOT_CONTEXT_TOKEN",
                    "NOTIFY_CLAWBOT_WEBHOOK", "NOTIFY_CLAWBOT_WEBHOOK_TOKEN"}) {
                if (!config.updateConfig(key, SYNTHETIC_VALUE)) throw new AssertionError("fixture seed failed");
            }
            context.getBean(CookieService.class).saveOrUpdateCookie("boss", SYNTHETIC_VALUE, "fictional platform data");

            var health = send(anonymous, base, "/api/health", "GET", null, null);
            check(health.statusCode() == 200 && health.headers().firstValue("Content-Security-Policy").orElse("").contains("script-src 'self'"),
                    "public local health with packaged browser policy");
            for (String endpoint : new String[]{CONFIG, PROVIDERS, REGISTRY, JEV + "/settings", NOTIFY, COOKIE, RESUME, STREAM, "/actuator/health",
                    "/api/notify/clawbot/qrcode-status?qrcode=demo", "/api/match/candidates?size=25"}) {
                check(send(anonymous, base, endpoint, "GET", null, null).statusCode() == 401,
                        "anonymous request denied at " + endpoint);
            }
            check(send(anonymous, base, "/api/notify/clawbot/qrcode", "POST", base, "{}").statusCode() == 401,
                    "anonymous clawbot qr request denied");
            check(send(anonymous, base, "/api/notify/clawbot/sync-session", "POST", base, "{}").statusCode() == 401,
                    "anonymous clawbot sync request denied");
            check(send(anonymous, secondary, CONFIG, "GET", null, null).statusCode() == 401, "secondary port also rejects anonymous");
            check(send(anonymous, base, CONFIG, "POST", base, "{}").statusCode() == 401, "anonymous write denied");
            check(send(anonymous, base, SESSION, "GET", null, null).body().contains("\"authorized\":false"),
                    "public session status only describes readiness");
            String codeBody = JSON.writeValueAsString(Map.of("code", code));
            check(send(browser, base, SESSION, "POST", "https://outside.invalid", codeBody).statusCode() == 403,
                    "untrusted origin cannot unlock");
            check(send(browser, base, SESSION, "POST", "http://127.0.0.1:6866", codeBody).statusCode() == 403,
                    "development origin disabled by default");
            check(send(browser, base, SESSION, "POST", base, "{\"code\":\"incorrect\"}").statusCode() == 401, "incorrect code denied");
            check(send(browser, base, SESSION, "POST", base, "{").statusCode() == 400, "malformed authorization denied");
            var grant = send(browser, base, SESSION, "POST", base, codeBody);
            String cookie = grant.headers().firstValue("Set-Cookie").orElse("");
            check(grant.statusCode() == 200 && grant.body().contains("\"authorized\":true") && !grant.body().contains(code)
                    && cookie.startsWith("GETJOBSSESSION=") && cookie.contains("HttpOnly")
                    && cookie.contains("SameSite=Strict") && cookie.contains("Path=/api"), "successful grant with private session cookie");
            check(send(anonymous, base, CONFIG, "GET", null, null).statusCode() == 401, "grant is limited to the authorizing client");
            check(send(browser, secondary, CONFIG, "GET", null, null).statusCode() == 200, "same local application on the second port");
            verifyCandidatePool(context.getBean(ResumeMatchService.class), anonymous, browser, base);

            var blockedRead = send(browser, base, CONFIG, "GET", "https://outside.invalid", null);
            check(blockedRead.statusCode() == 403 && blockedRead.headers().firstValue("Access-Control-Allow-Origin").isEmpty(),
                    "untrusted origin cannot read even with a session");
            check(send(browser, base, CONFIG, "POST", null, "{\"MODEL\":\"must-not-write\"}").statusCode() == 403
                    && SYNTHETIC_VALUE.equals(config.getConfigValue("MODEL")), "missing origin cannot write");

            JsonNode env = redacted(send(browser, base, CONFIG, "GET", null, null), "legacy configuration");
            check(env.path("data").path("apiKeyConfigured").asBoolean() && !env.path("data").has("API_KEY"), "legacy key status only");
            JsonNode single = redacted(send(browser, base, CONFIG + "/API_KEY", "GET", null, null), "legacy key");
            check(single.path("data").path("configured").asBoolean(), "single config route redacts its value");
            check(send(browser, base, CONFIG + "/AI_DEEPSEEK_API_KEY", "GET", null, null).statusCode() == 404,
                    "unlisted key is not readable through legacy route");
            check(send(browser, base, CONFIG, "POST", base, "{\"AI_PROVIDER\":\"custom\",\"MODEL\":\"unallowed\"}").statusCode() == 400
                    && SYNTHETIC_VALUE.equals(config.getConfigValue("MODEL")), "mixed write with unlisted key changes nothing");
            check(send(browser, base, CONFIG, "POST", base, "{\"BOT_IS_SEND\":\"1\"}").statusCode() == 200
                    && SYNTHETIC_VALUE.equals(config.getConfigValue("API_KEY")), "omitted legacy key stays untouched");
            check(send(browser, base, CONFIG, "POST", base, "{\"BASE_URL\":\"https://192.0.2.2/v1\",\"MODEL\":\"other\"}").statusCode() == 400
                    && send(browser, base, CONFIG + "/BASE_URL", "PUT", base, "{\"value\":\"https://192.0.2.2/v1\"}").statusCode() == 400
                    && SYNTHETIC_VALUE.equals(config.getConfigValue("BASE_URL")) && SYNTHETIC_VALUE.equals(config.getConfigValue("MODEL")),
                    "legacy paths cannot transfer an existing credential to another address");
            check(send(browser, base, CONFIG + "/API_KEY", "PUT", base, "{\"value\":\"\"}").statusCode() == 200
                    && "".equals(config.getConfigValue("API_KEY")), "explicit blank clears legacy key");

            String privateEndpoint = "https://192.0.2.1/" + SYNTHETIC_VALUE + "/v1";
            check(config.updateConfig("AI_DEEPSEEK_BASE_URL", privateEndpoint), "synthetic private address seeded");
            JsonNode providers = redacted(send(browser, base, PROVIDERS, "GET", null, null), "provider list");
            JsonNode provider = providers.path("providers").get(0);
            check(provider.path("configured").asBoolean() && !provider.has("baseUrl") && !provider.has("model")
                    && !provider.has("apiKeyMasked"), "provider response returns preset and boolean statuses only");
            JsonNode providerSave = redacted(send(browser, base, PROVIDERS, "PUT", base, "{\"provider\":\"deepseek\",\"activate\":\"true\"}"),
                    "provider write response");
            check(providerSave.path("activeProvider").asText().equals("deepseek")
                    && privateEndpoint.equals(config.getConfigValue("AI_DEEPSEEK_BASE_URL")), "provider switch preserves omitted values");
            verifySettings(anonymous, browser, base, config, context);

            JsonNode notifications = redacted(send(browser, base, NOTIFY, "GET", null, null), "notification list");
            check(notifications.path("data").path("feishuConfigured").asBoolean()
                    && notifications.path("data").path("feishuAppConfigured").asBoolean()
                    && notifications.path("data").path("clawbotConfigured").asBoolean()
                    && !notifications.path("data").has("feishuWebhook")
                    && !notifications.path("data").has("feishuAppSecret")
                    && !notifications.path("data").has("clawbotToken"),
                    "notifications expose status, not webhook or bot secrets");
            redacted(send(browser, base, NOTIFY, "PUT", base, "{\"everyN\":20}"), "notification write response");
            check(SYNTHETIC_VALUE.equals(config.getConfigValue("NOTIFY_FEISHU_WEBHOOK"))
                    && SYNTHETIC_VALUE.equals(config.getConfigValue("NOTIFY_FEISHU_APP_SECRET"))
                    && SYNTHETIC_VALUE.equals(config.getConfigValue("NOTIFY_CLAWBOT_TOKEN")),
                    "omitted webhook and bot secrets remain unchanged");
            JsonNode cleared = redacted(send(browser, base, NOTIFY, "PUT", base, "{\"feishuWebhook\":\"\"}"), "notification clear response");
            check(!cleared.path("data").path("feishuConfigured").asBoolean()
                    && cleared.path("data").path("wechatConfigured").asBoolean()
                    && cleared.path("data").path("feishuAppConfigured").asBoolean()
                    && cleared.path("data").path("clawbotConfigured").asBoolean()
                    && "".equals(config.getConfigValue("NOTIFY_FEISHU_WEBHOOK")), "explicit clear affects only that channel");

            verifyUnifiedChannels(browser, base, config);

            JsonNode cookieStatus = redacted(send(browser, base, COOKIE, "GET", null, null), "platform cookie");
            check(cookieStatus.path("data").path("configured").asBoolean() && cookieStatus.path("data").size() == 2,
                    "cookie endpoint returns no credential or metadata");
            var file = send(browser, base, RESUME, "GET", null, null);
            check(file.statusCode() == 200 && file.headers().firstValue("Content-Type").orElse("").equals("image/png")
                    && file.headers().firstValue("Cache-Control").orElse("").contains("no-store"), "authorized resume image is not cached");
            var sse = send(browser, base, STREAM, "GET", null, null);
            check(sse.statusCode() == 200 && sse.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream")
                    && sse.body().contains("event:connected"), "authorized stream delivers its initial event and closes on timeout");
        }
    }

    private static void verifySettings(HttpClient anonymous, HttpClient browser, String base,
                                       ConfigService config, ServletWebServerApplicationContext context) throws Exception {
        String probe = PROVIDERS + "/test";
        for (String path : new String[]{probe, JEV + "/test", JEV + "/settings", REGISTRY}) {
            String method = path.endsWith("/test") ? "POST" : "PUT";
            check(send(anonymous, base, path, method, base, "{}").statusCode() == 401
                    && send(browser, base, path, method, "https://outside.invalid", "{}").statusCode() == 403,
                    "unauthorized or cross-origin changes and tests blocked: " + path);
        }
        check(send(browser, base, PROVIDERS, "PUT", base, "{\"provider\":\"openai\",\"activate\":true}").statusCode() == 400
                && "deepseek".equals(config.getActiveAiProvider()), "cannot activate an incomplete provider");
        for (String key : new String[]{"", "****masked"}) {
            String switched = JSON.writeValueAsString(Map.of("provider", "deepseek", "baseUrl", "http://127.0.0.1:1/v1", "apiKey", key));
            check(send(browser, base, probe, "POST", base, switched).statusCode() == 400
                    && send(browser, base, PROVIDERS, "PUT", base, switched).statusCode() == 400,
                    "changing endpoint never reuses old or masked key");
        }
        var calls = new AtomicInteger();
        var upstream = new AtomicInteger(200);
        var correct = new AtomicReference<>(false);
        var expected = new AtomicReference<>(SYNTHETIC_VALUE);
        var catalog = new AtomicReference<>("{\"data\":[{\"id\":\"model-b\"}]}");
        var duringLookup = new AtomicReference<Runnable>();
        var mock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mock.createContext("/", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                correct.set("GET".equals(exchange.getRequestMethod()) && "/v1/models".equals(exchange.getRequestURI().toString())
                        && exchange.getRequestBody().read() == -1
                        && ("Bearer " + expected.get()).equals(exchange.getRequestHeaders().getFirst("Authorization")));
                Runnable change = duringLookup.getAndSet(null);
                if (change != null) change.run();
                int status = upstream.get();
                if (status == 200) {
                    replyJson(exchange, catalog.get());
                } else {
                    if (status == 307) exchange.getResponseHeaders().add("Location", "/never");
                    byte[] details = SYNTHETIC_VALUE.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(status, details.length);
                    exchange.getResponseBody().write(details);
                }
            }
        });
        mock.start();
        try {
            String address = "http://127.0.0.1:" + mock.getAddress().getPort() + "/v1";
            String draft = JSON.writeValueAsString(Map.of("provider", "custom", "baseUrl", address,
                    "apiKey", SYNTHETIC_VALUE, "model", "model-b", "activate", true, "verify", true));
            var result = redacted(send(browser, base, probe, "POST", base, draft), "current input test");
            check(result.path("success").asBoolean() && calls.get() == 1 && correct.get()
                    && config.getConfigValue("AI_CUSTOM_API_KEY") == null && "deepseek".equals(config.getActiveAiProvider()),
                    "test checks draft credentials with one body-free model list request and no writes");
            for (int code : new int[]{401, 402, 429, 503, 307}) {
                upstream.set(code);
                int before = calls.get();
                var rejected = send(browser, base, PROVIDERS, "PUT", base, draft);
                check(rejected.statusCode() == 502 && !rejected.body().contains(SYNTHETIC_VALUE)
                        && JSON.readTree(rejected.body()).path("message").asText().contains(Integer.toString(code))
                        && config.getConfigValue("AI_CUSTOM_API_KEY") == null && "deepseek".equals(config.getActiveAiProvider())
                        && calls.get() == before + 1, "upstream " + code + " distinguished, no retry, redirect, echo or save");
            }
            upstream.set(200);
            var missing = send(browser, base, PROVIDERS, "PUT", base, draft.replace("model-b", "other"));
            check(missing.statusCode() == 502 && missing.body().contains("MODEL_NOT_LISTED")
                    && config.getConfigValue("AI_CUSTOM_MODEL") == null, "model mismatch does not replace working configuration");
            String validCatalog = catalog.get();
            for (String invalid : new String[]{"", "not-json", "{\"error\":\"denied\",\"data\":[{\"id\":\"model-b\"}]}",
                    "{\"data\":[{\"id\":\"model-b\"},{}]}", validCatalog + "{}", " ".repeat(1_048_577)}) {
                catalog.set(invalid);
                var response = send(browser, base, PROVIDERS, "PUT", base, draft);
                check(response.statusCode() == 502 && response.body().contains("BAD_RESPONSE")
                        && config.getConfigValue("AI_CUSTOM_API_KEY") == null, "invalid catalog never activates the draft");
            }
            catalog.set(validCatalog);
            var ai = context.getBean(AiService.class);
            ai.putCachedScoreReply("fixture", "from previous service");
            var saved = redacted(send(browser, base, PROVIDERS, "PUT", base, draft), "verified activation");
            check(saved.path("verified").asBoolean() && "custom".equals(config.getActiveAiProvider())
                    && SYNTHETIC_VALUE.equals(config.getAiConfigs().get("API_KEY")) && ai.getCachedScoreReply("fixture") == null,
                    "only verified selection is committed, score cache invalidated");
            String time = saved.path("providers").get(saved.path("providers").size() - 1).path("apiKeyUpdatedAt").asText();
            check(!time.isBlank() && !saved.toString().contains(address), "timestamp available without exposing stored endpoint");
            String addressTime = saved.path("providers").get(saved.path("providers").size() - 1).path("baseUrlUpdatedAt").asText();
            expected.set("other-synthetic-draft");
            String replacement = JSON.writeValueAsString(Map.of("provider", "custom", "apiKey", expected.get(),
                    "expectedBaseUrlUpdatedAt", addressTime, "verify", true, "activate", true));
            check(!addressTime.isBlank() && send(browser, base, probe, "POST", base, replacement).statusCode() == 200
                    && correct.get() && SYNTHETIC_VALUE.equals(config.getAiConfigs().get("API_KEY")),
                    "same provider test uses the newly typed key B, still stores A");
            upstream.set(401);
            var denied = send(browser, base, PROVIDERS, "PUT", base, replacement);
            check(denied.statusCode() == 502 && correct.get() && !denied.body().contains(expected.get())
                    && SYNTHETIC_VALUE.equals(config.getAiConfigs().get("API_KEY")),
                    "failed rotation preserves the previous working credential");
            upstream.set(200);
            duringLookup.set(() -> config.writeConfig("AI_CUSTOM_MODEL", "another-window"));
            var conflict = send(browser, base, PROVIDERS, "PUT", base, replacement);
            check(conflict.statusCode() == 409 && "another-window".equals(config.getAiConfigs().get("MODEL"))
                    && SYNTHETIC_VALUE.equals(config.getAiConfigs().get("API_KEY")),
                    "a concurrent change while the catalog is loading wins; no SQLite lock held over the network");
            int before = calls.get();
            String stale = replacement.replace(addressTime, "previous-address-revision");
            check(send(browser, base, probe, "POST", base, stale).statusCode() == 409
                    && send(browser, base, PROVIDERS, "PUT", base, stale).statusCode() == 409
                    && calls.get() == before, "stale forms cannot send the new credential to a different saved gateway");
            for (String invalid : new String[]{"****masked", " ", "Bearer fixture"}) {
                var payload = JSON.writeValueAsString(Map.of("provider", "custom", "apiKey", invalid, "verify", false));
                check(send(browser, base, PROVIDERS, "PUT", base, payload).statusCode() == 400
                        && SYNTHETIC_VALUE.equals(config.getAiConfigs().get("API_KEY")), "invalid offline credential cannot appear saved");
            }
            var offline = redacted(send(browser, base, PROVIDERS, "PUT", base,
                    "{\"provider\":\"custom\",\"model\":\"offline\",\"activate\":true,\"verify\":false}"), "offline save");
            check(offline.path("verified").isBoolean() && !offline.path("verified").asBoolean() && calls.get() == before
                    && time.equals(offline.path("providers").get(offline.path("providers").size() - 1).path("apiKeyUpdatedAt").asText()),
                    "offline save does not contact service or change untouched key timestamp");
        } finally {
            mock.stop(0);
        }
        JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        jdbc.execute("CREATE TRIGGER fixture_reject BEFORE UPDATE ON config WHEN NEW.config_value = 'fixture-reject' "
                + "BEGIN SELECT RAISE(ABORT, 'fixture rollback'); END");
        var failed = send(browser, base, PROVIDERS, "PUT", base,
                "{\"provider\":\"custom\",\"model\":\"changed\",\"apiKey\":\"fixture-reject\"}");
        check(failed.statusCode() == 500 && !failed.body().contains("fixture-reject")
                && "offline".equals(config.getAiConfigs().get("MODEL")), "mid-save database failure rolls back the provider");

        String url = "https://192.0.2.1/lookup?name={company}";
        String initial = JSON.writeValueAsString(Map.of("apiUrl", url, "apiKey", SYNTHETIC_VALUE));
        var registry = redacted(send(browser, base, REGISTRY, "PUT", base, initial), "registry save");
        check(registry.at("/data/configured").asBoolean(), "registry readiness requires both URL and key");
        for (String bad : new String[]{"{\"apiUrl\":\"https://192.0.2.2/look\",\"apiHeader\":\"bad header\"}",
                JSON.writeValueAsString(Map.of("apiUrl", url, "apiHeader", "X-Registry-Key")),
                JSON.writeValueAsString(Map.of("apiUrl", url, "apiKey", "  ")),
                JSON.writeValueAsString(Map.of("apiUrl", url + "&x=" + SYNTHETIC_VALUE, "clearKey", true)),
                JSON.writeValueAsString(Map.of("apiUrl", url + "&x=%66" + SYNTHETIC_VALUE.substring(1), "apiKey", "new-fixture")),
                "{\"apiUrl\":\"https://192.0.2.2/look\"}", "{\"apiUrl\":\"https://{company}.example.invalid\",\"apiKey\":\"demo\"}"}) {
            check(send(browser, base, REGISTRY, "PUT", base, bad).statusCode() == 400
                    && url.equals(config.getConfigValue(CompanyDossierService.KEY_COMPANY_API_URL)), "failed registry input leaves address untouched");
        }
        check(send(browser, base, REGISTRY, "PUT", base,
                "{\"apiUrl\":\"https://192.0.2.2/look\",\"apiKey\":\"fixture-reject\"}").statusCode() == 500
                && url.equals(config.getConfigValue(CompanyDossierService.KEY_COMPANY_API_URL)), "registry transaction rollback");
        var cleared = redacted(send(browser, base, REGISTRY, "PUT", base,
                JSON.writeValueAsString(Map.of("apiUrl", url, "clearKey", true))), "registry clear");
        check(!cleared.at("/data/configured").asBoolean(true) && !cleared.at("/data/apiKeyConfigured").asBoolean(true),
                "explicit registry clear keeps service unconfigured");
        for (String unsafe : new String[]{"https://127.0.0.1/company", "https://{company}.example.invalid/",
                "https://192.0.2.1/?token=" + SYNTHETIC_VALUE, "https://" + SYNTHETIC_VALUE + "@192.0.2.1/"}) {
            config.writeConfig(CompanyDossierService.KEY_COMPANY_API_URL, unsafe);
            var repair = redacted(send(browser, base, REGISTRY, "GET", null, null), "unsafe old registry settings");
            check(repair.at("/data/needsRepair").asBoolean() && !repair.at("/data/configured").asBoolean(true)
                    && repair.at("/data/apiUrl").asText().isEmpty(), "unsafe legacy registry destinations are hidden");
        }
        check(send(browser, base, JEV + "/settings", "PUT", base, "{\"enabled\":true,\"apiKey\":\"demo\"}").statusCode() == 400,
                "Jev rejects submitted credentials");
        JsonNode disabled = redacted(send(browser, base, JEV + "/settings", "PUT", base, "{\"enabled\":false}"), "Jev switch");
        check(!disabled.path("enabled").asBoolean(true) && !disabled.path("available").asBoolean(true)
                && send(browser, base, JEV + "/test", "POST", base, "{}").statusCode() == 400
                && SYNTHETIC_VALUE.equals(config.getConfigValue("AI_CUSTOM_API_KEY")), "disabled Jev cannot send; AI credentials untouched");
    }

    private static void verifyCandidatePool(ResumeMatchService service, HttpClient anonymous, HttpClient browser, String base) throws Exception {
        var row = new JobMatchCandidateEntity();
        row.setPlatform("zhilian");
        row.setCompanyName("示例公司");
        row.setJobName("数据分析师");
        row.setLocation("上海");
        row.setJobUrl("https://www.zhaopin.com/jobdetail/fixture.htm");
        row.setJdSummary("工作时间：双休");
        row.setScore(80);
        row.setDecision("MATCH");
        var stored = service.recordCandidate(row);
        service.markCandidateAction(stored);
        String endpoint = "/api/match/candidates?onlyDoubleRest=true&hideRedFlags=true&size=25";
        var response = send(browser, base, endpoint, "GET", null, null);
        JsonNode result = JSON.readTree(response.body());
        JsonNode item = result.path("items").path(0);
        check(response.statusCode() == 200 && result.path("total").asInt() == 1
                && result.path("size").asInt() == 25 && item.path("id").asLong() == stored.getId()
                && item.path("jdSource").asText().equals("SUMMARY")
                && item.path("deliveryTrace").path("kind").asText().equals("APPLICATION_CLICK")
                && !item.has("postingKey"), "authorized candidate page with local action snapshot");
        check(send(browser, base, endpoint, "GET", "https://outside.invalid", null).statusCode() == 403,
                "candidate data denied to unrelated origins");
        check(send(browser, base, "/api/match/candidates?size=301", "GET", null, null).statusCode() == 400,
                "unbounded candidate page rejected");
        String care = "/api/match/candidates/" + stored.getId() + "/care";
        String update = JSON.writeValueAsString(Map.of("revision", 0, "archived", false, "commuteMinutes", 26,
                "answers", Map.of("bonus", true)));
        check(send(anonymous, base, care, "PUT", base, update).statusCode() == 401
                && send(browser, base, care, "PUT", "https://outside.invalid", update).statusCode() == 403
                && send(browser, base, care, "PUT", null, update).statusCode() == 403,
                "care updates denied without session and trusted origin");
        var edit = send(browser, base, care, "PUT", base, update);
        check(edit.statusCode() == 200 && JSON.readTree(edit.body()).at("/care/revision").asInt() == 1
                && send(browser, base, care, "PUT", base, update).statusCode() == 409, "local care write and stale editor conflict");
        var saved = send(browser, base, "/api/match/candidates?lane=ACTED&prefer=rest,bonus&commuteMax=30&strict=true",
                "GET", null, null);
        check(saved.statusCode() == 200 && JSON.readTree(saved.body()).at("/items/0/care/matched").asInt() == 3
                && !saved.body().contains(SYNTHETIC_VALUE), "authorized saved preferences are effective and do not disclose config");

        var skip = new JobMatchCandidateEntity();
        skip.setPlatform("zhilian");
        skip.setCompanyName("示例公司");
        skip.setJobName("合成岗");
        skip.setJobUrl("https://jobs.zhaopin.com/jobdetail/opt_out.htm");
        skip.setDecision("NO_AI");
        long skipId = service.recordCandidate(skip).getId();
        String exclusion = "/api/match/candidates/" + skipId + "/exclusion";
        String request = "{\"revision\":0,\"excluded\":true}";
        check(send(anonymous, base, exclusion, "PUT", base, request).statusCode() == 401
                && send(browser, base, exclusion, "PUT", "https://outside.invalid", request).statusCode() == 403
                && send(browser, base, exclusion, "PUT", null, request).statusCode() == 403,
                "posting exclusions require session and trusted origin");
        check(send(browser, base, exclusion, "PUT", base, "{\"revision\":0,\"excluded\":true,\"platform\":\"boss\"}").statusCode() == 400
                && send(browser, base, "/api/match/candidates/" + stored.getId() + "/exclusion", "PUT", base,
                "{\"revision\":1,\"excluded\":true}").statusCode() == 409, "no identity injection or exclusion of acted items");
        var choice = send(browser, base, exclusion, "PUT", base, request);
        check(choice.statusCode() == 200 && JSON.readTree(choice.body()).at("/care/excluded").asBoolean()
                && send(browser, base, exclusion, "PUT", base, request).statusCode() == 409
                && service.recordCandidate(skip) == null, "authorized exclusion blocks rescans and stale writers");
        var hidden = send(browser, base, "/api/match/candidates?lane=EXCLUDED", "GET", null, null);
        check(hidden.statusCode() == 200 && JSON.readTree(hidden.body()).at("/items/0/id").asLong() == skipId
                && !hidden.body().contains("postingKey"), "excluded posting remains recoverable without exposing internal key");
        var undo = send(browser, base, exclusion, "PUT", base, "{\"revision\":1,\"excluded\":false}");
        check(undo.statusCode() == 200 && !JSON.readTree(undo.body()).at("/care/excluded").asBoolean(true)
                && !service.isPostingExcluded("zhilian", "opt_out", null), "explicit restoration removes posting rule");
    }

    private static void verifyUnifiedChannels(HttpClient browser, String base, ConfigService config) throws Exception {
        var feishuMessageBody = new AtomicReference<String>("");
        var feishuAuthHeader = new AtomicReference<String>("");
        var feishuReceiveType = new AtomicReference<String>("");
        var clawbotIlinkBody = new AtomicReference<String>("");
        var clawbotIlinkAuth = new AtomicReference<String>("");
        var clawbotIlinkAuthType = new AtomicReference<String>("");
        var clawbotIlinkUin = new AtomicReference<String>("");
        var clawbotHookBody = new AtomicReference<String>("");
        var clawbotHookAuth = new AtomicReference<String>("");

        HttpServer mock = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mock.createContext("/open-apis/auth/v3/tenant_access_token/internal", exchange -> {
            exchange.getRequestBody().readAllBytes();
            replyJson(exchange, "{\"code\":0,\"tenant_access_token\":\"mock-tenant-token\",\"expire\":7200}");
        });
        mock.createContext("/open-apis/im/v1/messages", exchange -> {
            feishuAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            feishuReceiveType.set(exchange.getRequestURI().getQuery());
            feishuMessageBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            replyJson(exchange, "{\"code\":0,\"msg\":\"success\"}");
        });
        mock.createContext("/ilink/bot/get_bot_qrcode", exchange -> {
            replyJson(exchange, "{\"qrcode\":\"qr-demo-123\",\"qrcode_img_content\":\"https://liteapp.weixin.qq.com/q/demo\"}");
        });
        mock.createContext("/ilink/bot/get_qrcode_status", exchange -> {
            replyJson(exchange, "{\"status\":\"confirmed\",\"bot_token\":\"" + SYNTHETIC_VALUE
                    + "\",\"ilink_user_id\":\"" + SYNTHETIC_CLAWBOT_BOT_ID + "\"}");
        });
        mock.createContext("/ilink/bot/getupdates", exchange -> {
            exchange.getRequestBody().readAllBytes();
            replyJson(exchange, "{\"ret\":0,\"get_updates_buf\":\"buf-2\",\"msgs\":[{\"message_type\":1,\"from_user_id\":\"" + SYNTHETIC_CLAWBOT_USER_ID + "\",\"context_token\":\""
                    + SYNTHETIC_VALUE + "\"}]}");
        });
        mock.createContext("/ilink/bot/sendmessage", exchange -> {
            clawbotIlinkAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            clawbotIlinkAuthType.set(exchange.getRequestHeaders().getFirst("AuthorizationType"));
            clawbotIlinkUin.set(exchange.getRequestHeaders().getFirst("X-WECHAT-UIN"));
            clawbotIlinkBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            replyJson(exchange, "{\"ret\":0}");
        });
        mock.createContext("/claw-hook", exchange -> {
            clawbotHookAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            clawbotHookBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            replyJson(exchange, "{\"ok\":true}");
        });
        mock.start();
        try {
            String mockBase = "http://127.0.0.1:" + mock.getAddress().getPort();
            // Negative outbound URL security checks
            check(send(browser, base, NOTIFY, "PUT", base,
                    "{\"feishuWebhook\":\"https://evil.invalid/hook\"}").statusCode() == 400,
                    "untrusted feishu webhook domain rejected");
            check(send(browser, base, NOTIFY, "PUT", base,
                    "{\"feishuAppDomain\":\"https://evil.invalid\"}").statusCode() == 400,
                    "untrusted feishu app domain rejected");
            check(send(browser, base, NOTIFY, "PUT", base,
                    "{\"clawbotWebhook\":\"http://169.254.169.254/latest/meta-data\"}").statusCode() == 400,
                    "metadata IP clawbot webhook rejected");
            check(send(browser, base, PROVIDERS, "PUT", base,
                    "{\"provider\":\"deepseek\",\"baseUrl\":\"http://169.254.169.254/v1\"}").statusCode() == 400,
                    "metadata IP AI baseUrl rejected");
            check(send(browser, base, "/api/boss/config/options/invalid_table_probe", "GET", null, null).statusCode() == 400,
                    "unknown boss option type rejected without DB write");
            check(send(browser, base, "/api/boss/config/blacklist", "POST", base,
                    "{\"type\":\"company\",\"value\":\"   \"}").statusCode() == 400,
                    "blank boss blacklist entry rejected");

            // 1. Feishu App Bot wire protocol
            redacted(send(browser, base, NOTIFY, "PUT", base, JSON.writeValueAsString(Map.of(
                    "feishuAppEnabled", true,
                    "feishuAppDomain", mockBase,
                    "feishuAppId", "cli_mock",
                    "feishuAppSecret", SYNTHETIC_VALUE,
                    "feishuAppReceiveIdType", "open_id",
                    "feishuAppReceiveId", "ou_mock"))), "feishu app config save");
            JsonNode feishuTest = redacted(send(browser, base, "/api/notify/test", "POST", base,
                    "{\"channel\":\"feishu_app\",\"text\":\"hello-feishu-app\"}"), "feishu app test");
            check(feishuTest.path("success").asBoolean()
                    && "Bearer mock-tenant-token".equals(feishuAuthHeader.get())
                    && "receive_id_type=open_id".equals(feishuReceiveType.get())
                    && feishuMessageBody.get().contains("ou_mock")
                    && feishuMessageBody.get().contains("hello-feishu-app"),
                    "feishu app bot exchanges tenant token and posts im message");

            // 2. WeChat ClawBot QR login -> session sync -> iLink sendmessage
            JsonNode qrStart = redacted(send(browser, base, "/api/notify/clawbot/qrcode", "POST", base,
                    JSON.writeValueAsString(Map.of("baseUrl", mockBase))), "clawbot qr start");
            check(qrStart.path("success").asBoolean() && "qr-demo-123".equals(qrStart.path("qrcode").asText()),
                    "clawbot qr start returns qrcode handle and content");
            JsonNode qrConfirmed = redacted(send(browser, base,
                    "/api/notify/clawbot/qrcode-status?qrcode=qr-demo-123&baseUrl=" + mockBase, "GET", null, null),
                    "clawbot qr confirmed without leaking token");
            check(qrConfirmed.path("saved").asBoolean()
                    && qrConfirmed.path("data").path("clawbotTokenConfigured").asBoolean()
                    && SYNTHETIC_VALUE.equals(config.getConfigValue("NOTIFY_CLAWBOT_TOKEN")),
                    "clawbot qr confirmation persists token locally without returning it");
            JsonNode synced = redacted(send(browser, base, "/api/notify/clawbot/sync-session", "POST", base,
                    "{\"timeoutSeconds\":3}"), "clawbot session sync");
            check(synced.path("synced").asBoolean()
                    && synced.path("data").path("clawbotContextConfigured").asBoolean()
                    && SYNTHETIC_CLAWBOT_USER_ID.equals(config.getConfigValue("NOTIFY_CLAWBOT_TO_USER_ID")),
                    "clawbot getupdates syncs context_token and latest user");
            JsonNode ilinkTest = redacted(send(browser, base, "/api/notify/test", "POST", base,
                    "{\"channel\":\"clawbot\",\"text\":\"hello-clawbot-ilink\"}"), "clawbot ilink test");
            check(ilinkTest.path("success").asBoolean()
                    && "ilink_bot_token".equals(clawbotIlinkAuthType.get())
                    && ("Bearer " + SYNTHETIC_VALUE).equals(clawbotIlinkAuth.get())
                    && clawbotIlinkUin.get() != null && !clawbotIlinkUin.get().isBlank()
                    && clawbotIlinkBody.get().contains(SYNTHETIC_CLAWBOT_USER_ID)
                    && clawbotIlinkBody.get().contains("hello-clawbot-ilink"),
                    "clawbot ilink sends message with protocol headers and context_token");

            // 3. WeChat ClawBot gateway webhook mode
            redacted(send(browser, base, NOTIFY, "PUT", base, JSON.writeValueAsString(Map.of(
                    "clawbotMode", "webhook",
                    "clawbotWebhook", mockBase + "/claw-hook",
                    "clawbotWebhookToken", SYNTHETIC_VALUE))), "clawbot webhook config save");
            JsonNode hookTest = redacted(send(browser, base, "/api/notify/test", "POST", base,
                    "{\"channel\":\"clawbot\",\"text\":\"hello-clawbot-hook\"}"), "clawbot webhook test");
            check(hookTest.path("success").asBoolean()
                    && ("Bearer " + SYNTHETIC_VALUE).equals(clawbotHookAuth.get())
                    && clawbotHookBody.get().contains("hello-clawbot-hook"),
                    "clawbot webhook sends bearer token and message payload");
        } finally {
            mock.stop(0);
        }
    }

    private static void replyJson(com.sun.net.httpserver.HttpExchange exchange, String body) throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(200, bytes.length);
        try (var out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void verifyDevAndUnconfigured(Path folder) throws Exception {
        try (var context = start(folder, "", true); var browser = client()) {
            var tomcat = (TomcatWebServer) context.getWebServer();
            String base = "http://127.0.0.1:" + tomcat.getPort();
            check(tomcat.getTomcat().getService().findConnectors().length == 1, "explicit dev mode leaves the UI port to Next");
            var status = send(browser, base, SESSION, "GET", "http://127.0.0.1:6866", null);
            check(status.statusCode() == 200 && !JSON.readTree(status.body()).path("configured").asBoolean()
                    && status.headers().firstValue("Access-Control-Allow-Origin").isEmpty(), "accepted dev proxy origin, no wildcard CORS");
            check(send(browser, base, SESSION, "GET", "http://127.0.0.1:6867", null).statusCode() == 403,
                    "another local development port is rejected");
            check(send(browser, base, SESSION, "POST", base, "{\"code\":\"unused\"}").statusCode() == 503,
                    "unconfigured auth is fail-closed");
        }
    }

    private static HttpClient client() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager()).connectTimeout(Duration.ofSeconds(4)).build();
    }

    private static HttpResponse<String> send(HttpClient client, String base, String path, String method, String origin, String body)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(12));
        if (origin != null) request.header("Origin", origin);
        if (body != null) request.header("Content-Type", "application/json");
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode redacted(HttpResponse<String> response, String description) throws Exception {
        check(response.statusCode() == 200 && response.headers().firstValue("Cache-Control").orElse("").contains("no-store")
                && !response.body().contains(SYNTHETIC_VALUE) && !response.body().contains("Z9Y8X7") && !response.body().contains("Y8X7"),
                description + " is uncached and contains no full value or tail");
        return JSON.readTree(response.body());
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
        passed++;
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @MapperScan(basePackageClasses = ConfigMapper.class)
    @Import({LocalAccessConfiguration.class, LocalAccessController.class, StaticServerConfiguration.class,
            StaticResourceConfiguration.class, ConfigController.class, AiConfigController.class, HealthController.class,
            NotificationController.class, CookieService.class, NotificationService.class, AiProviderSettings.class,
            JevReviewController.class, JevReviewService.class, CompanyDossierController.class, CompanyDossierService.class})
    static class Fixture {
        @Bean
        DataSource dataSource(@Value("${fixture.directory}") String fixture) {
            var dataSource = new DriverManagerDataSource("jdbc:sqlite:" + Path.of(fixture, "config.sqlite"));
            new JdbcTemplate(dataSource).execute("""
                    CREATE TABLE IF NOT EXISTS config (
                        id INTEGER PRIMARY KEY AUTOINCREMENT, config_key TEXT UNIQUE NOT NULL, config_value TEXT,
                        config_type TEXT, category TEXT, description TEXT, created_at DATETIME, updated_at DATETIME
                    )
                    """);
            return dataSource;
        }

        @Bean
        ConfigService configService(ConfigMapper mapper) {
            return new ConfigService(mapper, null, null, null, null);
        }

        @Bean
        AiService aiService(ConfigService config) {
            return new AiService(config, null) {
                @Override
                public String sendRequest(String content) {
                    throw new AssertionError("The boundary fixture must never call a model");
                }
            };
        }

        @Bean
        ResumeMatchService resumeMatchService(JobMatchCandidateMapper mapper, ConfigService config, AiService ai) {
            return new ResumeMatchService(mapper, config, ai, null, null, null, null, JSON);
        }

        @Bean
        ResumeMatchController resumeMatchController(ResumeMatchService service) {
            return new ResumeMatchController(service,
                    new ScheduledDeliveryService(null, service, null, null, null, null, null, null, null, new JobStartGate()));
        }

        @Bean
        BossController bossController(CookieService cookie, ResumeMatchService service) {
            return new BossController(null, null, cookie, service);
        }

        @Bean
        BossConfigController bossConfigController(@Value("${fixture.directory}") String fixture) throws Exception {
            Path image = Path.of(fixture, "resume.png");
            var info = new BossResumeImageService.ResumeImageInfo(image, "resume.png", "image/png", Files.size(image), 0);
            return new BossConfigController(null, new BossResumeImageService() {
                @Override
                public Optional<ResumeImageInfo> getCurrentImage() {
                    return Optional.of(info);
                }
            });
        }

        @Bean
        CookieController cookieController(CookieService cookie) {
            return new CookieController(cookie, null);
        }
    }
}
