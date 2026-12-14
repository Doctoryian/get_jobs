package com.getjobs.application.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.getjobs.application.resume.ResumeImportController;
import org.springframework.core.env.Environment;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.io.ByteArrayOutputStream;
import java.net.CookieManager;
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
import java.util.UUID;

/** Starts only the resume HTTP boundary; the application runner and its database are excluded. */
public class ResumeImportIntegration {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String IMPORTS = "/api/resume-imports";
    private static final String REFERENCES = IMPORTS + "/versions/recent";
    private static final String SESSION = "/api/local-access/session";
    // Tests parser shape only; the fixture never contacts a phone number.
    private static final String SYNTHETIC_RESUME_PHONE = "13800138000";
    private static int count;

    public static void main(String[] args) throws Exception {
        Path samples = Path.of(requiredEnv("GETJOBS_RESUME_TEST_FIXTURES"));
        String python = requiredEnv("GETJOBS_RESUME_PYTHON");
        Path sandbox = Files.createTempDirectory("getjobs-resume-db-test-");
        Path db = sandbox.resolve("fixture.sqlite");
        Path backup = sandbox.resolve("backup.sqlite");
        try {
            String source = verify(db, samples, python);
            Files.copy(db, backup);
            verifyRestore(backup, source, samples);
            verifyBuiltinPdfBoxAndLongPng(sandbox.resolve("builtin.sqlite"), samples);
            System.out.printf("Resume HTTP contract: %d passed, 0 failed%n", count);
        } finally {
            Files.deleteIfExists(sandbox.resolve("builtin.sqlite"));
            Files.deleteIfExists(backup);
            Files.deleteIfExists(db);
            Files.deleteIfExists(sandbox);
        }
    }

    private static String verify(Path db, Path samples, String python) throws Exception {
        String code = UUID.randomUUID().toString();
        try (var context = start(db, code, python, "zh-Hans"); HttpClient anonymous = client(); HttpClient user = client()) {
            String base = base(context);
            byte[] original = Files.readAllBytes(samples.resolve("text.pdf"));
            status(401, get(anonymous, base, IMPORTS), "anonymous cannot list imports");
            status(401, get(anonymous, base, REFERENCES), "anonymous cannot list reviewed versions");
            status(401, upload(anonymous, base, base, "text.pdf", original), "anonymous cannot upload");
            status(403, upload(anonymous, base, "https://outside.invalid", "text.pdf", original), "untrusted origin cannot upload");
            signIn(user, base, code);
            check(json(status(200, get(user, base, IMPORTS), "authorized list")).isEmpty(), "fresh import list is empty");

            JsonNode first = json(status(201, upload(user, base, base, "text.pdf", original), "Chinese text PDF accepted"));
            String id = first.path("source").path("id").asText();
            String path = IMPORTS + "/" + id;
            check(first.path("source").path("size").asInt() == original.length
                    && first.path("recognition").path("pages").get(0).path("method").asText().equals("pdf-text"),
                    "file metadata and PDF page provenance");
            check(field(first, "fullName").equals("简历样本") && field(first, "target").equals("数据质量工程师")
                    && field(first, "experience").contains("维护示例订单校验流程")
                    && field(first, "phone").isEmpty() && first.path("versions").isEmpty(),
                    "Chinese fields filled directly; missing data and versions are not invented");
            status(401, get(anonymous, base, path + "/original"), "anonymous cannot download originals");
            var download = status(200, get(user, base, path + "/original"), "authorized original download");
            check(Arrays.equals(download.body(), original)
                    && download.headers().firstValue("Content-Disposition").orElse("").startsWith("attachment")
                    && download.headers().firstValue("Cache-Control").orElse("").contains("no-store"),
                    "download preserves exact bytes and is not served inline or cached");

            status(400, jsonRequest(user, base, path + "/versions", "POST", Map.of("confirmed", false,
                    "label", "未核对", "fields", Map.of("target", "测试"))), "explicit human confirmation required");
            status(400, jsonRequest(user, base, path + "/draft", "PUT", Map.of("fields", Map.of("owner", "ignore"))),
                    "unrecognized draft field denied");
            status(400, jsonRequest(user, base, path + "/draft", "PUT", Map.of("fields", Map.of("skills", "A".repeat(401)))),
                    "per-field text limit");
            status(404, jsonRequest(user, base, IMPORTS + "/" + UUID.randomUUID() + "/versions", "POST",
                    version("未知来源", "测试")), "cannot create version without its source");
            status(200, jsonRequest(user, base, path + "/draft", "PUT", Map.of("fields", Map.of("target", "人工校对目标"))),
                    "editable draft persists locally");
            JsonNode draft = json(get(user, base, path));
            check(field(draft, "target").equals("人工校对目标") && draft.path("versions").isEmpty()
                    && draft.path("recognition").path("suggestions").path("target").path("value").asText().equals("数据质量工程师"),
                    "editing draft does not overwrite recognition or create a version");
            check(json(status(200, get(user, base, REFERENCES), "read reviewed catalog")).isEmpty(),
                    "drafts are not listed as reviewed versions");
            JsonNode v1 = json(status(201, jsonRequest(user, base, path + "/versions", "POST", version("第一版", "测试初版")),
                    "confirmed version created"));
            JsonNode v2 = json(status(201, jsonRequest(user, base, path + "/versions", "POST", version("第二版", "测试修订")),
                    "changes are saved separately"));
            check(!v1.path("id").equals(v2.path("id")), "versions have distinct identities");
            var catalog = status(200, get(user, base, REFERENCES), "list reviewed versions after confirmation");
            JsonNode references = json(catalog);
            check(catalog.headers().firstValue("Cache-Control").orElse("").contains("no-store")
                    && references.isArray() && references.size() == 2, "private catalog is not cached");
            for (JsonNode ref : references) {
                JsonNode version = ref.path("versionId").equals(v1.path("id")) ? v1 : v2;
                check(ref.size() == 4 && id.equals(ref.path("sourceId").asText())
                        && ref.path("versionId").equals(version.path("id")) && ref.path("label").equals(version.path("label"))
                        && ref.path("createdAt").equals(version.path("createdAt")), "metadata only, no contact fields or source text");
            }
            check(!references.get(0).path("versionId").equals(references.get(1).path("versionId")),
                    "both confirmed versions can be selected independently");
            var attempted = jsonRequest(user, base, path + "/versions/" + v1.path("id").asText(), "PUT",
                    version("不允许修改", "无效更新"));
            check(attempted.statusCode() == 404 || attempted.statusCode() == 405, "there is no update route for versions");
            assertVersions(json(get(user, base, path)));

            status(400, upload(user, base, base, "empty.pdf", new byte[0]), "empty upload rejected");
            status(415, upload(user, base, base, "not-a-resume.svg", new byte[]{1}), "unsupported extension rejected");
            status(413, upload(user, base, base, "huge.pdf", new byte[8 * 1024 * 1024 + 1]), "8 MiB application size cap");
            status(422, upload(user, base, base, "broken.pdf", "%PDF-1.7\n".getBytes(StandardCharsets.UTF_8)), "damaged PDF rejected");
            status(422, upload(user, base, base, "broken.png", new byte[]{1, 2, 3}), "damaged image rejected");
            status(415, upload(user, base, base, "renamed.jpg", Files.readAllBytes(samples.resolve("image.png"))), "image extension must match content");
            status(422, file(user, base, samples, "oversized-dimensions.png"), "image dimension limit");
            status(422, file(user, base, samples, "encrypted.pdf"), "encrypted PDF rejected");
            status(422, file(user, base, samples, "empty-password.pdf"), "even an encrypted PDF with empty password is rejected");
            status(422, file(user, base, samples, "too-many-pages.pdf"), "9 pages rejected before extraction");
            check(json(get(user, base, IMPORTS)).size() == 1, "rejected files never create records");

            JsonNode columns = json(status(201, file(user, base, samples, "columns.pdf"), "two-column PDF accepted"));
            check(field(columns, "skills").isEmpty() && field(columns, "target").equals("应用研发")
                    && columns.path("recognition").path("warnings").toString().contains("CONFLICTING_FIELDS"),
                    "conflicting skills across columns are not merged or guessed");

            JsonNode realLayout = json(status(201, file(user, base, samples, "reordered-multipage.pdf"),
                    "reordered multi-page Chinese resume accepted"));
            check(field(realLayout, "fullName").equals("林清和")
                    && field(realLayout, "phone").equals(SYNTHETIC_RESUME_PHONE)
                    && field(realLayout, "email").equals("lin@example.invalid")
                    && field(realLayout, "target").equals("业务系统开发")
                    && field(realLayout, "summary").contains("四年业务系统实施与后端交付经验"),
                    "visual header order, unlabeled contact/target, and 个人概述 recognized");
            check(field(realLayout, "experience").contains("星河数科有限公司")
                    && field(realLayout, "experience").contains("数据迁移：逐字段核对历史记录并抽检")
                    && field(realLayout, "experience").contains("上线前完成压测与权限日志核验"),
                    "experience preserves sub-bullets with colons");
            check(field(realLayout, "evidence").contains("订单库存查询系统")
                    && field(realLayout, "evidence").contains("核心系统升级项目")
                    && !field(realLayout, "evidence").contains(SYNTHETIC_RESUME_PHONE),
                    "multi-page projects continue cleanly without header pollution");
            check(field(realLayout, "skills").contains("后端：熟练 Python 与 FastAPI")
                    && field(realLayout, "skills").contains("数据库：掌握 SQL 与多表核对"),
                    "知识技能 multiline section recognized without conflicting with project 技术栈");
            check(field(realLayout, "education").contains("示例工学院")
                    && field(realLayout, "education").contains("核心课程：数据结构与算法")
                    && !field(realLayout, "education").contains("虚构附加备注"),
                    "education continues across page break and stops at 其他信息");

            for (String name : new String[]{"image.png", "image.jpg", "scan.pdf"}) {
                JsonNode ocr = json(status(201, file(user, base, samples, name), name + " accepted"));
                check(ocr.path("recognition").path("pages").get(0).path("method").asText().equals("ocr")
                        && field(ocr, "target").equals("数据质量工程师"), name + " recognized offline by native Chinese OCR");
            }
            JsonNode mixed = json(status(201, file(user, base, samples, "mixed.pdf"), "mixed text and scanned PDF accepted"));
            check(mixed.path("recognition").path("pages").get(0).path("method").asText().equals("pdf-text")
                    && mixed.path("recognition").path("pages").get(1).path("method").asText().equals("ocr"), "mixed PDF page provenance");
            return id;
        }
    }

    private static void verifyRestore(Path db, String id, Path samples) throws Exception {
        String code = UUID.randomUUID().toString();
        try (var context = start(db, code, "", ""); HttpClient user = client()) {
            String base = base(context);
            signIn(user, base, code);
            JsonNode record = json(status(200, get(user, base, IMPORTS + "/" + id), "restore opens after restart"));
            check(field(record, "target").equals("人工校对目标"), "restored editable draft retained");
            assertVersions(record);
            check(Arrays.equals(get(user, base, IMPORTS + "/" + id + "/original").body(),
                    Files.readAllBytes(samples.resolve("text.pdf"))), "backup keeps the original bytes");
            check("legacy-is-untouched".equals(context.getBean(JdbcTemplate.class)
                    .queryForObject("SELECT value FROM legacy_material WHERE id=1", String.class)), "older table is untouched after both starts");
            status(503, file(user, base, samples, "text.pdf"), "missing local PDF parser fails clearly");
            JsonNode manual = json(status(201, file(user, base, samples, "image.png"), "validated image remains usable without OCR"));
            check(manual.path("recognition").path("pages").get(0).path("method").asText().equals("manual")
                    && manual.path("draft").isEmpty(), "manual fallback does not invent content");
        }
    }

    private static void verifyBuiltinPdfBoxAndLongPng(Path db, Path samples) throws Exception {
        String code = UUID.randomUUID().toString();
        try (var context = startBuiltin(db, code, "zh-Hans"); HttpClient user = client()) {
            String base = base(context);
            signIn(user, base, code);

            JsonNode textPdf = json(status(201, file(user, base, samples, "text.pdf"), "builtin PDFBox parses text PDF without Python"));
            check(textPdf.path("recognition").path("pages").get(0).path("method").asText().equals("pdf-text")
                    && field(textPdf, "fullName").equals("简历样本")
                    && field(textPdf, "target").equals("数据质量工程师"),
                    "builtin PDFBox extracts Chinese fields accurately");

            JsonNode multipage = json(status(201, file(user, base, samples, "reordered-multipage.pdf"), "builtin PDFBox parses multipage PDF"));
            check(field(multipage, "fullName").equals("林清和")
                    && field(multipage, "target").equals("业务系统开发")
                    && field(multipage, "evidence").contains("订单库存查询系统")
                    && field(multipage, "education").contains("示例工学院"),
                    "builtin PDFBox preserves visual order across multipage resume");

            JsonNode scanPdf = json(status(201, file(user, base, samples, "scan.pdf"), "builtin PDFBox renders scanned PDF for OCR"));
            check(scanPdf.path("recognition").path("pages").get(0).path("method").asText().equals("ocr")
                    && field(scanPdf, "target").equals("数据质量工程师"),
                    "builtin PDFBox scanned PDF fallback OCR works without Python");

            status(422, file(user, base, samples, "encrypted.pdf"), "builtin PDFBox rejects encrypted PDF");
            status(422, file(user, base, samples, "empty-password.pdf"), "builtin PDFBox rejects empty-password encrypted PDF");
            status(422, file(user, base, samples, "too-many-pages.pdf"), "builtin PDFBox rejects 9-page PDF");

            JsonNode longPng = json(status(201, file(user, base, samples, "long-vertical.png"), "long vertical PNG >6000px accepted"));
            check(longPng.path("recognition").path("pages").size() >= 2
                    && field(longPng, "fullName").equals("长图样本")
                    && field(longPng, "target").equals("后端开发工程师")
                    && field(longPng, "education").contains("示例科技大学"),
                    "long vertical PNG is sliced and OCR'd end-to-end across top and bottom");
        }
    }

    private static void assertVersions(JsonNode detail) {
        Map<String, String> targets = new java.util.HashMap<>();
        for (JsonNode version : detail.path("versions")) {
            targets.put(version.path("label").asText(), version.path("fields").path("target").asText());
        }
        check(targets.equals(Map.of("第一版", "测试初版", "第二版", "测试修订")), "both version values remain unchanged");
    }

    private static String field(JsonNode record, String key) {
        return record.path("draft").path(key).asText();
    }

    private static String requiredEnv(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing explicit fixture environment " + key);
        return value;
    }

    private static Map<String, Object> version(String title, String target) {
        return Map.of("confirmed", true, "label", title, "fields", Map.of("target", target));
    }

    private static ServletWebServerApplicationContext start(Path db, String code, String python, String language) {
        return (ServletWebServerApplicationContext) SpringApplication.run(Fixture.class,
                "--server.port=0", "--getjobs.local-access.code=" + code, "--fixture.database=" + db,
                "--getjobs.resume.python=" + python, "--getjobs.resume.ocr-language=" + language,
                "--spring.profiles.active=resume-import-test", "--logging.file.name=", "--spring.main.banner-mode=off",
                "--logging.level.root=ERROR", "--spring.output.ansi.enabled=never",
                "--mybatis-plus.global-config.banner=false");
    }

    private static ServletWebServerApplicationContext startBuiltin(Path db, String code, String language) {
        return (ServletWebServerApplicationContext) SpringApplication.run(Fixture.class,
                "--server.port=0", "--getjobs.local-access.code=" + code, "--fixture.database=" + db,
                "--getjobs.resume.python=__missing_python_fallback_test__",
                "--getjobs.resume.ocr-language=" + language,
                "--spring.profiles.active=resume-import-test", "--logging.file.name=", "--spring.main.banner-mode=off",
                "--logging.level.root=ERROR", "--spring.output.ansi.enabled=never",
                "--mybatis-plus.global-config.banner=false");
    }

    private static String base(ServletWebServerApplicationContext context) {
        return "http://127.0.0.1:" + context.getWebServer().getPort();
    }

    private static HttpClient client() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager()).connectTimeout(Duration.ofSeconds(5)).build();
    }

    private static void signIn(HttpClient user, String base, String code) throws Exception {
        status(200, jsonRequest(user, base, SESSION, "POST", Map.of("code", code)), "synthetic local browser authorized");
    }

    private static HttpResponse<byte[]> get(HttpClient client, String base, String path) throws Exception {
        return client.send(request(base, path).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static HttpResponse<byte[]> jsonRequest(HttpClient client, String base, String path, String method,
                                                    Object body) throws Exception {
        return client.send(request(base, path).header("Origin", base).header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body))).build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private static HttpResponse<byte[]> file(HttpClient client, String base, Path samples, String name) throws Exception {
        return upload(client, base, base, name, Files.readAllBytes(samples.resolve(name)));
    }

    private static HttpResponse<byte[]> upload(HttpClient client, String base, String origin, String name, byte[] content)
            throws Exception {
        String boundary = "resume-test-" + UUID.randomUUID();
        var form = new ByteArrayOutputStream();
        form.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + name
                + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        form.write(content);
        form.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
        return client.send(request(base, IMPORTS).header("Origin", origin)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(form.toByteArray())).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static HttpRequest.Builder request(String base, String path) {
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(45));
    }

    private static JsonNode json(HttpResponse<byte[]> response) throws Exception {
        return JSON.readTree(response.body());
    }

    private static HttpResponse<byte[]> status(int expected, HttpResponse<byte[]> response, String label) {
        check(expected == response.statusCode(), label + " (expected " + expected + ", got " + response.statusCode() + ")");
        return response;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        count++;
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @ComponentScan(basePackageClasses = ResumeImportController.class)
    @Import({LocalAccessConfiguration.class, LocalAccessController.class, BossResumeImageUploadConfig.class})
    static class Fixture {
        @Bean
        DataSource resumeFixtureDatabase(Environment env) {
            var db = new DriverManagerDataSource("jdbc:sqlite:" + env.getRequiredProperty("fixture.database"));
            var jdbc = new JdbcTemplate(db);
            jdbc.execute("CREATE TABLE IF NOT EXISTS legacy_material (id INTEGER PRIMARY KEY, value TEXT)");
            jdbc.update("INSERT OR IGNORE INTO legacy_material (id, value) VALUES (1, 'legacy-is-untouched')");
            return db;
        }
    }
}
