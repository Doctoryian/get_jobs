package com.getjobspreview;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.CookieManager;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

public final class LocalPreviewIntegration {
    private static final String ROOT = "/api/local-preview";
    private static final String SESSION = "/api/local-access/session";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static int count;

    public static void main(String[] args) throws Exception {
        Path area = Files.createTempDirectory("getjobs-preview-fixture-");
        Path database = area.resolve("trial.sqlite");
        String oneTimeCode = UUID.randomUUID().toString();
        try (var trace = new Recording()) {
            trace.enable("jdk.SocketRead").withThreshold(Duration.ZERO);
            trace.enable("jdk.SocketWrite").withThreshold(Duration.ZERO);
            trace.enable("jdk.ProcessStart");
            trace.start();
            verify(database, oneTimeCode);
            verifyOffer(area.resolve("offers.sqlite"), oneTimeCode);
            trace.stop();
            Path file = area.resolve("trial.jfr");
            trace.dump(file);
            var events = RecordingFile.readAllEvents(file);
            var sockets = events.stream().filter(e -> e.getEventType().getName().startsWith("jdk.Socket")).toList();
            check(sockets.stream().anyMatch(e -> "127.0.0.1".equals(e.getString("address")))
                    && sockets.stream().allMatch(e -> "127.0.0.1".equals(e.getString("address"))
                    || ("Unix domain socket".equals(e.getString("host")) && e.getString("address").startsWith("["))),
                    "actual HTTP socket traffic is observed on loopback only");
            check(events.stream().noneMatch(e -> "jdk.ProcessStart".equals(e.getEventType().getName())),
                    "no old driver, browser or other child process starts");
            System.out.printf("Egress trace: %d loopback or local IPC events, no subprocess starts%n", sockets.size());
        }
        System.out.printf("Local preview HTTP contract: %d passed, 0 failed%n", count);
    }

    private static void verify(Path database, String code) throws Exception {
        String unfinished;
        try (var app = start(database, code)) {
            String base = "http://127.0.0.1:" + app.getWebServer().getPort();
            HttpClient user = client();
            status(401, get(user, base, ROOT + "/workspace"), "anonymous preview denied");
            status(200, post(user, base, SESSION, Map.of("code", code)), "existing local authorization");
            JsonNode workspace = status(200, get(user, base, ROOT + "/workspace"), "authorized offline workspace");
            check("SIMULATION".equals(workspace.path("mode").asText()), "preview never presents real execution");
            check(workspace.path("versions").isEmpty() && "Asia/Shanghai".equals(workspace.path("timeZone").asText()),
                    "no unconfirmed versions, explicit time zone");
            check(get(user, base, ROOT + "/workspace").headers().firstValue("Content-Security-Policy").orElse("")
                    .contains("connect-src 'self'"), "browser egress restricted to same origin");
            check(Arrays.stream(app.getBeanDefinitionNames()).map(app.getBeanFactory()::getBeanDefinition)
                    .map(bean -> bean.getBeanClassName()).filter(java.util.Objects::nonNull)
                    .noneMatch(name -> name.startsWith("com.getjobs.worker.") || name.contains("StartupRunner")
                            || name.contains("AiConfigController") || name.contains("NotificationService")), "only the isolated app graph loads");
            status(404, get(user, base, "/api/boss/list"), "legacy platform endpoint absent");
            status(404, post(user, base, "/api/notify/test", Map.of()), "legacy notification endpoint absent");
            status(403, send(user, jsonRequest(base, ROOT + "/runs", "https://other.invalid", "{}")), "cross-origin write rejected");
            var jdbc = app.getBean(JdbcTemplate.class);
            jdbc.execute("CREATE TABLE legacy_sentinel (value TEXT)");
            jdbc.update("INSERT INTO legacy_sentinel VALUES (?)", "unchanged");
            verifyHistory(jdbc, user, base);
            String source = insertResume(jdbc);
            String second = insertResume(jdbc);
            String version = status(201, post(user, base, "/api/resume-imports/" + source + "/versions",
                    Map.of("confirmed", true, "label", "合成试跑版", "fields", Map.of("email", "fixture@example.invalid"))),
                    "confirmation uses the real B3 HTTP endpoint").path("id").asText();
            workspace = status(200, get(user, base, ROOT + "/workspace"), "confirmed version available");
            check(workspace.path("versions").size() == 1 && !workspace.toString().contains("example.invalid"),
                    "metadata without resume fields");
            var saved = job("saved", "saved", false);
            var review = job("review", "inbox", false);
            var skip = job("history", "saved", true);
            status(422, post(user, base, ROOT + "/runs", plan(second, version, List.of(saved))), "wrong source and version pair");
            status(422, post(user, base, ROOT + "/runs", plan(source, UUID.randomUUID().toString(), List.of(saved))), "missing version");
            status(400, post(user, base, ROOT + "/runs", plan(source, version, List.of(saved, saved))), "duplicate job identifiers");
            status(400, post(user, base, ROOT + "/runs", plan(source, version, jobs(13))), "job count bounded");
            status(413, send(user, jsonRequest(base, ROOT + "/runs", base, " ".repeat(25_000))), "request bytes bounded");
            status(400, post(user, base, ROOT + "/runs", Map.of("sourceId", source, "versionId", version,
                    "jobs", List.of(saved), "resumeBody", "not accepted")), "browser resume text rejected");
            check(status(200, get(user, base, ROOT + "/workspace"), "invalid input leaves no plans").path("runs").isEmpty(),
                    "no invalid writes persisted");
            String blocked = id(create(user, base, plan(source, version, List.of(review))));
            status(422, post(user, base, route(blocked, "/start"), Map.of()), "no eligible action cannot start");
            var ready = create(user, base, plan(source, version, List.of(saved, review, skip)));
            check(actions(ready, "QUEUED") == 2 && actions(ready, "NEEDS_REVIEW") == 2 && actions(ready, "SKIPPED") == 2,
                    "preview separates planned, review and skip per action type");
            String day = workspace.path("day").asText();
            check(totals(user, base, day).path("GREETING").isEmpty(), "plans never started do not count");
            String run = id(ready);
            var request = jsonRequest(base, route(run, "/start"), base, "{}");
            var first = user.sendAsync(request, HttpResponse.BodyHandlers.ofString());
            var again = user.sendAsync(request, HttpResponse.BodyHandlers.ofString());
            var a = status(200, first.get(10, TimeUnit.SECONDS), "first concurrent start");
            var b = status(200, again.get(10, TimeUnit.SECONDS), "duplicate start idempotent");
            check(a.path("run").path("startedAt").equals(b.path("run").path("startedAt")), "duplicate start uses one persisted timestamp");
            var completed = await(user, base, run, "COMPLETED");
            check(actions(completed, "SIMULATED") == 2 && completed.path("actions").size() == 6, "eligible actions logged exactly once");
            var totals = totals(user, base, day);
            for (String kind : List.of("GREETING", "APPLICATION")) {
                check(totals.path(kind).path("SIMULATED").asInt() == 1 && totals.path(kind).path("SKIPPED").asInt() == 1
                        && totals.path(kind).path("NEEDS_REVIEW").asInt() == 1, "independent report counts for " + kind);
            }
            var date = LocalDate.parse(day);
            jdbc.update("UPDATE gj_preview_action SET event_at=? WHERE run_id=? AND kind='GREETING' AND state='SIMULATED'",
                    date.atStartOfDay(ZONE).toInstant().toEpochMilli() - 1, run);
            check(totals(user, base, day).path("GREETING").path("SIMULATED").asInt() == 0
                    && totals(user, base, date.minusDays(1).toString()).path("GREETING").path("SIMULATED").asInt() == 1,
                    "reports separate local dates at midnight");
            status(400, get(user, base, ROOT + "/report?day=2024-02-30"), "invalid calendar date");
            String cancel = id(create(user, base, plan(source, version, jobs(12))));
            unfinished = id(create(user, base, plan(source, version, jobs(12))));
            status(200, post(user, base, route(cancel, "/start"), Map.of()), "long plan starts");
            status(409, post(user, base, route(unfinished, "/start"), Map.of()), "another plan cannot start concurrently");
            var stopped = status(200, post(user, base, route(cancel, "/stop"), Map.of()), "stop confirmed after commit");
            check("CANCELLED".equals(state(stopped)) && actions(stopped, "CANCELLED") > 0 && actions(stopped, "QUEUED") == 0,
                    "stop cancels pending work only");
            check(stopped.equals(status(200, post(user, base, route(cancel, "/start"), Map.of()), "cancelled plan does not restart")),
                    "terminal records are unchanged");
            status(200, post(user, base, route(unfinished, "/start"), Map.of()), "next plan starts after stop");
        }
        try (var app = start(database, code)) {
            String base = "http://127.0.0.1:" + app.getWebServer().getPort();
            HttpClient user = client();
            status(200, post(user, base, SESSION, Map.of("code", code)), "new context verifies its own session");
            var recovered = status(200, get(user, base, route(unfinished, "")), "interrupted record still available");
            check("INTERRUPTED".equals(state(recovered)) && actions(recovered, "NEEDS_REVIEW") > 0 && actions(recovered, "QUEUED") == 0,
                    "restart marks outstanding actions for review without replay");
            check(recovered.equals(status(200, post(user, base, route(unfinished, "/start"), Map.of()), "restart does not retry")),
                    "interrupted record remains unchanged");
            var jdbc = app.getBean(JdbcTemplate.class);
            check("unchanged".equals(jdbc.queryForObject("SELECT value FROM legacy_sentinel", String.class)), "old data untouched");
            var version = status(200, get(user, base, ROOT + "/workspace"), "versions survive restart").path("versions").get(0);
            jdbc.execute("""
                    CREATE TRIGGER fixture_error BEFORE UPDATE ON gj_preview_action WHEN NEW.state='SIMULATED'
                    BEGIN SELECT RAISE(ABORT, 'fixture write failure'); END
                    """);
            String failing = id(create(user, base, plan(version.path("sourceId").asText(), version.path("versionId").asText(), jobs(1))));
            status(200, post(user, base, route(failing, "/start"), Map.of()), "failure fixture starts");
            check(actions(await(user, base, failing, "FAILED"), "FAILED") == 2, "database failure never becomes a simulated success");
        }
    }

    private static void verifyHistory(JdbcTemplate jdbc, HttpClient user, String base) throws Exception {
        String root = "/api/workspace/history/";
        status(401, get(client(), base, root + "boss"), "anonymous history read denied");
        status(403, send(user, request(base, root + "boss").header("Origin", "https://other.invalid").GET().build()),
                "foreign origin cannot read history");
        var missing = status(200, get(user, base, root + "boss"), "missing source table is explicit");
        check(!missing.path("available").asBoolean() && missing.path("items").isEmpty(), "no synthetic records invented");
        status(404, get(user, base, root + "credentials"), "only four source identifiers accepted");
        status(400, get(user, base, root + "boss?page=0"), "history page bound");
        status(400, get(user, base, root + "boss?size=61"), "history size bound");
        status(405, post(user, base, root + "boss", Map.of()), "no history writes");

        jdbc.execute("""
                CREATE TABLE boss_data (id INTEGER PRIMARY KEY, job_name TEXT, company_name TEXT, location TEXT,
                salary TEXT, experience TEXT, degree TEXT, job_url TEXT, job_description TEXT,
                delivery_status TEXT, hr_name TEXT)
                """);
        jdbc.update("INSERT INTO boss_data (id,job_name,company_name,delivery_status,job_description,hr_name) VALUES (?,?,?,?,?,?)",
                1, "历史样本一", "示例公司", "未投递", "技能：Java", "synthetic-private-marker");
        jdbc.update("INSERT INTO boss_data (id,job_name,company_name,delivery_status,job_description,hr_name) VALUES (?,?,?,?,?,?)",
                2, "历史样本二", "示例公司", "已投递", "技能：SQL", "synthetic-private-marker");
        for (String table : List.of("liepin_data", "job51_data")) {
            jdbc.execute("CREATE TABLE " + table + " (job_id INTEGER PRIMARY KEY, job_title TEXT, comp_name TEXT, job_area TEXT,"
                    + " job_salary_text TEXT, job_exp_req TEXT, job_edu_req TEXT, job_link TEXT, delivered INTEGER, hr_name TEXT)");
            jdbc.update("INSERT INTO " + table + " (job_id,job_title,comp_name,delivered,hr_name) VALUES (?,?,?,?,?)",
                    9_007_199_254_740_993L, "合成数据岗", "示例公司", 1, "synthetic-private-marker");
        }
        jdbc.execute("""
                CREATE TABLE zhilian_data (id INTEGER PRIMARY KEY, job_id TEXT, job_title TEXT, company_name TEXT,
                location TEXT, salary TEXT, experience TEXT, degree TEXT, job_link TEXT, delivery_status TEXT, hr_name TEXT)
                """);
        jdbc.update("INSERT INTO zhilian_data (id,job_id,job_title,company_name,delivery_status,hr_name) VALUES (?,?,?,?,?,?)",
                1, "synthetic-z", "合成质检岗", "示例公司", "投递失败", "synthetic-private-marker");
        var first = status(200, get(user, base, root + "boss?page=1&size=1"), "paged BOSS history");
        check(first.path("available").asBoolean() && first.path("total").asInt() == 2 && first.path("items").size() == 1
                        && "2".equals(first.path("items").get(0).path("id").asText()), "stable paging and total");
        var second = status(200, get(user, base, root + "boss?page=2&size=1"), "second BOSS page").path("items").get(0);
        check("1".equals(second.path("id").asText()) && !second.path("sourceApplied").asBoolean(), "next page keeps original status");
        for (String platform : List.of("boss", "liepin", "51job", "zhilian")) {
            var result = status(200, get(user, base, root + platform), platform + " normalized local history");
            var row = result.path("items").get(0);
            check(row.size() == 10 && !result.toString().contains("synthetic-private-marker"), "only job metadata is present");
            check(row.path("sourceApplied").asBoolean() == !"zhilian".equals(platform), "only a positive history mark is true");
            if ("51job".equals(platform) || "liepin".equals(platform)) {
                check(row.path("id").isTextual() && "9007199254740993".equals(row.path("id").asText()),
                        "long identifiers survive browser JSON parsing");
            }
        }
        check("已投递".equals(jdbc.queryForObject("SELECT delivery_status FROM boss_data WHERE id=2", String.class))
                        && jdbc.queryForObject("SELECT COUNT(*) FROM boss_data", Integer.class) == 2,
                "legacy history remains unchanged");
    }

    private static void verifyOffer(Path database, String code) throws Exception {
        String stoppedId;
        String preparedId;
        String decision = UUID.randomUUID().toString();
        var offer = Map.of("id", decision, "jobId", "fixture-offer", "title", "示例录用岗位",
                "company", "示例团队", "confirmed", true);
        var resume = Map.of("id", decision, "confirmed", true);
        String accept = ROOT + "/search-cycle/accept";
        String restore = ROOT + "/search-cycle/resume";
        try (var app = start(database, code)) {
            String base = "http://127.0.0.1:" + app.getWebServer().getPort();
            HttpClient user = client();
            status(401, post(user, base, accept, offer), "anonymous offer decision denied");
            status(200, post(user, base, SESSION, Map.of("code", code)), "use authorized local session");
            status(400, post(user, base, accept, Map.of("id", decision, "jobId", "fixture-offer",
                    "title", "示例录用岗位", "company", "示例团队", "confirmed", false)), "offer must be explicitly accepted");
            status(403, send(user, jsonRequest(base, accept, "https://other.invalid", JSON.writeValueAsString(offer))),
                    "offer cannot be accepted cross-origin");
            var source = insertResume(app.getBean(JdbcTemplate.class));
            var version = status(201, post(user, base, "/api/resume-imports/" + source + "/versions",
                    Map.of("confirmed", true, "label", "Offer 流程合成版", "fields", Map.of("target", "测试岗位"))),
                    "synthetic confirmed resume").path("id").asText();
            var mixed = new java.util.ArrayList<>(jobs(11));
            mixed.add(job("fixture-offer", "offer", false));
            var active = create(user, base, plan(source, version, mixed));
            stoppedId = id(active);
            check(actions(active, "SKIPPED") == 2, "receiving offer skips that job only");
            preparedId = id(create(user, base, plan(source, version, jobs(1))));
            status(200, post(user, base, route(stoppedId, "/start"), Map.of()), "another opportunity may run before offer acceptance");
            var already = awaitSimulated(user, base, stoppedId);
            var paused = status(200, post(user, base, accept, offer), "explicit acceptance pauses the local cycle");
            check(paused.path("cycle").path("paused").asBoolean() && decision.equals(paused.path("cycle").path("offer").path("id").asText()),
                    "paused decision references selected job");
            var cancelled = paused.path("stoppedRun");
            check(stoppedId.equals(id(cancelled)) && "CANCELLED".equals(state(cancelled)) && actions(cancelled, "CANCELLED") > 0,
                    "acceptance cancels pending trial actions");
            check(actions(cancelled, "SIMULATED") >= actions(already, "SIMULATED"),
                    "completed trial receipts are preserved");
            status(409, post(user, base, route(preparedId, "/start"), Map.of()), "cannot start prepared batch while paused");
            check(paused.path("cycle").equals(status(200, post(user, base, accept, offer), "exact acceptance retry").path("cycle")),
                    "repeat request does not change accepted timestamp");
        }
        try (var app = start(database, code)) {
            String base = "http://127.0.0.1:" + app.getWebServer().getPort();
            HttpClient user = client();
            status(200, post(user, base, SESSION, Map.of("code", code)), "new context authorized");
            check(status(200, get(user, base, ROOT + "/workspace"), "read persisted pause")
                    .path("cycle").path("paused").asBoolean(), "restart does not resume search");
            status(409, post(user, base, route(preparedId, "/start"), Map.of()), "restart still blocks a new run");
            status(400, post(user, base, restore, Map.of("id", decision, "confirmed", false)), "resume requires explicit confirmation");
            status(409, post(user, base, restore, Map.of("id", UUID.randomUUID().toString(), "confirmed", true)),
                    "stale resume does not unpause a different offer");
            var active = status(200, post(user, base, restore, resume), "manually restore job search");
            check(!active.path("cycle").path("paused").asBoolean() && !active.path("cycle").path("offer").path("resumedAt").isNull(),
                    "resume preserves historical accepted offer");
            check(!status(200, post(user, base, accept, offer), "old accept request replayed after resume")
                    .path("cycle").path("paused").asBoolean(), "old retry cannot pause a resumed cycle");
            check("CANCELLED".equals(state(status(200, get(user, base, route(stoppedId, "")), "cancelled run still visible")))
                    && "PREPARED".equals(state(status(200, get(user, base, route(preparedId, "")), "prepared run still not started"))),
                    "resume does not replay or start any plan");
            status(200, post(user, base, route(preparedId, "/start"), Map.of()), "a new explicit start works after resume");
        }
    }

    private static JsonNode awaitSimulated(HttpClient user, String base, String run) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            var response = get(user, base, route(run, ""));
            if (response.statusCode() != 200) throw new AssertionError("Cannot inspect running actions");
            var view = JSON.readTree(response.body());
            if (actions(view, "SIMULATED") > 0) return view;
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("No action finished before the test offer arrived");
    }

    private static ServletWebServerApplicationContext start(Path database, String code) {
        return LocalPreviewApplication.open(database, 0, code, ZONE);
    }

    private static String insertResume(JdbcTemplate jdbc) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO gj_resume_import (id, original_name, media_type, original, byte_count, recognition_json, draft_json, created_at)
                VALUES (?, 'fixture.png', 'image/png', X'00', 1, '{}', '{}', ?)
                """, id, System.currentTimeMillis());
        return id;
    }

    private static Map<String, Object> job(String id, String stage, boolean applied) {
        return Map.of("id", id, "title", "合成岗位 " + id, "company", "示例部门", "source", "manual", "stage", stage, "sourceApplied", applied);
    }

    private static List<Map<String, Object>> jobs(int size) {
        return IntStream.range(0, size).mapToObj(index -> job("fixture-" + index, "saved", false)).toList();
    }

    private static Map<String, Object> plan(String source, String version, List<Map<String, Object>> jobs) {
        return Map.of("sourceId", source, "versionId", version, "jobs", jobs);
    }

    private static JsonNode create(HttpClient user, String base, Map<String, Object> plan) throws Exception {
        return status(201, post(user, base, ROOT + "/runs", plan), "prepared plan persisted");
    }

    private static String id(JsonNode view) { return view.path("run").path("id").asText(); }
    private static String state(JsonNode view) { return view.path("run").path("state").asText(); }
    private static String route(String id, String suffix) { return ROOT + "/runs/" + id + suffix; }

    private static int actions(JsonNode view, String state) {
        int matches = 0;
        for (JsonNode row : view.path("actions")) if (state.equals(row.path("state").asText())) matches++;
        return matches;
    }

    private static JsonNode totals(HttpClient user, String base, String day) throws Exception {
        return status(200, get(user, base, ROOT + "/report?day=" + day), "daily report available").path("totals");
    }

    private static JsonNode await(HttpClient user, String base, String id, String expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        do {
            var response = get(user, base, route(id, ""));
            if (response.statusCode() != 200) throw new AssertionError("Polling HTTP " + response.statusCode());
            var view = JSON.readTree(response.body());
            if (expected.equals(state(view))) return view;
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Expected run state " + expected);
    }

    private static HttpClient client() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager()).proxy(ProxySelector.of(null))
                .connectTimeout(Duration.ofSeconds(5)).build();
    }

    private static HttpResponse<String> get(HttpClient client, String base, String path) throws Exception {
        return client.send(request(base, path).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(HttpClient client, String base, String path, Object value) throws Exception {
        return send(client, jsonRequest(base, path, base, JSON.writeValueAsString(value)));
    }

    private static HttpResponse<String> send(HttpClient client, HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpRequest jsonRequest(String base, String path, String origin, String value) {
        return request(base, path).header("Origin", origin).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(value)).build();
    }

    private static HttpRequest.Builder request(String base, String path) {
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(20));
    }

    private static JsonNode status(int expected, HttpResponse<String> response, String label) throws Exception {
        check(expected == response.statusCode(), label + " (expected " + expected + ", got " + response.statusCode() + ")");
        return JSON.readTree(response.body());
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
        count++;
    }

}
