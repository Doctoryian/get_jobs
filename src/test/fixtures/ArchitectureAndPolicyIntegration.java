package com.getjobs.application.config;

import com.getjobs.application.history.LocalJobHistoryRepository;
import com.getjobs.application.mapper.BossJobDataMapper;
import com.getjobs.application.mapper.CookieMapper;
import com.getjobs.application.service.BossService;
import com.getjobs.application.service.RoleFamilyNormalizer;
import com.getjobs.worker.common.DeliverySafetyGuard;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.sqlite.SQLiteDataSource;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 架构分层与安全策略离线验证套件（由 Gradle 任务 testArchitectureGuard 执行）：
 * 1. 验证 Controller / Service / Worker 层无裸 SQL 或 JDBC 直连，Mapper 层无 ${...} SQL 注入风险；
 * 2. 验证 RoleFamilyNormalizer「同公司同类型岗位被拒」归一化与匹配规则；
 * 3. 验证 DeliverySafetyGuard 单次上限、滑动小时上限、熔断人工接管与同司同类拦截；
 * 4. 验证迁移至 Mapper / Repository 后的真实 SQLite 查询与表结构迁移。
 */
public class ArchitectureAndPolicyIntegration {

    private static final Path JAVA_ROOT = Path.of("src/main/java/com/getjobs");
    private static final Path RESOURCES_ROOT = Path.of("src/main/resources");

    private static final Pattern FORBIDDEN_JDBC_IN_UPPER_LAYERS = Pattern.compile(
            "import\\s+(java\\.sql\\.|javax\\.sql\\.DataSource|org\\.springframework\\.jdbc\\.core\\.JdbcTemplate)"
                    + "|\\bgetConnection\\s*\\("
                    + "|\\bcreateStatement\\s*\\("
                    + "|\\bprepareStatement\\s*\\("
    );

    private static final Pattern RAW_SQL_LITERAL = Pattern.compile(
            "\"[^\"]*\\b(SELECT\\s+[^\"\\n]+\\s+FROM|INSERT\\s+(OR\\s+IGNORE\\s+)?INTO|UPDATE\\s+[a-zA-Z0-9_]+\\s+SET|DELETE\\s+FROM|CREATE\\s+TABLE|DROP\\s+TABLE|ALTER\\s+TABLE|PRAGMA\\s+)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern MYBATIS_UNSAFE_INTERPOLATION = Pattern.compile("\\$\\{[^}]+}");

    private int passed = 0;
    private int failed = 0;

    public static void main(String[] args) throws Exception {
        var suite = new ArchitectureAndPolicyIntegration();
        suite.run();
        System.out.printf("Architecture & policy guard: %d passed, %d failed%n", suite.passed, suite.failed);
        if (suite.failed > 0) {
            System.exit(1);
        }
    }

    private void run() throws Exception {
        checkSqlLayeringAndNoUnsafeInterpolation();
        checkRoleFamilyNormalizer();
        checkDeliverySafetyGuard();
        checkMigratedMappersAndRepository();
    }

    private void check(String name, boolean condition) {
        if (condition) {
            passed++;
        } else {
            failed++;
            System.err.println("FAIL: " + name);
        }
    }

    private void checkSqlLayeringAndNoUnsafeInterpolation() throws IOException {
        List<String> upperViolations = new ArrayList<>();
        List<Path> guardedFiles = new ArrayList<>();
        collectJavaFiles(JAVA_ROOT.resolve("application/controller"), guardedFiles);
        collectJavaFiles(JAVA_ROOT.resolve("application/service"), guardedFiles);
        collectJavaFiles(JAVA_ROOT.resolve("worker"), guardedFiles);
        collectMatchingJavaFiles(JAVA_ROOT.resolve("application/history"), "Controller.java", guardedFiles);
        collectMatchingJavaFiles(JAVA_ROOT.resolve("application/resume"), "Controller.java", guardedFiles);
        collectMatchingJavaFiles(JAVA_ROOT.resolve("application/config"), "Controller.java", guardedFiles);

        check("guarded file list non-empty", guardedFiles.size() >= 15);
        for (Path file : guardedFiles) {
            String content = Files.readString(file, StandardCharsets.UTF_8);
            if (FORBIDDEN_JDBC_IN_UPPER_LAYERS.matcher(content).find()) {
                upperViolations.add(file + " -> JDBC/DataSource/JdbcTemplate");
            }
            if (RAW_SQL_LITERAL.matcher(content).find()) {
                upperViolations.add(file + " -> raw SQL literal");
            }
        }
        if (!upperViolations.isEmpty()) {
            System.err.println("Upper layer SQL violations:\n" + String.join("\n", upperViolations));
        }
        check("zero raw SQL or JDBC in controllers/services/workers", upperViolations.isEmpty());

        List<String> mapperViolations = new ArrayList<>();
        List<Path> mapperFiles = new ArrayList<>();
        collectJavaFiles(JAVA_ROOT.resolve("application/mapper"), mapperFiles);
        check("mapper file list non-empty", mapperFiles.size() >= 10);
        for (Path file : mapperFiles) {
            String content = Files.readString(file, StandardCharsets.UTF_8);
            if (MYBATIS_UNSAFE_INTERPOLATION.matcher(content).find()) {
                mapperViolations.add(file + " -> ${...}");
            }
        }
        if (Files.isDirectory(RESOURCES_ROOT)) {
            try (Stream<Path> walk = Files.walk(RESOURCES_ROOT)) {
                walk.filter(p -> p.toString().endsWith(".xml") && p.toString().toLowerCase().contains("mapper"))
                        .forEach(xml -> {
                            try {
                                String content = Files.readString(xml, StandardCharsets.UTF_8);
                                if (MYBATIS_UNSAFE_INTERPOLATION.matcher(content).find()) {
                                    mapperViolations.add(xml + " -> ${...}");
                                }
                            } catch (IOException e) {
                                mapperViolations.add(xml + " -> read error");
                            }
                        });
            }
        }
        if (!mapperViolations.isEmpty()) {
            System.err.println("Mapper interpolation violations:\n" + String.join("\n", mapperViolations));
        }
        check("zero unsafe ${...} interpolation in mappers", mapperViolations.isEmpty());
    }

    private void checkRoleFamilyNormalizer() {
        String key = RoleFamilyNormalizer.buildCompanyRoleKey("星辰科技", "高级Java开发工程师（深圳·急招）");
        check("buildCompanyRoleKey normalizes senior Java title", "星辰科技::java后端".equals(key));
        check("matches same company same role family with different HR title",
                RoleFamilyNormalizer.matchesRule(key, "星辰科技", "Java后端研发工程师 20-35K"));
        check("does not block different role family in same company",
                !RoleFamilyNormalizer.matchesRule(key, "星辰科技", "高级产品经理"));
        check("does not block same role family in different company",
                !RoleFamilyNormalizer.matchesRule(key, "银河科技", "Java后端开发工程师"));

        String truncatedKey = RoleFamilyNormalizer.buildCompanyRoleKey("星河信息科技...", "资深业务系统开发工程师");
        check("matches truncated Boss chat company prefix (>=4 chars)",
                RoleFamilyNormalizer.matchesRule(truncatedKey, "星河信息科技有限公司", "业务系统开发（深圳）"));
        check("rejects blank or unspecified company/title",
                RoleFamilyNormalizer.buildCompanyRoleKey("未知", "Java开发").isEmpty()
                        && RoleFamilyNormalizer.buildCompanyRoleKey("星辰科技", "").isEmpty());
    }

    private void checkDeliverySafetyGuard() {
        var guard = new DeliverySafetyGuard(3, 2, 0, 0, 2);
        Set<String> rejected = Set.of("星辰科技::java后端");

        long t0 = 1_700_000_000_000L;
        var skip = guard.checkBeforeDeliveryAt(t0, "星辰科技", "资深Java服务端研发", rejected);
        check("safety guard skips rejected company-role", skip.decision() == DeliverySafetyGuard.Decision.SKIP_COMPANY_ROLE_REJECTED);
        check("skipped job does not stop run", !skip.shouldStopRun());

        var allow1 = guard.checkBeforeDeliveryAt(t0, "星辰科技", "高级产品经理", rejected);
        check("safety guard allows different role at same company", allow1.allowed());
        guard.recordDeliverySuccessAt(t0);

        var allow2 = guard.checkBeforeDeliveryAt(t0 + 1000, "银河科技", "Java开发", rejected);
        check("safety guard allows second delivery within hourly limit", allow2.allowed());
        guard.recordDeliverySuccessAt(t0 + 1000);

        var hourlyStop = guard.checkBeforeDeliveryAt(t0 + 2000, "清风科技", "Java开发", rejected);
        check("safety guard enforces hourly sliding cap", hourlyStop.decision() == DeliverySafetyGuard.Decision.STOP_HOURLY_LIMIT);
        check("hourly cap stops run", hourlyStop.shouldStopRun());

        long afterHour = t0 + 61L * 60L * 1000L;
        var allow3 = guard.checkBeforeDeliveryAt(afterHour, "清风科技", "Java开发", rejected);
        check("hourly cap recovers after window expires", allow3.allowed());
        guard.recordDeliverySuccessAt(afterHour);

        var runStop = guard.checkBeforeDeliveryAt(afterHour + 1000, "朗月科技", "Java开发", rejected);
        check("safety guard enforces single-run cap", runStop.decision() == DeliverySafetyGuard.Decision.STOP_RUN_LIMIT);

        var breakerGuard = new DeliverySafetyGuard(10, 10, 0, 0, 2);
        check("first error does not trip breaker", !breakerGuard.recordErrorAndCheckBreaker("BOSS", "timeout", null));
        check("second consecutive error trips breaker", breakerGuard.recordErrorAndCheckBreaker("BOSS", "slider", null));
        var tripped = breakerGuard.checkBeforeDeliveryAt(t0, "任意公司", "前端开发", Set.of());
        check("tripped breaker requires human takeover", tripped.decision() == DeliverySafetyGuard.Decision.STOP_HUMAN_TAKEOVER);
    }

    private void checkMigratedMappersAndRepository() throws Exception {
        Path tempDir = Files.createTempDirectory("getjobs-arch-test-");
        try {
            SQLiteDataSource ds = new SQLiteDataSource();
            ds.setUrl("jdbc:sqlite:" + tempDir.resolve("arch.db"));
            var transactions = new TransactionTemplate(new DataSourceTransactionManager(ds));
            Configuration cfg = new Configuration(new Environment("test", new JdbcTransactionFactory(), ds));
            cfg.addMapper(BossJobDataMapper.class);
            cfg.addMapper(CookieMapper.class);
            SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(cfg);

            // 1. CookieMapper DDL + BossJobDataMapper migration & stats
            try (SqlSession session = factory.openSession(true)) {
                CookieMapper cookieMapper = session.getMapper(CookieMapper.class);
                cookieMapper.createCookieTableIfNotExists();
                cookieMapper.createCookiePlatformIndexIfNotExists();
            }

            JdbcTemplate jdbc = new JdbcTemplate(ds);
            jdbc.execute("CREATE TABLE boss_config (id INTEGER PRIMARY KEY, say_hi TEXT)");
            jdbc.execute("INSERT INTO boss_config VALUES (1, '测试招呼语')");
            jdbc.execute("""
                    CREATE TABLE boss_data (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        company_name TEXT,
                        encrypt_id TEXT, encrypt_user_id TEXT,
                        job_name TEXT, salary TEXT,
                        location TEXT, experience TEXT, degree TEXT,
                        hr_name TEXT, hr_position TEXT, hr_active_status TEXT,
                        delivery_status TEXT, job_description TEXT, job_url TEXT,
                        recruitment_status TEXT, company_address TEXT, industry TEXT,
                        introduce TEXT, financing_stage TEXT, company_scale TEXT,
                        created_at TEXT, updated_at TEXT
                    )
                    """);
            jdbc.update("""
                    INSERT INTO boss_data (encrypt_id, encrypt_user_id, company_name, job_name, salary, location,
                        experience, degree, hr_name, hr_active_status, delivery_status, job_url, created_at)
                    VALUES ('e1', 'u1', '合成科技', 'Java后端开发', '20-30K', '深圳', '3-5年', '本科', '张HR', '刚刚活跃', '已投递',
                        'https://www.zhipin.com/job_detail/e1.html', '2026-11-30')
                    """);

            try (SqlSession session = factory.openSession(true)) {
                BossJobDataMapper bossMapper = session.getMapper(BossJobDataMapper.class);
                BossService service = new BossService(null, null, null, null, bossMapper, transactions);
                service.ensureRepeatChatColumn();
                var stats = service.getBossStats();
                check("migrated BossService.getBossStats total=1", stats.kpi.total == 1);
                check("migrated BossService.getBossStats delivered=1", stats.kpi.delivered == 1);
                check("migrated BossService.getBossStats avgMonthlyK=25.0",
                        stats.kpi.avgMonthlyK != null && Math.abs(stats.kpi.avgMonthlyK - 25.0) < 0.01);
            }

            // 2. LocalJobHistoryRepository read-only allowlist query
            var repo = new LocalJobHistoryRepository(jdbc);
            check("LocalJobHistoryRepository supports boss", repo.supportsSource("boss"));
            check("LocalJobHistoryRepository rejects arbitrary SQL injection source key",
                    !repo.supportsSource("boss_data; DROP TABLE boss_data;--"));
            var page = repo.listPage("boss", 1, 10);
            check("LocalJobHistoryRepository reads boss row cleanly",
                    page.available() && page.total() == 1 && page.items().size() == 1
                            && "合成科技".equals(page.items().get(0).company())
                            && page.items().get(0).sourceApplied());
            checkBossMigrationRollback(ds, jdbc, transactions);
        } finally {
            try (Stream<Path> walk = Files.walk(tempDir)) {
                walk.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                });
            }
        }
    }

    private void checkBossMigrationRollback(SQLiteDataSource ds, JdbcTemplate jdbc, TransactionTemplate transactions) {
        var config = new Configuration(new Environment("boss-migration", new SpringManagedTransactionFactory(), ds));
        config.addMapper(BossJobDataMapper.class);
        var session = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(config));
        var mapper = session.getMapper(BossJobDataMapper.class);
        var failingMapper = (BossJobDataMapper) Proxy.newProxyInstance(
                BossJobDataMapper.class.getClassLoader(), new Class<?>[]{BossJobDataMapper.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("renameBossDataNewTable")) {
                        throw new IllegalStateException("fixture: rename failed");
                    }
                    try {
                        return method.invoke(mapper, arguments);
                    } catch (InvocationTargetException error) {
                        throw error.getCause();
                    }
                });
        String columnsSql = "SELECT name FROM pragma_table_info('boss_data') ORDER BY cid";
        var oldColumns = jdbc.queryForList(columnsSql, String.class);
        var oldRows = jdbc.queryForList("SELECT * FROM boss_data");
        var failed = new BossService(null, null, null, null, failingMapper, transactions).reloadBossData();
        check("Boss refresh reports the injected rename failure", Boolean.FALSE.equals(failed.get("success"))
                && String.valueOf(failed.get("message")).contains("fixture: rename failed"));
        boolean legacySchemaRestored = oldColumns.equals(jdbc.queryForList(columnsSql, String.class));
        check("refresh rolls back the original Boss table and row", legacySchemaRestored
                && oldRows.equals(jdbc.queryForList("SELECT * FROM boss_data")));
        boolean noStagingTable = Boolean.FALSE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM sqlite_schema WHERE type='table' AND name='boss_data_new')", Boolean.class));
        check("refresh rollback removes the staging table", noStagingTable);
        if (!legacySchemaRestored || !noStagingTable) return;

        var service = new BossService(null, null, null, null, mapper, transactions);
        var retried = service.reloadBossData();
        check("Boss refresh can retry safely after rollback", Boolean.TRUE.equals(retried.get("success"))
                && jdbc.queryForList(columnsSql, String.class).subList(0, 3).equals(List.of("id", "encrypt_id", "encrypt_user_id"))
                && oldRows.equals(jdbc.queryForList("SELECT * FROM boss_data")));
        check("refresh is idempotent after successful migration", Boolean.TRUE.equals(service.reloadBossData().get("success"))
                && oldRows.equals(jdbc.queryForList("SELECT * FROM boss_data")));
    }

    private static void collectJavaFiles(Path dir, List<Path> target) throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(p -> p.toString().endsWith(".java")).forEach(target::add);
        }
    }

    private static void collectMatchingJavaFiles(Path dir, String suffix, List<Path> target) throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(p -> p.getFileName().toString().endsWith(suffix)).forEach(target::add);
        }
    }
}
