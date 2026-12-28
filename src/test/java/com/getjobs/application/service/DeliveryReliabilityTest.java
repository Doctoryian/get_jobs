package com.getjobs.application.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.getjobs.application.config.LocalAccessConfiguration;
import com.getjobs.application.config.LocalAccessController;
import com.getjobs.application.controller.BossController;
import com.getjobs.application.controller.JobController;
import com.getjobs.application.controller.LiepinController;
import com.getjobs.application.controller.ResumeMatchController;
import com.getjobs.application.controller.ZhilianController;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.entity.LiepinEntity;
import com.getjobs.application.mapper.BossJobDataMapper;
import com.getjobs.application.mapper.ConfigMapper;
import com.getjobs.application.mapper.Job51Mapper;
import com.getjobs.application.mapper.JobMatchCandidateMapper;
import com.getjobs.application.mapper.LiepinMapper;
import com.getjobs.application.mapper.ZhilianJobDataMapper;
import com.getjobs.worker.common.DeliveryAttempt;
import com.getjobs.worker.common.DeliverySafetyGuard;
import com.getjobs.worker.common.HumanBehaviorPacer;
import com.getjobs.worker.liepin.Liepin;
import com.getjobs.worker.manager.PlaywrightManager;
import com.getjobs.worker.service.*;
import com.getjobs.worker.utils.PlaywrightUtil;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import org.apache.ibatis.mapping.Environment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.getjobs.application.service.ScheduledDeliveryService.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 真实 SQLite 事务、调度和点击边界；页面、通知和招聘平台全部隔离。 */
class DeliveryReliabilityTest {
    private final PlaywrightManager browser = mock(PlaywrightManager.class);
    private final AiService ai = mock(AiService.class);
    private final JobStartGate gate = new JobStartGate();
    private final Locator button = mock(Locator.class);
    private final Job51JobService jobs = mock(Job51JobService.class);
    private final JobMatchCandidateEntity row = new JobMatchCandidateEntity();
    private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
    private ConfigService config;
    private ResumeMatchService pool;
    private AccountRiskService risk;
    private ScheduledDeliveryService scheduler;
    private ResumeMatchController api;
    private LiepinController single;
    private Map<String, Object> selection;
    private JdbcTemplate db;

    @BeforeEach
    void fixture(@TempDir Path dir) {
        var source = new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("fixture.db"));
        db = new JdbcTemplate(source);
        db.execute("""
                CREATE TABLE config (id INTEGER PRIMARY KEY, config_key TEXT UNIQUE, config_value TEXT,
                  config_type TEXT, category TEXT, description TEXT, created_at TEXT, updated_at TEXT)
                """);
        var mybatis = new MybatisConfiguration();
        mybatis.setEnvironment(new Environment("test", new SpringManagedTransactionFactory(), source));
        mybatis.addMapper(ConfigMapper.class);
        var sessions = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(mybatis));
        var proxy = new ProxyFactory(new ConfigService(sessions.getMapper(ConfigMapper.class), null, null, null, null));
        proxy.setProxyTargetClass(true);
        var interceptor = new TransactionInterceptor();
        interceptor.setTransactionManager(new DataSourceTransactionManager(source));
        interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        proxy.addAdvice(interceptor);
        config = (ConfigService) proxy.getProxy();
        when(ai.scoringKey()).thenReturn(AiService.ScoringKey.PRESENT);
        config.batchUpdateConfigs(Map.of(KEY_DAILY_LIMIT, "1", KEY_ENABLED, "false", KEY_MODE, "deliver",
                KEY_PLATFORMS, "liepin", KEY_TIMES, "09:30", ResumeMatchService.KEY_CROSS_PLATFORM_DEDUP, "false"));
        risk = new AccountRiskService(config, null);
        pool = spy(new ResumeMatchService(mock(JobMatchCandidateMapper.class), config, ai,
                null, null, null, null, new ObjectMapper()));
        ReflectionTestUtils.setField(pool, "accountRiskService", risk);
        doReturn(1L).when(pool).beginRound();
        doReturn(true).when(pool).markCandidateAction(any());
        row.setId(1L);
        row.setPlatform("liepin");
        row.setJobUrl("https://www.liepin.com/job/100.shtml");
        row.setCompanyName("合成公司");
        row.setJobName("合成岗位");
        row.setScore(95);
        row.setDecision("MATCH");
        row.setDelivered(0);
        pool.attachDeliveryReviews(List.of(row), 70);
        doReturn(List.of(row)).when(pool).findCandidatesByIds(List.of(1L), false);
        selection = Map.of("sameAccount", true, "candidateIds", List.of(1L), "expectedGreetings", Map.of("1", ""),
                "expectedReviews", Map.of("1", row.getDeliveryReview().revision()));

        var page = mock(Page.class);
        var context = mock(BrowserContext.class);
        var detail = mock(Page.class);
        when(browser.getLiepinPage()).thenReturn(page);
        when(browser.isLoggedIn(anyString())).thenReturn(true);
        when(browser.callOnPlaywright(any())).thenAnswer(call -> call.<Callable<?>>getArgument(0).call());
        when(page.context()).thenReturn(context);
        when(context.newPage()).thenReturn(detail);
        when(detail.url()).thenReturn(row.getJobUrl());
        when(detail.locator(anyString())).thenReturn(button);
        when(button.first()).thenReturn(button);
        when(button.count()).thenReturn(1);
        when(button.isVisible()).thenReturn(true);
        when(button.innerText()).thenReturn("聊一聊");
        var worker = new Liepin();
        ReflectionTestUtils.setField(worker, "resumeMatchService", pool);
        ReflectionTestUtils.setField(worker, "accountRiskService", risk);
        @SuppressWarnings("unchecked") ObjectProvider<Liepin> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(worker);
        var taskConfig = mock(ConfigService.class);
        var service = new LiepinJobService(browser, taskConfig, pool, mock(NotificationService.class), provider, gate);
        scheduler = new ScheduledDeliveryService(config, pool, null, risk, browser, mock(BossJobService.class),
                service, jobs, mock(ZhilianJobService.class), gate);
        api = new ResumeMatchController(pool, scheduler);
        single = new LiepinController();
        ReflectionTestUtils.setField(single, "liepinJobService", service);
        ReflectionTestUtils.setField(single, "playwrightManager", browser);
        ReflectionTestUtils.setField(single, "resumeMatchService", pool);
    }

    private void withQueue(Runnable assertions) {
        var wait = mockStatic(PlaywrightUtil.class);
        try (wait; var async = mockStatic(CompletableFuture.class); var pace = mockStatic(HumanBehaviorPacer.class)) {
            // 只消除随机顺序和等待；Mockito 默认的空列表会让多平台测试根本不执行任务。
            pace.when(() -> HumanBehaviorPacer.shuffledCopy(anyList()))
                    .thenAnswer(call -> List.copyOf(call.<List<?>>getArgument(0)));
            async.when(() -> CompletableFuture.runAsync(any(Runnable.class))).thenAnswer(call -> {
                tasks.add(call.getArgument(0));
                return new CompletableFuture<Void>();
            });
            assertions.run();
        }
    }

    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @Import({LocalAccessConfiguration.class, LocalAccessController.class, ResumeMatchController.class,
            BossController.class, JobController.class, LiepinController.class, ZhilianController.class})
    static class IsolatedHttp {}

    @Test void onlyAnExplicitConfirmationCanReachAutomaticDeliveryOverHttp() throws Exception {
        var app = new SpringApplication(IsolatedHttp.class);
        List<JobPlatformService> workers = List.of(mock(BossJobService.class), mock(LiepinJobService.class),
                jobs, mock(ZhilianJobService.class));
        for (var worker : workers) when(worker.startAsync(eq(false), isNull(), isNull(), any())).thenReturn(true);
        app.addInitializers(ctx -> {
            var beans = ctx.getBeanFactory();
            beans.registerSingleton("scheduledDeliveryService", scheduler);
            beans.registerSingleton("resumeMatchService", pool);
            beans.registerSingleton("playwrightManager", browser);
            for (var worker : workers) beans.registerSingleton(worker.getClass().getSimpleName(), worker);
            for (var type : List.of(CookieService.class, LiepinService.class, Job51Service.class, ZhilianService.class)) {
                beans.registerSingleton(type.getSimpleName(), mock(type));
            }
        });
        String code = UUID.randomUUID().toString();
        try (var context = (ServletWebServerApplicationContext) app.run("--server.address=127.0.0.1", "--server.port=0",
                "--getjobs.local-access.code=" + code, "--logging.file.name=", "--logging.level.root=ERROR",
                "--spring.main.banner-mode=off", "--getjobs.local-access.dev-proxy-enabled=false");
             var client = HttpClient.newBuilder().cookieHandler(new CookieManager()).build()) {
            var base = "http://127.0.0.1:" + context.getWebServer().getPort();
            var json = new ObjectMapper();
            class Local {
                String request(String path, String method, String body, String origin, int status) throws Exception {
                    var req = HttpRequest.newBuilder(URI.create(base + "/api/" + path)).timeout(Duration.ofSeconds(10))
                            .header("Origin", origin).header("Content-Type", "application/json")
                            .method(method, HttpRequest.BodyPublishers.ofString(body)).build();
                    var result = client.send(req, HttpResponse.BodyHandlers.ofString());
                    assertEquals(status, result.statusCode(), path);
                    assertFalse(result.body().contains(code));
                    return result.body();
                }
                String post(String path, String body, int status) throws Exception {
                    return request(path, "POST", body, base, status);
                }
            }
            var http = new Local();
            String confirmed = "{\"confirmed\":true}";
            var reviewEndpoints = List.of("match/candidates/1/greeting/fill", "match/selected-batch/acknowledge");
            for (String endpoint : reviewEndpoints) http.post(endpoint, "{}", 401);
            http.post("boss/start", confirmed, 401);
            http.post("match/selected-batch/resume", "{}", 401);
            http.post("local-access/session", json.writeValueAsString(Map.of("code", code)), 200);
            http.request("boss/start", "POST", confirmed, "https://outside.invalid", 403);
            for (String endpoint : reviewEndpoints) {
                http.request(endpoint, "POST", "{}", "https://outside.invalid", 403);
                http.post(endpoint, "{}", 400);
                http.post(endpoint, "{\"confirmed\":\"true\",\"reviewed\":\"true\"}", 400);
            }
            for (String endpoint : List.of("boss/start", "boss/execute", "liepin/start", "51job/start", "zhilian/start")) {
                for (String body : List.of("", "{}", "{\"confirmed\":false}", "{\"confirmed\":\"true\"}")) {
                    assertTrue(http.post(endpoint, body, 400).contains("确认"));
                }
                when(ai.scoringKey()).thenReturn(AiService.ScoringKey.MISSING);
                assertTrue(http.post(endpoint, confirmed, 400).contains("本人核对"));
                when(ai.scoringKey()).thenReturn(AiService.ScoringKey.INVALID);
                assertTrue(http.post(endpoint, confirmed, 400).contains("配置异常"));
                when(ai.scoringKey()).thenReturn(AiService.ScoringKey.PRESENT);
                assertTrue(http.post(endpoint, confirmed, 200).contains("已受理"));
            }
            verify(workers.getFirst(), times(2)).startAsync(eq(false), isNull(), isNull(), any());
            for (var worker : workers.subList(1, 4)) verify(worker).startAsync(eq(false), isNull(), isNull(), any());
            for (String value : List.of("null", "false", "\"true\"", "1")) {
                String body = "{\"mode\":\"deliver\",\"platforms\":[\"51job\"],\"confirmed\":" + value + "}";
                assertTrue(http.post("match/run-all", body, 400).contains("确认"));
            }
            http.post("match/run-all", "{\"mode\":\"deliver\",\"platforms\":[\"51job\"]}", 400);
            var status = json.readTree(http.request("match/schedule", "GET", "", base, 200)).path("data");
            String revision = status.path("scheduleRevision").asText();
            assertEquals(scheduler.loadConfig().revision(), revision);
            http.request("match/schedule", "PUT", "{\"enabled\":true,\"confirmed\":\"true\"}", base, 400);
            http.request("match/schedule", "PUT", "{\"deliverySlots\":80}", base, 400);
            http.post("match/schedule/deliver-now", "{\"scheduleRevision\":\"" + revision + "\"}", 400);
            http.post("match/schedule/deliver-now", "{\"scheduleRevision\":\"old\",\"confirmed\":true}", 409);
            String update = json.writeValueAsString(Map.of("scheduleRevision", revision, "dailyLimit", 2));
            http.request("match/schedule", "PUT", update, base, 200);
            http.request("match/schedule", "PUT", update, base, 409);
            assertEquals(2, scheduler.loadConfig().dailyLimit());
            assertFalse(scheduler.loadConfig().enabled());
            assertFalse(gate.busy());
            // 核实过的旧岗不能再混入下面的两岗清单；另取一岗验证通用占位的 HTTP 边界。
            var previous = new JobMatchCandidateEntity();
            previous.setId(3L);
            previous.setPlatform("liepin");
            var pending = pool.reserveDelivery("liepin", List.of(previous));
            http.request("match/candidates", "DELETE", "", base, 409);
            http.post("match/ack-delivery", "{\"reviewed\":true,\"id\":\"old\"}", 409);
            http.post("match/ack-delivery", json.writeValueAsString(Map.of("id", pending.id())), 400);
            assertTrue(http.post("match/ack-delivery", json.writeValueAsString(Map.of(
                    "id", pending.id(), "reviewed", true)), 200).contains("未启动或重试"));
            assertNull(pool.pendingDelivery());
            assertEquals(1, pool.getTodayDeliveredCount());
            verify(browser, never()).ensureReady();
            assertTrue(pool.protectedFromAutomaticDelivery(previous.getId()));
            assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                    () -> pool.checkRetryConfirmation(List.of(row, previous), null));
            var other = secondCandidate();
            withQueue(() -> {
                assertTrue(api.deliverSelectedAcrossPlatforms(twoJobs(other)).getStatusCode().is2xxSuccessful());
                scheduler.stopQueueAndWorkers();
                tasks.remove().run();
            });
            var saved = batch();
            var ref = Map.of("batchId", saved.path("id").asText(), "version", saved.path("version").asLong());
            var refBody = json.writeValueAsString(ref);
            for (String endpoint : List.of("boss/start", "boss/execute", "liepin/start", "51job/start", "zhilian/start")) {
                assertTrue(http.post(endpoint, confirmed, 400).contains("最近定向任务"));
            }
            assertTrue(http.post("match/run-all", "{\"confirmed\":true,\"mode\":\"deliver\"}", 400)
                    .contains("最近定向任务"));
            assertTrue(http.post("match/schedule/deliver-now", json.writeValueAsString(Map.of(
                    "scheduleRevision", scheduler.loadConfig().revision(), "confirmed", true)), 400).contains("最近定向任务"));
            assertFalse(gate.busy());
            http.request("match/selected-batch/end", "POST", refBody, "https://outside.invalid", 403);
            var preview = json.readTree(http.post("match/selected-batch/review", refBody, 200)).path("data");
            assertEquals(2, preview.path("items").size());
            assertFalse(gate.busy());
            http.post("match/selected-batch/resume", refBody, 400);
            http.post("match/selected-batch/end", refBody, 400);
            var end = new java.util.HashMap<String, Object>(ref);
            end.put("confirmed", true);
            http.post("match/selected-batch/end", json.writeValueAsString(end), 200);
            http.post("match/selected-batch/review", refBody, 409);
            assertEquals("ENDED", batch().path("items").get(0).path("state").asText());
            verify(button, never()).click();
        }
    }

    @Test void rejectedEditNeverEnablesAnOldDeliverySchedule() {
        var reply = api.updateSchedule(Map.of("enabled", true, "timesText", "27:61", "mode", "scan"));
        assertEquals(400, reply.getStatusCode().value());
        assertFalse(scheduler.loadConfig().enabled());
        assertEquals("deliver", scheduler.loadConfig().mode());
        assertEquals(List.of("09:30"), scheduler.loadConfig().times());
    }

    @Test void scheduleWriteFailureRollsBackEveryKey() {
        db.execute("""
                CREATE TRIGGER reject_limit BEFORE UPDATE ON config WHEN new.config_key = 'SCHEDULE_DAILY_LIMIT'
                BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END
                """);
        var before = scheduler.loadConfig();
        assertThrows(RuntimeException.class, () ->
                scheduler.updateIfCurrent(before.revision(), true, "10:15", false, List.of("51job"), 2, "scan", false));
        assertEquals(before, scheduler.loadConfig());
    }

    @Test void confirmedQueueStopsBeforeOpeningTheNextPlatformWhenItsBudgetIsUsed() {
        var item = new JobMatchCandidateEntity();
        item.setPlatform("51job");
        item.setId(23L);
        when(jobs.executeDeliveryWithOptions(eq(false), eq(1), isNull(), any(), any())).thenAnswer(inv -> {
            var reservation = pool.reserveDelivery("51job", List.of(item));
            pool.finishDelivery(reservation.id());
            return 1;
        });
        withQueue(() -> {
            assertEquals(200, api.runAllPlatforms(Map.of("mode", "deliver", "confirmed", true,
                    "platforms", List.of("51job", "liepin"))).getStatusCode().value());
            tasks.remove().run();
            verify(jobs).executeDeliveryWithOptions(eq(false), eq(1), isNull(), any(), any());
            verify(browser, never()).isLoggedIn("liepin");
            assertEquals(1, pool.getTodayDeliveredCount());
            assertEquals(1, risk.getHourlyDeliveredCount());
            assertTrue(scheduler.getStatusMap().get("lastSummary").toString().contains("额度已用完"));
            assertFalse(gate.busy());
        });
    }

    @Test void unknownProviderCannotArmRulesOrClickEvenWithLegacyCredentials() {
        var service = new AiService(config, null);
        try {
            ReflectionTestUtils.setField(pool, "aiService", service);
            config.writeConfig("AI_PROVIDER", "retired-provider");
            var revision = scheduler.loadConfig().revision();
            withQueue(() -> {
                assertThrows(Rejected.class, () -> scheduler.startQueueRun("deliver", List.of("boss"), null, null, "桌面", null));
                assertThrows(Rejected.class, () -> scheduler.updateIfCurrent(revision, true, null, null, null, null, "deliver", true));
                assertTrue(tasks.isEmpty());
                assertFalse(gate.busy());
            });
            var status = scheduler.getStatusMap();
            assertEquals(false, status.get("noAiKey"));
            assertTrue(String.valueOf(status.get("aiConfigError")).contains("服务商"));
            config.writeConfig("API_KEY", "synthetic");
            assertNotNull(pool.automaticStartBlock(), "不能读取过往的旧密钥来允许自动操作");
            row.setPlatform("boss");
            var guard = pool.createSafetyGuard(1);
            assertFalse(DeliveryAttempt.click(pool, guard, "boss", List.of(row), () -> false, () -> true, button::click));
            verify(button, never()).click();
            assertEquals(0, pool.getTodayDeliveredCount());
            assertNull(pool.pendingDelivery());
        } finally {
            service.closeHttpClient();
        }
    }

    @Test void missingKeyDoesNotArmAutomaticTasksOrBlockPreview() {
        config.writeConfig(KEY_PLATFORMS, "51job");
        when(ai.scoringKey()).thenReturn(AiService.ScoringKey.MISSING);
        var revision = scheduler.loadConfig().revision();
        withQueue(() -> {
            assertTrue(assertThrows(Rejected.class, () ->
                    scheduler.startQueueRun("deliver", List.of("boss"), null, null, "桌面", null))
                    .getMessage().contains("本人核对"));
            assertThrows(Rejected.class, () -> scheduler.deliverNow(revision));
            assertThrows(Rejected.class, () ->
                    scheduler.updateIfCurrent(revision, true, null, null, null, null, "deliver", true));
            assertFalse(scheduler.loadConfig().enabled());
            assertEquals(true, scheduler.getStatusMap().get("noAiKey"));
            assertTrue(tasks.isEmpty());
            assertFalse(gate.busy());
            assertTrue(scheduler.triggerNow(revision));
            tasks.remove().run();
            verify(jobs).executeDeliveryWithOptions(eq(true), isNull(), anyInt(), any(), any());
            verify(button, never()).click();
            assertEquals(0, pool.getTodayDeliveredCount());
            assertNull(pool.pendingDelivery());
            var saved = scheduler.updateIfCurrent(revision, true, null, null, null, null, "scan", false);
            assertEquals(true, saved.get("enabled"));
            assertEquals("scan", saved.get("mode"));
        });
    }

    @Test void keyLostAfterAdmissionPreventsHandoffAndEvenALastMomentAutomaticClick() {
        withQueue(() -> {
            assertEquals(200, single.startLiepinJob(Map.of("confirmed", true)).getStatusCode().value());
            when(ai.scoringKey()).thenReturn(AiService.ScoringKey.MISSING);
            tasks.remove().run();
            verify(browser, never()).ensureReady();
            assertFalse(gate.busy());
        });
        row.setPlatform("boss");
        row.setDecision("NO_AI");
        var guard = pool.createSafetyGuard(1);
        when(ai.scoringKey()).thenReturn(AiService.ScoringKey.PRESENT);
        assertFalse(DeliveryAttempt.click(pool, guard, "boss", List.of(row), () -> false, () -> {
            when(ai.scoringKey()).thenReturn(AiService.ScoringKey.MISSING);
            return true;
        }, button::click));
        verify(button, never()).click();
        assertTrue(guard.getTrippedReason().contains("本人核对"));
        assertEquals(0, pool.getTodayDeliveredCount());
        assertEquals(0, risk.getHourlyDeliveredCount());
        assertNull(pool.pendingDelivery());
    }

    @Test void trialNeverDeliversEvenWhenSavedModeIsDelivery() {
        config.writeConfig(KEY_PLATFORMS, "51job");
        withQueue(() -> {
            assertEquals(409, api.triggerScheduleNow(Map.of("scheduleRevision", "old")).getStatusCode().value());
            assertTrue(tasks.isEmpty());
            assertTrue(api.triggerScheduleNow(null).getStatusCode().is2xxSuccessful());
            tasks.remove().run();
            verify(jobs).executeDeliveryWithOptions(eq(true), isNull(), anyInt(), any(), any());
            verify(jobs, never()).executeDeliveryWithOptions(eq(false), any(), any(), any(), any());
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"liepin", "51job", "zhilian"})
    void silentClickKeepsTheHoldAndDoesNotAdvanceTheNextSelectedJob(String platform) {
        var second = secondCandidate();
        row.setPlatform(platform);
        row.setJobUrl(switch (platform) {
            case "51job" -> "https://jobs.51job.com/shanghai/123.html";
            case "zhilian" -> "https://www.zhaopin.com/jobdetail/abc123.htm";
            default -> "https://www.liepin.com/job/100.shtml";
        });
        pool.attachDeliveryReviews(List.of(row), 70);
        pool.beginSelection(List.of(row, second));
        pool.checkSelectedItem(row);
        var page = mock(Page.class);
        var empty = mock(Locator.class);
        when(empty.count()).thenReturn(0);
        when(page.locator(anyString())).thenAnswer(inv -> {
            String selector = inv.getArgument(0);
            if (selector.contains("role=alert") || selector.contains("textarea") || selector.contains("chat-input")
                    || selector.contains("contenteditable") || selector.contains("继续沟通")) return empty;
            return button;
        });
        when(page.url()).thenReturn(row.getJobUrl());
        when(button.innerText()).thenReturn("liepin".equals(platform) ? "聊一聊" : "申请职位");
        when(button.isVisible()).thenReturn(true);
        when(button.isDisabled()).thenReturn(false);
        var guard = pool.createSafetyGuard(2);
        assertFalse(DeliveryAttempt.clickSelected(pool, guard, row, () -> false,
                () -> true, page, button, () -> false));
        verify(button).click();
        assertTrue(guard.isTripped());
        assertEquals("UNCERTAIN", batch().at("/items/0/state").asText());
        assertEquals("WAITING", batch().at("/items/1/state").asText());
        assertEquals(List.of(row.getId()), pool.pendingDelivery().candidateIds());
        verify(pool, never()).markCandidateAction(any());
    }

    private JobMatchCandidateEntity selectedBoss(long id) {
        var candidate = new JobMatchCandidateEntity();
        candidate.setId(id);
        candidate.setPlatform("boss");
        candidate.setDelivered(0);
        candidate.setJobUrl("https://www.zhipin.com/job_detail/fixture" + id + ".html");
        candidate.setDeliveryReview(new JobMatchCandidateEntity.DeliveryReview(
                "a".repeat(64), "合成问候", null, null, 0, null, null));
        return candidate;
    }

    @Test void confirmedPlatformTextCanFinishAsAttachmentDeclinedWithoutReleasingQuota() {
        var item = selectedBoss(81);
        pool.beginSelection(List.of(item));
        var reservation = pool.reserveDelivery("boss", List.of(item));
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> pool.noteSelectedSignal(item, SelectedDeliveryQueue.Reason.ATTACHMENT_DECLINED));
        pool.noteSelectedSignal(item, SelectedDeliveryQueue.Reason.PLATFORM_TEXT);
        pool.noteSelectedSignal(item, SelectedDeliveryQueue.Reason.ATTACHMENT_DECLINED);
        pool.finishDelivery(reservation.id());
        assertEquals("PARTIAL", pool.selectedBatch().items().getFirst().state().name());
        assertEquals(1, pool.getTodayDeliveredCount());
        assertNull(pool.pendingDelivery());
    }

    @Test void unverifiedImageDoesNotEraseAnEarlierSafetyErrorOrDoubleCount() {
        var item = selectedBoss(82);
        pool.beginSelection(List.of(item));
        doReturn(true).when(pool).isRecordedSelectionCurrent(item);
        var guard = new DeliverySafetyGuard(3, 3, 0, 0, 2);
        assertFalse(guard.recordErrorAndCheckBreaker("boss", "first", null));
        assertFalse(DeliveryAttempt.perform(pool, guard, "boss", List.of(item), () -> false, () -> true,
                () -> { pool.noteSelectedSignal(item, SelectedDeliveryQueue.Reason.TEXT); return true; },
                false, ignored -> { throw new DeliveryAttempt.ForReview(SelectedDeliveryQueue.Reason.IMAGE_UNVERIFIED); }));
        assertFalse(guard.isTripped());
        assertEquals(2, guard.remainingDeliverySlots());
        assertTrue(guard.recordErrorAndCheckBreaker("boss", "second", null));
    }

    @Test void isolatedResultsKeepQuotaAndNeverReenterTheBatchOrDisappearOnRestart() {
        config.writeConfig(KEY_DAILY_LIMIT, "5");
        var a = selectedBoss(11);
        var b = selectedBoss(12);
        var c = selectedBoss(13);
        var rows = List.of(a, b, c);
        pool.beginSelection(rows);
        doReturn(List.of(a)).when(pool).findCandidatesByIds(List.of(a.getId()), false);
        doReturn(true).when(pool).isRecordedSelectionCurrent(b);
        var guard = pool.createSafetyGuard(3);
        assertFalse(DeliveryAttempt.perform(pool, guard, "boss", List.of(a), () -> false, () -> true,
                () -> { throw new DeliveryAttempt.ForReview(SelectedDeliveryQueue.Reason.ENTRY_UNVERIFIED); },
                false, ignored -> fail("不能补发附件")));
        assertFalse(guard.isTripped());
        assertNull(pool.pendingDelivery());
        verify(pool, never()).markCandidateAction(a);
        var first = pool.selectedBatch();
        assertEquals("DEFERRED", first.items().getFirst().state().name());
        assertNotNull(first.items().getFirst().attemptedAt());
        assertFalse(DeliveryAttempt.perform(pool, guard, "boss", List.of(b), () -> false, () -> true,
                () -> { pool.noteSelectedSignal(b, SelectedDeliveryQueue.Reason.TEXT); return true; },
                false, ignored -> { throw new DeliveryAttempt.ForReview(SelectedDeliveryQueue.Reason.IMAGE_UNVERIFIED); }));
        assertFalse(guard.isTripped());
        assertEquals(1, guard.remainingDeliverySlots());
        assertTrue(pool.selectionSettled(List.of(a, b)));
        assertFalse(pool.selectionSettled(rows));
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> pool.reserveDelivery("boss", List.of(a)));
        assertNull(pool.pendingDelivery());
        assertTrue(DeliveryAttempt.perform(pool, guard, "boss", List.of(c), () -> false, () -> true,
                () -> true, false, ignored -> {}));
        assertTrue(pool.selectionSettled(rows));
        assertEquals(2, pool.deferredCount(rows));
        assertEquals(3, risk.getHourlyDeliveredCount());
        assertEquals(3, pool.getTodayDeliveredCount());
        assertEquals(0, guard.remainingDeliverySlots());
        assertNotNull(pool.automaticStartBlock());
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> pool.reserveDelivery("boss", List.of(selectedBoss(999))));
        assertNull(pool.pendingDelivery());
        assertEquals(3, pool.getTodayDeliveredCount());
        var restarted = new ResumeMatchService(mock(JobMatchCandidateMapper.class), config,
                null, null, null, null, null, new ObjectMapper());
        var view = restarted.selectedBatch();
        assertTrue(restarted.protectedFromAutomaticDelivery(a.getId()));
        assertThrows(IllegalStateException.class, () -> restarted.clearCandidates("boss"));
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> restarted.beginSelection(List.of(a)));
        assertEquals(409, api.acknowledgeBatch(Map.of("batchId", first.id(), "version", first.version(),
                "reviewed", true)).getStatusCode().value());
        assertEquals(400, api.acknowledgeBatch(Map.of("batchId", view.id(), "version", view.version())).getStatusCode().value());
        var request = Map.<String, Object>of("batchId", view.id(), "version", view.version(), "reviewed", true);
        assertEquals(200, api.acknowledgeBatch(request).getStatusCode().value());
        assertEquals(409, api.acknowledgeBatch(request).getStatusCode().value());
        assertEquals(List.of("REVIEWED", "REVIEWED", "INITIATED"), restarted.selectedBatch().items().stream()
                .map(item -> item.state().name()).toList());
        assertEquals(3, pool.getTodayDeliveredCount());
        pool.beginSelection(List.of(row));
        assertTrue(restarted.protectedFromAutomaticDelivery(a.getId()));
        assertTrue(restarted.protectedFromAutomaticDelivery(b.getId()));
        assertTrue(tasks.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"transaction", "wrong-stage", "stop", "unselected", "wrong-platform"})
    void unsafeDeferralNeverReleasesTheSingleHold(String scenario) {
        var item = scenario.equals("wrong-platform") ? row : selectedBoss(55);
        doReturn(List.of(item)).when(pool).findCandidatesByIds(List.of(item.getId()), false);
        doReturn(true).when(pool).isRecordedSelectionCurrent(item);
        if (!scenario.equals("unselected")) pool.beginSelection(List.of(item));
        var guard = pool.createSafetyGuard(1);
        var stopped = new AtomicBoolean();
        assertFalse(DeliveryAttempt.perform(pool, guard, item.getPlatform(), List.of(item), stopped::get, () -> true, () -> {
            if (scenario.equals("transaction"))
                db.execute("CREATE TRIGGER reject_last BEFORE UPDATE ON config WHEN new.config_key = 'DELIVERY_PENDING_REVIEW' "
                        + "BEGIN SELECT RAISE(ABORT, 'synthetic checkpoint failure'); END");
            if (scenario.equals("stop")) stopped.set(true);
            throw new DeliveryAttempt.ForReview(scenario.equals("wrong-stage")
                    ? SelectedDeliveryQueue.Reason.TEXT_UNVERIFIED : SelectedDeliveryQueue.Reason.ENTRY_UNVERIFIED);
        }, false, ignored -> fail("不可发图")));
        assertTrue(guard.isTripped());
        assertEquals(List.of(item.getId()), pool.pendingDelivery().candidateIds());
        if (!scenario.equals("unselected")) assertEquals("UNCERTAIN", batch().at("/items/0/state").asText());
        assertEquals(1, pool.getTodayDeliveredCount());
        assertEquals(1, risk.getHourlyDeliveredCount());
        verify(pool, never()).markCandidateAction(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"entry", "text", "image", "platform-image"})
    void changesWhileWaitingForReceiptKeepTheHoldAndDoNotAdvance(String stage) {
        config.writeConfig(KEY_DAILY_LIMIT, "8");
        var item = selectedBoss(61);
        var other = selectedBoss(62);
        pool.beginSelection(List.of(item, other));
        var guard = pool.createSafetyGuard(3);
        var changed = selectedBoss(61);
        changed.setDeliveryReview(new JobMatchCandidateEntity.DeliveryReview(
                "b".repeat(64), "另一窗口改稿", null, null, 0, null, null));
        var reason = switch (stage) {
            case "entry" -> SelectedDeliveryQueue.Reason.ENTRY_UNVERIFIED;
            case "text" -> SelectedDeliveryQueue.Reason.TEXT_UNVERIFIED;
            case "image" -> SelectedDeliveryQueue.Reason.IMAGE_UNVERIFIED;
            default -> SelectedDeliveryQueue.Reason.PLATFORM_IMAGE_UNVERIFIED;
        };
        doReturn(List.of(item)).when(pool).findCandidatesByIds(List.of(item.getId()), false);
        assertFalse(DeliveryAttempt.perform(pool, guard, "boss", List.of(item), () -> false,
                () -> pool.isSelectionCurrent(item), () -> {
                    doReturn(List.of(changed)).when(pool).findCandidatesByIds(List.of(item.getId()), false);
                    if (stage.equals("entry")) throw new DeliveryAttempt.ForReview(reason);
                    pool.noteSelectedSignal(item, stage.equals("platform-image")
                            ? SelectedDeliveryQueue.Reason.PLATFORM_TEXT : SelectedDeliveryQueue.Reason.TEXT);
                    return true;
                }, false, ignored -> { throw new DeliveryAttempt.ForReview(reason); }));
        assertTrue(guard.isTripped());
        assertEquals(List.of(item.getId()), pool.pendingDelivery().candidateIds());
        assertEquals(stage.equals("entry") ? "UNCERTAIN" : "TEXT_UNCERTAIN", batch().at("/items/0/state").asText());
        if (!stage.equals("entry")) verify(pool).isRecordedSelectionCurrent(item);
        assertEquals("WAITING", batch().at("/items/1/state").asText());
        assertEquals(1, pool.getTodayDeliveredCount());
        assertEquals(0, pool.deferredCount(List.of(item)));
    }

    @Test void legacyBatchStillRequiresItsSingleReviewAndOnlyResumesTheFifteenUntouchedJobs() {
        config.writeConfig(KEY_DAILY_LIMIT, "50");
        var rows = java.util.stream.LongStream.rangeClosed(1, 19).mapToObj(this::selectedBoss).toList();
        pool.beginSelection(rows);
        for (int i = 0; i < 4; i++) {
            var hold = pool.reserveDelivery("boss", List.of(rows.get(i)));
            if (i < 3) pool.acknowledgeDelivery(hold.id());
        }
        String legacy = config.getConfigValue(SelectedDeliveryQueue.KEY).replace(",\"attemptedAt\":null", "");
        config.writeConfig(SelectedDeliveryQueue.KEY, legacy);
        var view = pool.selectedBatch();
        assertEquals(400, api.acknowledgeBatch(Map.of("batchId", view.id(), "version", view.version(),
                "reviewed", true)).getStatusCode().value());
        assertNotNull(pool.pendingDelivery());
        pool.acknowledgeDelivery(pool.pendingDelivery().id());
        var ready = pool.selectedBatch();
        var remaining = rows.subList(4, 19);
        var ref = new SelectedDeliveryQueue.Reference(ready.id(), ready.version());
        doReturn(remaining).when(pool).findCandidatesByIds(remaining.stream().map(JobMatchCandidateEntity::getId).toList(), false);
        assertEquals(remaining, pool.reviewSelection(ref).items());
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class, () -> pool.resumeSelection(ref, rows));
        pool.resumeSelection(ref, remaining);
        assertEquals(4, pool.getTodayDeliveredCount());
        assertTrue(pool.protectedFromAutomaticDelivery(rows.get(3).getId()));
    }

    @Test void missingLegacyBeforeAttemptIdsRemainProtectedUntilSingleReview() throws Exception {
        config.writeConfig(KEY_DAILY_LIMIT, "5");
        var row = selectedBoss(90);
        pool.beginSelection(List.of(row));
        pool.checkSelectedItem(row);
        assertTrue(pool.deferBeforeAttempt(row));
        var batch = pool.selectedBatch();
        pool.acknowledgeDeferred(new SelectedDeliveryQueue.Reference(batch.id(), batch.version()));
        var json = new ObjectMapper();
        var legacy = (com.fasterxml.jackson.databind.node.ObjectNode)
                json.readTree(config.getConfigValue(SelectedDeliveryQueue.KEY));
        assertEquals(90L, legacy.at("/beforeAttemptIds/0").asLong());
        legacy.remove("beforeAttemptIds");
        config.writeConfig(SelectedDeliveryQueue.KEY, legacy.toString());

        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> pool.checkRetryConfirmation(List.of(row), null),
                "旧记录缺少 beforeAttemptIds 时不得推断为从未点击");
        assertEquals("REVIEWED", pool.selectedBatch().items().getFirst().state().name());
        assertFalse(pool.selectedBatch().items().getFirst().beforeAttempt(), "旧记录不得向页面宣称未发送");
        assertTrue(pool.protectedFromAutomaticDelivery(row.getId()));
    }

    @Test void preAttemptBossFailureIsIsolatedWithoutCreatingAChargedDeliveryAttempt() {
        config.writeConfig(KEY_DAILY_LIMIT, "5");
        var first = selectedBoss(91);
        var second = selectedBoss(92);
        pool.beginSelection(List.of(first, second));
        pool.checkSelectedItem(first);
        int slotsBefore = pool.deliverySlots();

        assertTrue(pool.deferBeforeAttempt(first));
        var deferred = pool.selectedBatch();
        assertEquals("DEFERRED", deferred.items().getFirst().state().name());
        assertEquals("ENTRY_UNVERIFIED", deferred.items().getFirst().reason().name());
        assertNull(deferred.items().getFirst().attemptedAt());
        assertTrue(deferred.items().getFirst().beforeAttempt());
        assertEquals(1, pool.deferredBeforeAttemptCount(List.of(first, second)));
        assertTrue(pool.selectionSettled(List.of(first)));
        assertFalse(pool.selectionSettled(List.of(first, second)));
        assertEquals(0, pool.getTodayDeliveredCount());
        assertEquals(0, risk.getHourlyDeliveredCount());
        assertEquals(slotsBefore, pool.deliverySlots());
        assertNull(pool.pendingDelivery());

        assertEquals(1, pool.acknowledgeDeferred(new SelectedDeliveryQueue.Reference(deferred.id(), deferred.version())));
        var reviewed = pool.selectedBatch().items().getFirst();
        assertEquals("REVIEWED", reviewed.state().name());
        assertNull(reviewed.attemptedAt());
        assertTrue(reviewed.beforeAttempt());
        assertEquals(0, pool.deferredBeforeAttemptCount(List.of(first, second)));
        assertTrue(pool.protectedFromAutomaticDelivery(first.getId()));
        assertFalse(pool.deferBeforeAttempt(first));
        assertEquals(0, pool.getTodayDeliveredCount());
        assertEquals(slotsBefore, pool.deliverySlots());
        pool.skipSelected(second, SelectedDeliveryQueue.Reason.FILTERED);
        pool.beginSelection(List.of(row));
        pool.skipSelected(row, SelectedDeliveryQueue.Reason.FILTERED);
        var restarted = new ResumeMatchService(mock(JobMatchCandidateMapper.class), config, ai,
                null, null, null, null, new ObjectMapper());
        assertTrue(restarted.protectedFromAutomaticDelivery(first.getId()));
        assertDoesNotThrow(() -> restarted.beginSelection(List.of(first)), "发送前隔离即使换批也能本人正常选择");
        assertFalse(restarted.selectedBatch().items().getFirst().beforeAttempt(),
                "新批次 WAITING 不得继承上一批的发送前证据");
        restarted.checkSelectedItem(first);
        assertFalse(restarted.selectedBatch().items().getFirst().beforeAttempt(), "CHECKING 不是未发送证明");
        ReflectionTestUtils.setField(restarted, "accountRiskService", risk);
        var reservation = restarted.reserveDelivery("boss", List.of(first));
        assertFalse(restarted.selectedBatch().items().getFirst().beforeAttempt(), "在途操作不能沿用未发送证明");
        restarted.acknowledgeDelivery(reservation.id());
        assertFalse(restarted.selectedBatch().items().getFirst().beforeAttempt());
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> restarted.checkRetryConfirmation(List.of(first), null));
    }

    @Test void preAttemptDeferralCannotClearAnExistingDeliveryReservation() {
        var item = selectedBoss(93);
        pool.beginSelection(List.of(item));
        pool.checkSelectedItem(item);
        var hold = pool.reserveDelivery("boss", List.of(item));

        assertFalse(pool.deferBeforeAttempt(item));
        assertEquals(hold.id(), pool.pendingDelivery().id());
        assertEquals("UNCERTAIN", pool.selectedBatch().items().getFirst().state().name());
        assertEquals(1, pool.getTodayDeliveredCount());
    }

    @Test void preClickReadinessFailureRestoresQuotaAndSelectedQueue() {
        pool.beginSelection(List.of(row));
        pool.checkSelectedItem(row);
        var guard = pool.createSafetyGuard(1);
        assertFalse(DeliveryAttempt.perform(pool, guard, "liepin", List.of(row), () -> false,
                () -> false, () -> {
                    fail("点击前不应调用外部动作");
                    return true;
                }, false, ignored -> {}));
        assertNull(pool.pendingDelivery());
        assertEquals(1, pool.deliverySlots());
        assertEquals("WAITING", batch().at("/items/0/state").asText());
        assertEquals(0, risk.getHourlyDeliveredCount());
        assertEquals(0, pool.getTodayDeliveredCount());
        var view = pool.selectedBatch();
        assertEquals(List.of(row), pool.reviewSelection(new SelectedDeliveryQueue.Reference(view.id(), view.version())).items());
        verify(button, never()).click();
    }

    @Test void interruptedCheckMayBeClosedButCannotSlipIntoAResumeRequest() {
        var second = secondCandidate();
        pool.beginSelection(List.of(row, second));
        pool.checkSelectedItem(row);
        var view = pool.selectedBatch();
        var ref = new SelectedDeliveryQueue.Reference(view.id(), view.version());
        assertEquals(List.of(second), pool.reviewSelection(ref).items());
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> pool.resumeSelection(ref, List.of(row)));
        pool.skipSelected(second, SelectedDeliveryQueue.Reason.CLOSED);
        var interrupted = pool.selectedBatch();
        var last = new SelectedDeliveryQueue.Reference(interrupted.id(), interrupted.version());
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class, () -> pool.reviewSelection(last));
        assertThrows(IllegalStateException.class, () -> pool.clearCandidates("liepin"));
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class, () -> pool.beginSelection(List.of(row)));
        scheduler.endSelection(last);
        assertEquals("ENDED", batch().at("/items/0/state").asText());
        assertEquals("SKIPPED", batch().at("/items/1/state").asText());
        assertEquals(0, pool.getTodayDeliveredCount());
        verify(button, never()).click();
    }

    @ParameterizedTest
    @ValueSource(strings = {"reserve", "cancel", "finish", "acknowledge"})
    void failedCheckpointAndUsageAlwaysRollBackTogether(String stage) {
        pool.beginSelection(List.of(row));
        pool.checkSelectedItem(row);
        boolean reserve = "reserve".equals(stage);
        var hold = reserve ? null : pool.reserveDelivery("liepin", List.of(row));
        var saved = config.getConfigValue(SelectedDeliveryQueue.KEY);
        // 队列列排在额度写入之后，结束/解锁时占位列排在队列之后；故意让最后一列失败。
        String lastKey = reserve || "cancel".equals(stage) ? SelectedDeliveryQueue.KEY : "DELIVERY_PENDING_REVIEW";
        db.execute("CREATE TRIGGER reject_last BEFORE UPDATE ON config WHEN new.config_key = '" + lastKey
                + "' BEGIN SELECT RAISE(ABORT, 'synthetic checkpoint failure'); END");
        assertThrows(org.springframework.dao.DataAccessException.class, () -> {
            switch (stage) {
                case "reserve" -> pool.reserveDelivery("liepin", List.of(row));
                case "cancel" -> pool.cancelBeforeClick(hold);
                case "finish" -> pool.finishDelivery(hold.id());
                case "acknowledge" -> pool.acknowledgeDelivery(hold.id());
                default -> fail("unexpected stage");
            }
        });
        assertEquals(saved, config.getConfigValue(SelectedDeliveryQueue.KEY));
        assertEquals(reserve ? 0 : 1, pool.getTodayDeliveredCount());
        assertEquals(reserve ? 0 : 1, risk.getHourlyDeliveredCount());
        assertEquals(reserve ? "CHECKING" : "UNCERTAIN", batch().at("/items/0/state").asText());
        if (reserve) assertNull(pool.pendingDelivery());
        else assertEquals(hold.id(), pool.pendingDelivery().id());
        verify(button, never()).click();
    }

    @ParameterizedTest
    @ValueSource(strings = {"daily", "hourly", "alert", "brokenCount", "brokenHour"})
    void rateLimitsAndTakeoverRejectTheSelectionBeforeDispatch(String reason) {
        switch (reason) {
            case "daily", "brokenCount" -> config.batchUpdateConfigs(Map.of(KEY_TODAY_DATE, LocalDate.now().toString(),
                    KEY_TODAY_COUNT, "daily".equals(reason) ? "1" : "bad"));
            case "hourly" -> config.writeConfig(AccountRiskService.KEY_HOURLY_TIMESTAMPS, String.join(",",
                    java.util.Collections.nCopies(20, Long.toString(System.currentTimeMillis()))));
            case "brokenHour" -> config.writeConfig(AccountRiskService.KEY_HOURLY_TIMESTAMPS, "bad");
            case "alert" -> risk.raiseHumanTakeoverAlert("合成平台", "需人工核实");
            default -> fail(reason);
        }
        withQueue(() -> {
            assertTrue(api.deliverSelectedAcrossPlatforms(selection).getStatusCode().is4xxClientError());
            assertTrue(single.deliverSelectedLiepin(selection).getStatusCode().is4xxClientError());
            assertTrue(tasks.isEmpty());
            assertFalse(scheduler.isQueueRunning());
            verify(browser, never()).ensureReady();
        });
    }

    @Test void requestedLimitCannotRaiseTheSavedDailyCap() {
        config.batchUpdateConfigs(Map.of(KEY_TODAY_DATE, LocalDate.now().toString(), KEY_TODAY_COUNT, "1"));
        withQueue(() -> {
            var response = api.runAllPlatforms(Map.of("mode", "deliver", "confirmed", true, "dailyLimit", 6, "platforms", List.of("51job")));
            assertTrue(response.getBody().get("message").toString().contains("额度"));
            tasks.forEach(Runnable::run);
            verify(jobs, never()).executeDeliveryWithOptions(anyBoolean(), any(), any(), any(), any());
        });
    }

    @Test void directStartLocksOtherEntriesAndHonorsStopBeforeDispatch() {
        withQueue(() -> {
            assertTrue(single.deliverSelectedLiepin(selection).getStatusCode().is2xxSuccessful());
            assertTrue(single.deliverSelectedLiepin(selection).getStatusCode().is4xxClientError());
            assertTrue(api.runAllPlatforms(Map.of("mode", "scan")).getStatusCode().is4xxClientError());
            assertTrue(single.stopLiepinJob().getStatusCode().is2xxSuccessful());
            assertEquals(1, tasks.size());
            tasks.remove().run();
            verify(browser, never()).ensureReady();
            assertFalse(scheduler.anyWorkerRunning());
        });
    }

    @Test void reducedCapacityAfterAcceptancePreventsClick() {
        withQueue(() -> {
            assertTrue(api.deliverSelectedAcrossPlatforms(selection).getStatusCode().is2xxSuccessful());
            config.batchUpdateConfigs(Map.of(KEY_TODAY_DATE, LocalDate.now().toString(), KEY_TODAY_COUNT, "1"));
            tasks.remove().run();
            verify(button, never()).click();
            assertEquals(1, pool.getTodayDeliveredCount());
        });
    }

    @Test void queueAndDirectSelectionBothRejectOversizedBatchesWithoutClicking() {
        var second = new JobMatchCandidateEntity();
        second.setId(2L);
        second.setJobUrl("https://www.liepin.com/job/101.shtml");
        second.setPlatform("liepin");
        second.setJobName("合成岗位2");
        second.setCompanyName("合成公司2");
        second.setDecision("MATCH");
        second.setDelivered(0);
        second.setScore(95);
        pool.attachDeliveryReviews(List.of(second), 70);
        doReturn(List.of(row, second)).when(pool).findCandidatesByIds(List.of(1L, 2L), false);
        Map<String, Object> batch = Map.of("sameAccount", true, "candidateIds", List.of(1L, 2L),
                "expectedGreetings", Map.of("1", "", "2", ""), "expectedReviews",
                Map.of("1", row.getDeliveryReview().revision(), "2", second.getDeliveryReview().revision()));
        withQueue(() -> {
            assertTrue(api.deliverSelectedAcrossPlatforms(batch).getBody().get("message").toString().contains("最多"));
            assertTrue(single.deliverSelectedLiepin(batch).getBody().get("message").toString().contains("最多"));
            assertTrue(tasks.isEmpty());
            assertFalse(gate.busy());
            verify(button, never()).click();
        });
    }

    @Test void actionBreakdownSharesTheCapAndRollsBackWithTheReservation() {
        config.batchUpdateConfigs(Map.of(KEY_DAILY_LIMIT, "7", KEY_TODAY_DATE, LocalDate.now().toString(), KEY_TODAY_COUNT, "2"));
        assertEquals(Map.of("bossFirst", 0, "bossRepeat", 0, "liepinChat", 0, "application", 0, "unclassified", 2),
                scheduler.getStatusMap().get("actionUsage"), "旧版占用不可猜测分类");
        var chat = pool.reserveDelivery("liepin", List.of(row));
        pool.finishDelivery(chat.id());
        row.setPlatform("boss");
        var first = pool.reserveDelivery("boss", List.of(row));
        pool.finishDelivery(first.id());
        var before = scheduler.getStatusMap().get("actionUsage");
        var repeat = pool.reserveRepeatChat(List.of(row));
        pool.cancelBeforeClick(repeat);
        assertEquals(before, scheduler.getStatusMap().get("actionUsage"));
        repeat = pool.reserveRepeatChat(List.of(row));
        pool.finishDelivery(repeat.id());
        row.setPlatform("51job");
        var second = new JobMatchCandidateEntity();
        second.setId(2L);
        second.setPlatform("51job");
        var batch = pool.reserveDelivery("51job", List.of(row, second));
        assertEquals(0, pool.deliverySlots(), "未确认占位也要计入共享限制");
        assertEquals(Map.of("bossFirst", 1, "bossRepeat", 1, "liepinChat", 1, "application", 2, "unclassified", 2),
                scheduler.getStatusMap().get("actionUsage"));
        pool.finishDelivery(batch.id());
        assertEquals(7, pool.getTodayDeliveredCount());
        assertEquals(5, risk.getHourlyDeliveredCount());
        assertEquals(0, pool.deliverySlots());
        assertThrows(IllegalStateException.class, () -> pool.reserveDelivery("51job", List.of(row)));
        config.writeConfig("DELIVERY_DAILY_ACTIONS", "invalid");
        assertEquals(7, ((Map<?, ?>) scheduler.getStatusMap().get("actionUsage")).get("unclassified"));
        assertEquals(0, pool.deliverySlots(), "损坏的分项不能增加总余量");
    }

    @Test void actionBreakdownWriteFailurePreventsChargeAndClick() {
        db.execute("""
                CREATE TRIGGER reject_action BEFORE INSERT ON config WHEN new.config_key = 'DELIVERY_DAILY_ACTIONS'
                BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END
                """);
        withQueue(() -> {
            assertTrue(api.deliverSelectedAcrossPlatforms(selection).getStatusCode().is2xxSuccessful());
            tasks.remove().run();
            verify(button, never()).click();
            assertNull(pool.pendingDelivery());
            assertEquals(0, pool.getTodayDeliveredCount());
            assertEquals(0, risk.getHourlyDeliveredCount());
            assertFalse(gate.busy());
        });
    }

    @Test void bossSelectionMustFitTheWholeDetailWindowAndMustNotConsumeItDuringPreflight() {
        int cap = pool.getPacePresetEnum().maxCardClicksPerHour;
        config.writeConfig(AccountRiskService.KEY_HOURLY_CARD_TIMESTAMPS,
                String.join(",", java.util.Collections.nCopies(cap - 1, String.valueOf(System.currentTimeMillis()))));
        assertNull(pool.bossSelectionBlock(1));
        assertTrue(pool.bossSelectionBlock(2).contains("详情"));
        assertEquals(cap - 1, risk.getHourlyCardClickCount());
        assertNull(pool.deliveryBlock(1), "BOSS 详情限制不影响其他平台");
    }

    @Test void reservationFailureRollsBackAllCountersAndDoesNotClick() {
        db.execute("""
                CREATE TRIGGER reject_pending BEFORE INSERT ON config WHEN new.config_key = 'DELIVERY_PENDING_REVIEW'
                BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END
                """);
        withQueue(() -> {
            assertTrue(api.deliverSelectedAcrossPlatforms(selection).getStatusCode().is2xxSuccessful());
            tasks.remove().run();
            verify(button, never()).click();
            assertNull(pool.pendingDelivery());
            assertEquals(0, pool.getTodayDeliveredCount());
            assertEquals(0, risk.getHourlyDeliveredCount());
            assertFalse(gate.busy());
            assertTrue(scheduler.getStatusMap().get("lastSummary").toString().contains("未点击"));
        });
    }

    /** 模拟真实点击后才出现的反馈，不把通用定位器 mock 的 count=1 当成平台回执。 */
    private AtomicBoolean contactReceipt(Page page) {
        var shown = new AtomicBoolean();
        var notice = mock(Locator.class);
        when(page.locator(contains("role=alert"))).thenReturn(notice);
        when(notice.allInnerTexts()).thenAnswer(call -> shown.get() ? List.of("已发起沟通") : List.of());
        return shown;
    }

    @Test void oneClickIsChargedOnlyOnceAndBeforeTheExternalAction() {
        var receipt = contactReceipt(browser.getLiepinPage().context().newPage());
        config.batchUpdateConfigs(Map.of(KEY_TODAY_DATE, LocalDate.now().minusDays(1).toString(), KEY_TODAY_COUNT, "25",
                AccountRiskService.KEY_HOURLY_TIMESTAMPS, Long.toString(System.currentTimeMillis() - 3_601_000)));
        doAnswer(call -> {
            assertEquals(1, pool.getTodayDeliveredCount());
            assertEquals(1, risk.getHourlyDeliveredCount());
            assertEquals(List.of(1L), pool.pendingDelivery().candidateIds());
            assertTrue(api.acknowledgeDelivery(Map.of("reviewed", true, "id", pool.pendingDelivery().id()))
                    .getStatusCode().is4xxClientError(), "运行中不能清除占位");
            receipt.set(true);
            return null;
        }).when(button).click();
        withQueue(() -> {
            assertTrue(single.deliverSelectedLiepin(selection).getStatusCode().is2xxSuccessful());
            tasks.remove().run();
            verify(button).click();
            verify(pool).markCandidateAction(row);
            assertNull(pool.pendingDelivery());
            assertEquals(1, pool.getTodayDeliveredCount());
            assertEquals(1, risk.getHourlyDeliveredCount());
            assertEquals(0, pool.deliverySlots());
            assertFalse(gate.busy());
            assertTrue(api.runAllPlatforms(Map.of("mode", "scan", "platforms", List.of("51job"))).getStatusCode().is2xxSuccessful());
            tasks.remove().run();
            verify(jobs).executeDeliveryWithOptions(eq(true), isNull(), anyInt(), any(), any());
            assertEquals(1, pool.getTodayDeliveredCount());
        });
    }

    @Test void failedTraceStopsSubsequentPlatformsEvenAfterLastClick() {
        var receipt = contactReceipt(browser.getLiepinPage().context().newPage());
        doAnswer(call -> { receipt.set(true); return null; }).when(button).click();
        config.writeConfig(KEY_DAILY_LIMIT, "5");
        var second = new JobMatchCandidateEntity();
        second.setId(2L);
        second.setPlatform("51job");
        second.setJobUrl("https://jobs.51job.com/shanghai/101.html");
        second.setCompanyName("另一家单位");
        second.setJobName("另一岗位");
        second.setScore(92);
        second.setDecision("MATCH");
        second.setDelivered(0);
        pool.attachDeliveryReviews(List.of(second), 70);
        doReturn(List.of(row, second)).when(pool).findCandidatesByIds(List.of(1L, 2L), false);
        doReturn(false).when(pool).markCandidateAction(row);
        Map<String, Object> batch = Map.of("sameAccount", true, "candidateIds", List.of(1L, 2L),
                "expectedGreetings", Map.of("1", "", "2", ""), "expectedReviews",
                Map.of("1", row.getDeliveryReview().revision(), "2", second.getDeliveryReview().revision()));
        withQueue(() -> {
            assertEquals(200, api.deliverSelectedAcrossPlatforms(batch).getStatusCode().value());
            tasks.remove().run();
            verify(button).click();
            verify(jobs, never()).executeSelectedDelivery(anyList(), any(), any());
            assertNotNull(pool.pendingDelivery());
            assertTrue(scheduler.getStatusMap().get("lastSummary").toString().contains("记录失败"));
            assertEquals(1, risk.getHourlyDeliveredCount());
        });
    }

    @Test void onlyTheReviewedScheduleCanDeliverAndQueuedEditsStopDispatch() {
        config.writeConfig(KEY_PLATFORMS, "51job");
        String revision = scheduler.loadConfig().revision();
        withQueue(() -> {
            assertEquals(400, api.deliverScheduleNow(Map.of("scheduleRevision", revision)).getStatusCode().value());
            assertEquals(409, api.deliverScheduleNow(Map.of("confirmed", true, "scheduleRevision", "old")).getStatusCode().value());
            assertTrue(tasks.isEmpty());
            var consent = Map.<String, Object>of("confirmed", true, "scheduleRevision", revision);
            assertEquals(200, api.deliverScheduleNow(consent).getStatusCode().value());
            assertEquals(200, api.updateSchedule(Map.of("timesText", "10:00", "scheduleRevision", revision)).getStatusCode().value());
            tasks.remove().run();
            assertTrue(scheduler.getStatusMap().get("lastSummary").toString().contains("规则已变化"));
            assertEquals(409, api.updateSchedule(Map.of("enabled", true, "scheduleRevision", revision)).getStatusCode().value());
            assertFalse(scheduler.loadConfig().enabled());
            assertEquals(409, api.deliverScheduleNow(consent).getStatusCode().value());
            verify(jobs, never()).executeDeliveryWithOptions(anyBoolean(), any(), any(), any(), any());
            assertEquals(200, api.deliverScheduleNow(Map.of("confirmed", true,
                    "scheduleRevision", scheduler.loadConfig().revision())).getStatusCode().value());
            tasks.remove().run();
            verify(jobs).executeDeliveryWithOptions(eq(false), eq(1), isNull(), any(), any());
        });
    }

    @Test void malformedScheduleFieldsCannotSilentlyArmAnotherRule() {
        var before = scheduler.loadConfig();
        for (var field : List.of(Map.of("dailyLimit", 1.9), Map.of("dailyLimit", 0), Map.of("dailyLimit", 81),
                Map.of("timesText", "09:30,27:00"), Map.of("timesText", "09:30,"),
                Map.of("platforms", List.of("boss", "unknown")), Map.of("platforms", List.of("boss,51job")),
                Map.of("mode", "typo"), Map.of("weekdaysOnly", "true"), Map.of("unknown", true))) {
            Map<String, Object> fields = new java.util.HashMap<>(field);
            fields.put("enabled", true);
            assertEquals(400, api.updateSchedule(fields).getStatusCode().value(), field.toString());
            assertEquals(before, scheduler.loadConfig());
        }
        config.writeConfig(KEY_PLATFORMS, "unknown");
        assertNotNull(scheduler.getStatusMap().get("scheduleError"));
        withQueue(() -> {
            assertTrue(api.triggerScheduleNow(null).getStatusCode().is4xxClientError());
            assertTrue(tasks.isEmpty());
        });
    }

    @Test void enablingOrChangingRealScheduledDeliveryNeedsExplicitCurrentConsent() {
        String revision = scheduler.loadConfig().revision();
        assertEquals(400, api.updateSchedule(Map.of("enabled", true)).getStatusCode().value());
        assertEquals(400, api.updateSchedule(Map.of("enabled", true, "scheduleRevision", revision)).getStatusCode().value());
        assertFalse(scheduler.loadConfig().enabled());
        assertEquals(200, api.updateSchedule(Map.of("enabled", true, "confirmed", true,
                "scheduleRevision", revision)).getStatusCode().value());
        assertTrue(scheduler.loadConfig().enabled());
        var running = scheduler.loadConfig().revision();
        assertEquals(400, api.updateSchedule(Map.of("dailyLimit", 60, "scheduleRevision", running)).getStatusCode().value());
        assertEquals(1, scheduler.loadConfig().dailyLimit());
        assertEquals(200, api.updateSchedule(Map.of("enabled", false, "scheduleRevision", running)).getStatusCode().value());
        assertFalse(scheduler.loadConfig().enabled());
    }

    @Test void unknownStorageErrorsCannotBeMistakenForRejectionOrExposeDetails() {
        var broken = mock(ScheduledDeliveryService.class);
        when(broken.triggerNow(null)).thenThrow(new IllegalStateException("synthetic private database path"));
        var result = new ResumeMatchController(pool, broken).triggerScheduleNow(null);
        assertEquals(500, result.getStatusCode().value());
        assertFalse(result.getBody().toString().contains("synthetic"));
    }

    @Test void busyTaskAndPendingReviewProtectTheOriginalCandidates() {
        withQueue(() -> {
            assertTrue(single.deliverSelectedLiepin(selection).getStatusCode().is2xxSuccessful());
            assertEquals(409, api.clearCandidates("liepin").getStatusCode().value());
            api.stopAllPlatforms();
            tasks.remove().run();
            assertFalse(gate.busy());
        });
        var pending = pool.reserveDelivery("liepin", List.of(row));
        assertEquals(409, api.clearCandidates("all").getStatusCode().value());
        assertEquals(409, api.clearCandidates("liepin").getStatusCode().value());
        assertEquals(409, api.clearCandidates("51job").getStatusCode().value());
        var state = scheduler.getStatusMap();
        assertEquals(pool.pendingDelivery(), state.get("pendingDelivery"));
        assertEquals(0, state.get("deliverySlots"));
        assertEquals("操作待核实", risk.buildStatusSnapshot(state, 0, "conservative").get("healthLabel"));
        pool.finishDelivery(pending.id());
        assertEquals(1, pool.getTodayDeliveredCount());
        assertEquals(0, scheduler.getStatusMap().get("deliverySlots"));
    }

    @Test void corruptPendingRecordsCannotBeClearedOrTurnedIntoAvailableSlots() throws Exception {
        String key = "DELIVERY_PENDING_REVIEW";
        var json = new ObjectMapper();
        var reservation = pool.reserveDelivery("liepin", List.of(row));
        config.writeConfig(KEY_DAILY_LIMIT, "5");
        var valid = json.readTree(config.getConfigValue(key));
        for (var changes : List.of(Map.of("candidateIds", List.of(1, 2)),
                Map.of("platform", "51job", "candidateIds", List.of(1, 1)),
                Map.of("candidateIds", List.of(1.5)), Map.of("candidateIds", List.of("1")),
                Map.of("candidateIds", List.of(9_007_199_254_740_992L)),
                Map.of("startedAt", "2026-02-30T14:22"), Map.of("startedAt", "1111111111111111"),
                Map.of("id", "-".repeat(36)))) {
            var raw = ((com.fasterxml.jackson.databind.node.ObjectNode) valid.deepCopy())
                    .setAll((com.fasterxml.jackson.databind.node.ObjectNode) json.valueToTree(changes)).toString();
            config.writeConfig(key, raw);
            assertThrows(IllegalStateException.class, pool::pendingDelivery, changes.toString());
            assertEquals(0, scheduler.getStatusMap().get("deliverySlots"));
            assertEquals(409, api.clearCandidates("all").getStatusCode().value());
            var ack = Map.<String, Object>of("reviewed", true, "id", json.readTree(raw).get("id").asText());
            assertFalse(api.acknowledgeDelivery(ack).getStatusCode().is2xxSuccessful());
            assertEquals(raw, config.getConfigValue(key));
        }
        config.writeConfig(key, valid.toString());
        pool.finishDelivery(reservation.id());
        assertEquals(4, pool.deliverySlots());
    }

    @ParameterizedTest
    @ValueSource(strings = {"liepin", "liepin-db", "boss", "51job", "zhilian"})
    void failedPlatformHistoryKeepsTheChargeAndBlocksTheNextClick(String failure) {
        String platform = failure.startsWith("liepin") ? "liepin" : failure;
        row.setPlatform(platform);
        config.writeConfig(KEY_DAILY_LIMIT, "5");
        var liepin = mock(LiepinMapper.class);
        if ("liepin-db".equals(failure)) when(liepin.selectById(1L)).thenThrow(new IllegalStateException("db"));
        else when(liepin.selectById(1L)).thenReturn(new LiepinEntity());
        var job51 = mock(Job51Mapper.class);
        when(job51.markDelivered(eq(1L), anyString())).thenReturn(1);
        Runnable write = switch (platform) {
            case "liepin" -> () -> new LiepinService(null, null, liepin).markDelivered(1L);
            case "51job" -> () -> new Job51Service(null, null, job51).markDeliveredBatch(List.of(1L, 2L));
            case "boss" -> () -> new BossService(null, null, null, null, mock(BossJobDataMapper.class), null)
                    .updateDeliveryStatus("fixture", "contact", "已投递");
            case "zhilian" -> () -> new ZhilianService(null, null, mock(ZhilianJobDataMapper.class)).markDeliveredByJobId("1");
            default -> throw new AssertionError(platform);
        };
        var guard = new DeliverySafetyGuard();
        assertTrue(DeliveryAttempt.click(pool, guard, platform, List.of(row), () -> false, () -> true, button::click, write));
        verify(pool).markCandidateAction(row);
        assertTrue(guard.isTripped());
        assertNotNull(pool.pendingDelivery());
        assertEquals(0, pool.deliverySlots());
        assertEquals(1, pool.getTodayDeliveredCount());
        assertEquals(1, risk.getHourlyDeliveredCount());
        assertFalse(DeliveryAttempt.click(pool, new DeliverySafetyGuard(), platform, List.of(row),
                () -> false, () -> true, button::click));
        verify(button).click();
    }

    @Test void damagedCountersDoNotMasqueradeAsAvailableQuota() {
        config.writeConfig(AccountRiskService.KEY_HOURLY_TIMESTAMPS, "invalid");
        var schedule = scheduler.getStatusMap();
        var snapshot = risk.buildStatusSnapshot(schedule, 0, "conservative");
        assertNull(snapshot.get("hourlyCount"));
        assertEquals(0, snapshot.get("remainingDeliveries"));
        assertEquals(0, schedule.get("deliverySlots"));
        assertNotNull(schedule.get("deliveryBlockedReason"));
        assertTrue(single.deliverSelectedLiepin(selection).getStatusCode().is4xxClientError());
        assertFalse(gate.busy());
        verify(button, never()).click();
    }

    @Test void damagedDetailQuotaPausesOnlyBossAndIsNeverOverwrittenByAnotherClick() {
        String key = AccountRiskService.KEY_HOURLY_CARD_TIMESTAMPS;
        String damaged = System.currentTimeMillis() + ",invalid";
        config.writeConfig(key, damaged);
        var snapshot = risk.buildStatusSnapshot(scheduler.getStatusMap(), 0, "balanced");
        assertNull(snapshot.get("hourlyCardClicks"));
        assertEquals(0, snapshot.get("remainingCardClicks"));
        assertEquals(0L, snapshot.get("cardRetryAt"));
        assertEquals(1, snapshot.get("remainingDeliveries"));
        assertNull(pool.deliveryBlock(1));
        for (boolean scan : new boolean[]{true, false}) {
            assertEquals("BOSS 详情额度记录异常，请先核实本机记录", pool.bossStartBlock(scan));
            assertEquals(pool.bossStartBlock(scan), snapshot.get("cardQuotaError"));
        }
        assertThrows(IllegalStateException.class, risk::recordHourlyCardClick);
        assertTrue(pool.createSafetyGuard(null).checkBeforeCardClick().shouldStopRun());
        assertEquals(damaged, config.getConfigValue(key));
    }

    @Test void simultaneousStartRequestsHaveExactlyOneOwner() throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var accepted = new java.util.concurrent.atomic.AtomicInteger();
        var acquired = new java.util.concurrent.ConcurrentLinkedQueue<JobStartGate.Run>();
        Callable<Void> request = () -> {
            ready.countDown();
            assertTrue(start.await(5, TimeUnit.SECONDS));
            var permit = gate.reserveQueue();
            if (permit != null) {
                accepted.incrementAndGet();
                acquired.add(permit);
            }
            return null;
        };
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = executor.submit(request);
            var second = executor.submit(request);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
            assertEquals(1, accepted.get());
            assertTrue(gate.busy());
            var old = acquired.remove();
            gate.release(old);
            var current = gate.reserveQueue();
            gate.release(old);
            assertTrue(gate.busy());
            gate.release(current);
        }
    }

    @Test void interruptedWaiterMustNotReleaseAStillRunningBrowserAction() throws Exception {
        var manager = new PlaywrightManager();
        var entered = new CountDownLatch(1);
        var stop = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var interrupted = new AtomicBoolean();
        var permit = gate.reserveQueue();
        Thread waiter = Thread.ofPlatform().unstarted(() -> {
            try {
                manager.callOnPlaywright(new PlaywrightManager.JobTask<>(() -> {
                    entered.countDown();
                    return finish.await(10, TimeUnit.SECONDS);
                }, () -> { permit.stop(); stop.countDown(); }));
                interrupted.set(Thread.currentThread().isInterrupted());
            } finally {
                gate.release(permit);
            }
        });
        try {
            waiter.start();
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            waiter.interrupt();
            assertTrue(stop.await(5, TimeUnit.SECONDS));
            assertTrue(permit.stopped());
            assertTrue(gate.busy());
            assertNull(gate.reserveQueue());
        } finally {
            finish.countDown();
            waiter.join(5_000);
            manager.destroy();
        }
        assertFalse(waiter.isAlive());
        assertTrue(interrupted.get());
        assertFalse(gate.busy());
    }

    private JobMatchCandidateEntity secondCandidate() {
        var second = new JobMatchCandidateEntity();
        second.setId(2L);
        second.setPlatform("liepin");
        second.setJobUrl("https://www.liepin.com/job/200.shtml");
        second.setCompanyName("另一家合成公司");
        second.setJobName("另一份合成岗位");
        second.setScore(94);
        second.setDecision("MATCH");
        second.setDelivered(0);
        pool.attachDeliveryReviews(List.of(second), 70);
        doReturn(List.of(row, second)).when(pool).findCandidatesByIds(List.of(1L, 2L), false);
        doReturn(List.of(second)).when(pool).findCandidatesByIds(List.of(2L), false);
        config.writeConfig(KEY_DAILY_LIMIT, "5");
        return second;
    }

    private Map<String, Object> twoJobs(JobMatchCandidateEntity second) {
        return Map.of("sameAccount", true, "manual", "NO_AI".equals(row.getDecision()),
                "candidateIds", List.of(1L, 2L), "expectedGreetings", Map.of("1", "", "2", ""),
                "expectedReviews", Map.of("1", row.getDeliveryReview().revision(), "2", second.getDeliveryReview().revision()));
    }

    private com.fasterxml.jackson.databind.JsonNode batch() {
        return new ObjectMapper().valueToTree(scheduler.getStatusMap().get("selectedBatch"));
    }

    @Test void incompleteSelectionSurvivesAcknowledgementWithoutReplayingTheAttempt() {
        var second = secondCandidate();
        doThrow(new IllegalStateException("synthetic lost receipt")).when(button).click();
        withQueue(() -> {
            assertEquals(200, api.deliverSelectedAcrossPlatforms(twoJobs(second)).getStatusCode().value());
            assertEquals(2, batch().path("items").size(), "accepted selection must be durable before dispatch");
            tasks.remove().run();
            verify(button).click();
            var state = batch();
            assertEquals("UNCERTAIN", state.path("items").get(0).path("state").asText());
            assertEquals("WAITING", state.path("items").get(1).path("state").asText());
            assertEquals(2L, state.path("items").get(1).path("candidateId").asLong());
            assertEquals(200, api.acknowledgeDelivery(Map.of("id", pool.pendingDelivery().id(),
                    "reviewed", true)).getStatusCode().value());
            assertTrue(tasks.isEmpty());
            assertEquals(1, pool.getTodayDeliveredCount());
            assertEquals("REVIEWED", batch().path("items").get(0).path("state").asText());
            assertEquals("WAITING", batch().path("items").get(1).path("state").asText());
            verify(button, times(1)).click();
            var restarted = new ResumeMatchService(mock(JobMatchCandidateMapper.class), config, null,
                    null, null, null, null, new ObjectMapper());
            assertEquals(2, new ObjectMapper().valueToTree(restarted.selectedBatch()).path("items").size());
            assertFalse(config.getConfigValue("SELECTED_DELIVERY_BATCH").contains("合成公司"));
            assertFalse(config.getConfigValue("SELECTED_DELIVERY_BATCH").contains("https://"));
            assertEquals(409, api.deliverSelectedAcrossPlatforms(selection).getStatusCode().value());
            assertTrue(tasks.isEmpty());
        });
    }

    private Map<String, Object> continuation(JobMatchCandidateEntity job) {
        var current = batch();
        return Map.of("batchId", current.path("id").asText(), "version", current.path("version").asLong(),
                "confirmed", true, "sameAccount", true, "manual", "NO_AI".equals(job.getDecision()), "candidateIds", List.of(job.getId()),
                "expectedGreetings", Map.of(job.getId().toString(), ""),
                "expectedReviews", Map.of(job.getId().toString(), job.getDeliveryReview().revision()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void resumingRequiresOriginalAccountConfirmationAndOnlyAcceptsUntouchedRowsOnce(boolean manual) {
        var second = secondCandidate();
        if (manual) {
            when(ai.scoringKey()).thenReturn(AiService.ScoringKey.MISSING);
            for (var candidate : List.of(row, second)) {
                candidate.setDecision("NO_AI");
                candidate.setScore(0);
                doReturn(List.of()).when(pool).findCandidatesByIds(List.of(candidate.getId()), false);
                doReturn(List.of(candidate)).when(pool).findCandidatesByIds(List.of(candidate.getId()), true);
            }
            pool.attachDeliveryReviews(List.of(row, second), 70, true);
            doReturn(List.of()).when(pool).findCandidatesByIds(List.of(1L, 2L), false);
            doReturn(List.of(row, second)).when(pool).findCandidatesByIds(List.of(1L, 2L), true);
        }
        var detail = browser.getLiepinPage().context().newPage();
        var receipt = contactReceipt(detail);
        doThrow(new IllegalStateException("lost")).doAnswer(call -> { receipt.set(true); return null; }).when(button).click();
        withQueue(() -> {
            assertTrue(single.deliverSelectedLiepin(twoJobs(second)).getStatusCode().is2xxSuccessful());
            tasks.remove().run();
            var saved = continuation(second);
            assertTrue(api.resumeBatch(saved).getStatusCode().is4xxClientError());
            assertEquals(200, api.acknowledgeDelivery(Map.of("id", pool.pendingDelivery().id(), "reviewed", true))
                    .getStatusCode().value());
            assertEquals(409, api.resumeBatch(saved).getStatusCode().value());
            assertEquals(409, api.resumeBatch(continuation(row)).getStatusCode().value());
            var proceed = continuation(second);
            var ready = (SelectedDeliveryQueue.Review) api.reviewBatch(proceed).getBody().get("data");
            assertEquals(List.of(second), ready.items());
            assertTrue(ready.blockedIds().isEmpty());
            if (manual) {
                var wrongMode = new java.util.HashMap<>(proceed);
                wrongMode.remove("manual");
                assertEquals(409, api.resumeBatch(wrongMode).getStatusCode().value());
            }
            var noAccount = new java.util.HashMap<>(proceed);
            noAccount.remove("sameAccount");
            assertEquals(400, api.resumeBatch(noAccount).getStatusCode().value());
            when(browser.isLoggedIn("liepin")).thenReturn(false);
            assertEquals(400, api.resumeBatch(proceed).getStatusCode().value());
            when(browser.isLoggedIn("liepin")).thenReturn(true);
            assertTrue(tasks.isEmpty());
            var original = second.getDeliveryReview();
            second.setSalary("材料变化");
            pool.attachDeliveryReviews(List.of(second), 70, manual);
            assertEquals(409, api.resumeBatch(proceed).getStatusCode().value());
            assertEquals(409, api.resumeBatch(continuation(second)).getStatusCode().value());
            var preview = (SelectedDeliveryQueue.Review) api.reviewBatch(proceed).getBody().get("data");
            assertTrue(preview.items().isEmpty());
            assertEquals(List.of(2L), preview.blockedIds());
            second.setSalary(null);
            second.setDeliveryReview(original);
            when(detail.url()).thenReturn(second.getJobUrl());
            assertEquals(200, api.resumeBatch(proceed).getStatusCode().value());
            assertTrue(api.resumeBatch(proceed).getStatusCode().is4xxClientError());
            assertEquals(1, tasks.size());
            tasks.remove().run();
            verify(button, times(2)).click();
            verify(pool, never()).markCandidateAction(row);
            verify(pool).markCandidateAction(second);
            assertEquals(2, pool.getTodayDeliveredCount());
            assertEquals("INITIATED", batch().path("items").get(1).path("state").asText());
            assertEquals(409, api.resumeBatch(proceed).getStatusCode().value());
            assertTrue(tasks.isEmpty());
        });
    }

    @Test void clearSingleJobRefusalSkipsOnlyThatPostingAndContinuesOnTheSamePlatform() {
        var second = secondCandidate();
        var context = browser.getLiepinPage().context();
        var first = context.newPage();
        var next = mock(Page.class);
        when(context.newPage()).thenReturn(first, next);
        when(next.url()).thenReturn(second.getJobUrl());
        when(next.locator(anyString())).thenReturn(button);
        var warning = mock(Locator.class);
        when(first.locator(contains("role=alert"))).thenReturn(warning);
        when(warning.allInnerTexts()).thenReturn(List.of("工作经历与岗位不符，无法发起沟通"));
        var receipt = contactReceipt(next);
        doAnswer(call -> { receipt.set(true); return null; }).when(button).click();
        withQueue(() -> {
            assertEquals(200, api.deliverSelectedAcrossPlatforms(twoJobs(second)).getStatusCode().value());
            tasks.remove().run();
            verify(pool, never()).markCandidateAction(row);
            verify(pool).markCandidateAction(second);
            verify(button, times(1)).click();
            assertEquals(1, pool.getTodayDeliveredCount());
            assertEquals("REJECTED", batch().path("items").get(0).path("state").asText());
            assertEquals("EXPERIENCE", batch().path("items").get(0).path("reason").asText());
            assertEquals("INITIATED", batch().path("items").get(1).path("state").asText());
            assertFalse(scheduler.getStatusMap().get("lastSummary").toString().contains("已暂停后续平台"));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"学历不符合该岗位要求，不能发起沟通", "学历不符合该岗位要求，不能投递简历", "未知提示",
            "今日沟通次数已达上限", "请先验证账号", "冲突", "已出现聊天", "已变继续沟通", "提示消失", "无反馈", "其他输入框"})
    void postClickOnlyAnUnambiguousRefusalCanAdvanceTheQueue(String feedback) {
        var second = secondCandidate();
        var context = browser.getLiepinPage().context();
        var first = context.newPage();
        var next = mock(Page.class);
        when(context.newPage()).thenReturn(first, next);
        when(next.url()).thenReturn(second.getJobUrl());
        when(next.locator(anyString())).thenReturn(button);
        var alert = mock(Locator.class);
        when(first.locator(contains("role=alert"))).thenReturn(alert);
        var clicked = new java.util.concurrent.atomic.AtomicBoolean();
        var receipt = contactReceipt(next);
        doAnswer(call -> { if (clicked.getAndSet(true)) receipt.set(true); return null; }).when(button).click();
        String denied = "学历不符合该岗位要求，不能发起沟通";
        var samples = new java.util.concurrent.atomic.AtomicInteger();
        when(alert.allInnerTexts()).thenAnswer(call -> !clicked.get() ? List.of() : switch (feedback) {
            case "冲突" -> List.of(denied, "投递成功");
            case "无反馈", "其他输入框" -> List.of();
            case "已出现聊天", "已变继续沟通" -> List.of(denied);
            case "提示消失" -> samples.incrementAndGet() == 1 ? List.of(denied) : List.of();
            default -> List.of(feedback);
        });
        var chat = mock(Locator.class);
        when(first.locator(contains("textarea.input-area"))).thenReturn(chat);
        when(chat.count()).thenAnswer(call -> clicked.get() && "其他输入框".equals(feedback) ? 1 : 0);
        when(chat.all()).thenAnswer(call -> clicked.get() && "已出现聊天".equals(feedback) ? List.of(chat) : List.of());
        when(button.innerText()).thenAnswer(call -> clicked.get() && "已变继续沟通".equals(feedback) ? "继续沟通" : "聊一聊");
        withQueue(() -> {
            assertEquals(200, api.deliverSelectedAcrossPlatforms(twoJobs(second)).getStatusCode().value());
            tasks.remove().run();
            var items = batch().path("items");
            boolean refused = denied.equals(feedback);
            assertEquals(refused ? "REJECTED" : "UNCERTAIN", items.get(0).path("state").asText());
            assertEquals(refused ? "EDUCATION" : "NONE", items.get(0).path("reason").asText());
            assertEquals(refused ? "INITIATED" : "WAITING", items.get(1).path("state").asText());
            assertEquals(refused, pool.pendingDelivery() == null);
            assertEquals(refused ? 2 : 1, pool.getTodayDeliveredCount());
            verify(pool, never()).markCandidateAction(row);
            verify(pool, times(refused ? 1 : 0)).markCandidateAction(second);
            verify(button, times(refused ? 2 : 1)).click();
            assertFalse(config.getConfigValue("SELECTED_DELIVERY_BATCH").contains(feedback));
        });
    }

    @Test void multipleContactButtonsNeverFallBackToTheFirstPosting() {
        when(button.count()).thenReturn(2);
        withQueue(() -> {
            assertEquals(200, api.deliverSelectedAcrossPlatforms(selection).getStatusCode().value());
            tasks.remove().run();
            verify(button, never()).click();
            assertNull(pool.pendingDelivery());
            assertEquals(0, pool.getTodayDeliveredCount());
            assertEquals("CHECKING", batch().at("/items/0/state").asText());
            var ref = Map.<String, Object>of("batchId", row.getSelectedBatchId(), "version", pool.selectedBatch().version(), "confirmed", true);
            assertEquals(200, api.endBatch(ref).getStatusCode().value());
            assertEquals("ENDED", batch().at("/items/0/state").asText());
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"51job", "zhilian"})
    void aBoundApplicationReceiptIsDistinctFromAContactClick(String platform) {
        row.setPlatform(platform);
        row.setJobUrl(platform.equals("51job") ? "https://jobs.51job.com/shanghai/123.html"
                : "https://www.zhaopin.com/jobdetail/abc123.htm");
        pool.attachDeliveryReviews(List.of(row), 70);
        pool.beginSelection(List.of(row));
        pool.checkSelectedItem(row);
        var page = mock(Page.class);
        var alert = mock(Locator.class);
        when(page.locator(anyString())).thenReturn(button);
        when(button.innerText()).thenReturn("申请职位");
        when(page.locator(contains("role=alert"))).thenReturn(alert);
        when(page.url()).thenReturn(row.getJobUrl());
        var clicked = new java.util.concurrent.atomic.AtomicBoolean();
        doAnswer(call -> { clicked.set(true); return null; }).when(button).click();
        when(alert.allInnerTexts()).thenAnswer(call -> clicked.get() ? List.of("申请成功") : List.of());
        assertTrue(DeliveryAttempt.clickSelected(pool, pool.createSafetyGuard(1), row, () -> false,
                () -> true, page, button, () -> false));
        assertTrue(clicked.get());
        var current = batch().at("/items/0");
        assertEquals("CONFIRMED", current.path("state").asText());
        assertEquals("APPLICATION", current.path("reason").asText());
        assertNull(pool.pendingDelivery());
        assertEquals(1, pool.getTodayDeliveredCount());
    }

    @Test void corruptSelectionCannotReleaseTheHoldOrBeReportedAsAnEmptyQueue() {
        pool.beginSelection(List.of(row));
        var hold = pool.reserveDelivery("liepin", List.of(row));
        String saved = config.getConfigValue(SelectedDeliveryQueue.KEY);
        for (String invalid : List.of("{}", saved.replace("UNCERTAIN", "WAITING"),
                saved.replace(hold.id(), UUID.randomUUID().toString()), saved.replaceFirst("\\{", "{\"version\":1,"))) {
            config.writeConfig(SelectedDeliveryQueue.KEY, invalid);
            assertThrows(RuntimeException.class, () -> pool.acknowledgeDelivery(hold.id()));
            assertEquals(hold.id(), pool.pendingDelivery().id());
            var status = scheduler.getStatusMap();
            assertEquals(0, status.get("deliverySlots"));
            assertNull(status.get("todayDeliveredCount"));
            assertFalse(status.containsKey("actionUsage"));
        }
        config.writeConfig(SelectedDeliveryQueue.KEY, saved);
        pool.acknowledgeDelivery(hold.id());
        assertEquals(1, pool.getTodayDeliveredCount());
        assertNull(pool.pendingDelivery());
    }

    @Test void reviewedUnknownCannotBePickedUpByALaterAutomaticRunOrAnotherBatch() {
        var second = secondCandidate();
        pool.beginSelection(List.of(row));
        var hold = pool.reserveDelivery("liepin", List.of(row));
        pool.acknowledgeDelivery(hold.id());
        String reviewed = config.getConfigValue(SelectedDeliveryQueue.KEY);
        for (var impossible : List.of("IMAGE", "TEXT", "APPLICATION", "ATTACHMENT_DECLINED")) {
            config.writeConfig(SelectedDeliveryQueue.KEY, reviewed.replace("\"reason\":\"NONE\"", "\"reason\":\"" + impossible + "\""));
            assertThrows(IllegalStateException.class, pool::selectedBatch);
        }
        config.writeConfig(SelectedDeliveryQueue.KEY, reviewed);
        pool.beginSelection(List.of(second));
        var restarted = new ResumeMatchService(mock(JobMatchCandidateMapper.class), config, null,
                null, null, null, null, new ObjectMapper());
        ReflectionTestUtils.setField(restarted, "accountRiskService", new AccountRiskService(config, null));
        row.setSelectedBatchId(null);
        assertTrue(restarted.protectedFromAutomaticDelivery(row.getId()));
        assertTrue(restarted.protectedFromAutomaticDelivery(second.getId()));
        assertFalse(restarted.protectedFromAutomaticDelivery(33L));
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> restarted.reserveDelivery("liepin", List.of(row)));
        assertNull(restarted.pendingDelivery());
        assertEquals(1, restarted.getTodayDeliveredCount());
        restarted.skipSelected(second, SelectedDeliveryQueue.Reason.FILTERED);
        confirmSingleRetry(restarted);
        restarted.beginSelection(List.of(row));
        // 只有本人另开清单并完成本岗操作，才结束对原编号的自动防重。
        var explicit = restarted.reserveDelivery("liepin", List.of(row));
        restarted.finishDelivery(explicit.id());
        assertFalse(restarted.protectedFromAutomaticDelivery(row.getId()));
        assertEquals(2, restarted.getTodayDeliveredCount());
    }

    @Test void ambiguousClickIsChargedAndCannotBeRetriedAfterRestart() {
        doThrow(new IllegalStateException("synthetic loss of feedback")).when(button).click();
        config.writeConfig(KEY_DAILY_LIMIT, "5");
        withQueue(() -> {
            assertTrue(api.deliverSelectedAcrossPlatforms(selection).getStatusCode().is2xxSuccessful());
            tasks.remove().run();
            verify(button).click();
            verify(pool, never()).markCandidateAction(any());
            assertEquals(1, pool.getTodayDeliveredCount());
            assertEquals(1, new AccountRiskService(config, null).getHourlyDeliveredCount());
            assertTrue(scheduler.getStatusMap().get("lastSummary").toString().contains("核实"));
            assertTrue(api.deliverSelectedAcrossPlatforms(selection).getStatusCode().is4xxClientError());
            assertTrue(tasks.isEmpty());
            var restarted = new ResumeMatchService(mock(JobMatchCandidateMapper.class), config, null,
                    null, null, null, null, new ObjectMapper());
            ReflectionTestUtils.setField(restarted, "accountRiskService", new AccountRiskService(config, null));
            String id = restarted.pendingDelivery().id();
            assertTrue(restarted.deliveryBlock(1).contains("待核实"));
            assertEquals(400, api.acknowledgeDelivery(Map.of("id", id)).getStatusCode().value());
            assertEquals(409, api.acknowledgeDelivery(Map.of("id", "old", "reviewed", true)).getStatusCode().value());
            assertNotNull(restarted.pendingDelivery());
            assertEquals(200, api.acknowledgeDelivery(Map.of("id", id, "reviewed", true)).getStatusCode().value());
            assertNull(restarted.pendingDelivery());
            assertEquals(4, restarted.deliverySlots());
            assertEquals(1, risk.getHourlyDeliveredCount());
            assertTrue(tasks.isEmpty());
            verify(button, times(1)).click();
        });
    }

    @Test void acknowledgedGenericPendingProtectsTheSameCandidateFromAutomaticRetry() {
        var other = secondCandidate();
        var hold = pool.reserveDelivery("liepin", List.of(row));
        assertFalse(pool.protectedFromAutomaticDelivery(row.getId()));
        pool.acknowledgeDelivery(hold.id());
        assertNull(pool.pendingDelivery());
        assertTrue(pool.protectedFromAutomaticDelivery(row.getId()));
        assertFalse(pool.protectedFromAutomaticDelivery(33L));
        assertEquals("[1]", config.getConfigValue("DELIVERY_AUTOMATIC_REVIEWED"));
        var restarted = new ResumeMatchService(mock(JobMatchCandidateMapper.class), config, ai,
                null, null, null, null, new ObjectMapper());
        ReflectionTestUtils.setField(restarted, "accountRiskService", risk);
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> restarted.reserveDelivery("liepin", List.of(row)));
        assertFalse(DeliveryAttempt.click(restarted, restarted.createSafetyGuard(3), "liepin", List.of(row),
                () -> false, () -> true, button::click, null));
        verify(button, never()).click();
        assertNull(restarted.pendingDelivery());
        assertEquals(1, restarted.getTodayDeliveredCount());
        assertEquals(1, risk.getHourlyDeliveredCount());
        assertNull(restarted.automaticStartBlock());
        var next = restarted.reserveDelivery("liepin", List.of(other));
        restarted.finishDelivery(next.id());
        assertTrue(restarted.protectedFromAutomaticDelivery(row.getId()));
        confirmSingleRetry(restarted);
        restarted.beginSelection(List.of(row));
        var explicit = restarted.reserveDelivery("liepin", List.of(row));
        restarted.finishDelivery(explicit.id());
        assertFalse(restarted.protectedFromAutomaticDelivery(row.getId()));
        assertEquals(3, restarted.getTodayDeliveredCount());
    }

    private void confirmSingleRetry(ResumeMatchService service) {
        var rows = List.of(row);
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class, () -> service.beginSelection(rows));
        service.attachDeliveryReviews(rows, 70);
        assertNotNull(row.getRetryReview());
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class, () -> service.beginSelection(rows),
                "看到单岗入口不代表确认再次尝试");
        service.checkRetryConfirmation(rows, row.getRetryReview());
    }

    @Test void singleRetryCannotBeSmuggledReplayedOrReusedAcrossAQueueChange() throws Exception {
        var other = secondCandidate();
        var stale = DeliverySelection.parse(selection).resolve(pool, null);
        pool.beginSelection(List.of(row));
        pool.acknowledgeDelivery(pool.reserveDelivery("liepin", List.of(row)).id());
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class, () -> pool.beginSelection(stale));
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> DeliverySelection.parse(selection).resolve(pool, "liepin"));
        var request = new java.util.HashMap<>(selection);
        for (Object bad : List.of(true, 1, "", "true", "broken")) {
            request.put("confirmedRetry", bad);
            assertThrows(IllegalArgumentException.class, () -> DeliverySelection.parse(request));
        }
        pool.attachDeliveryReviews(List.of(row), 70);
        request.put("confirmedRetry", row.getRetryReview());
        var retry = DeliverySelection.parse(request);
        var resolved = retry.resolve(pool, null);
        var mixed = new java.util.HashMap<>(request);
        mixed.put("candidateIds", List.of(1L, 2L));
        mixed.put("expectedReviews", Map.of("1", row.getDeliveryReview().revision(), "2", other.getDeliveryReview().revision()));
        mixed.put("expectedGreetings", Map.of("1", "", "2", ""));
        assertThrows(IllegalArgumentException.class, () -> DeliverySelection.parse(mixed));
        mixed.remove("confirmedRetry");
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> DeliverySelection.parse(mixed).resolve(pool, null));
        assertEquals(1, pool.getTodayDeliveredCount());
        pool.beginSelection(resolved);
        var waiting = pool.selectedBatch();
        var ref = new SelectedDeliveryQueue.Reference(waiting.id(), waiting.version());
        var review = pool.reviewSelection(ref);
        var renewed = review.items().getFirst().getRetryReview();
        assertNotNull(renewed);
        assertNotEquals(request.get("confirmedRetry"), renewed);
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class, () -> pool.resumeSelection(ref, resolved));
        request.put("confirmedRetry", renewed);
        pool.resumeSelection(ref, DeliverySelection.parse(request).resolve(pool, "liepin"));
        pool.acknowledgeDelivery(pool.reserveDelivery("liepin", List.of(row)).id());
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class, () -> retry.resolve(pool, null),
                "另一次回执不明、材料未变也不能重放旧确认");
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> DeliverySelection.parse(request).resolve(pool, null));
        assertEquals(2, pool.getTodayDeliveredCount());
        assertTrue(pool.protectedFromAutomaticDelivery(1L));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void laterPreClickIsolationDoesNotEraseAnEarlierUncertainClick(boolean automatic) throws Exception {
        var item = selectedBoss(93);
        item.setDecision("MATCH");
        item.setScore(90);
        item.setGreetingDraft("本人核对");
        pool.attachDeliveryReviews(List.of(item), 70);
        if (!automatic) pool.beginSelection(List.of(item));
        pool.acknowledgeDelivery(pool.reserveDelivery("boss", List.of(item)).id());
        pool.attachDeliveryReviews(List.of(item), 70);
        pool.checkRetryConfirmation(List.of(item), item.getRetryReview());
        pool.beginSelection(List.of(item));
        pool.checkSelectedItem(item);
        assertTrue(pool.deferBeforeAttempt(item));
        var batch = pool.selectedBatch();
        assertTrue(batch.items().getFirst().beforeAttempt(), "本次确实没有点击");
        pool.acknowledgeDeferred(new SelectedDeliveryQueue.Reference(batch.id(), batch.version()));
        assertFalse(pool.selectedBatch().items().getFirst().beforeAttempt(), "核实后不能覆盖更早的未知回执");
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> pool.checkRetryConfirmation(List.of(item), null));
        assertEquals(1, pool.getTodayDeliveredCount());
        var json = new ObjectMapper();
        var damaged = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(config.getConfigValue(SelectedDeliveryQueue.KEY));
        assertTrue(damaged.path("beforeAttemptIds").isArray());
        assertTrue(damaged.path("beforeAttemptIds").isEmpty());
        damaged.remove("beforeAttemptIds");
        config.writeConfig(SelectedDeliveryQueue.KEY, damaged.toString());
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> pool.checkRetryConfirmation(List.of(item), null),
                "旧版只记得最近一次未点击，不能清除更早的回执不明保护");
        pool.attachDeliveryReviews(List.of(item), 70);
        assertNotNull(item.getRetryReview());
        assertDoesNotThrow(() -> pool.checkRetryConfirmation(List.of(item), item.getRetryReview()));
        damaged.putArray("beforeAttemptIds").add(999);
        config.writeConfig(SelectedDeliveryQueue.KEY, damaged.toString());
        assertThrows(IllegalStateException.class, () -> pool.beginSelection(List.of(item)));
    }

    @Test void genericReviewAndReleaseRollBackTogether() {
        var hold = pool.reserveDelivery("liepin", List.of(row));
        db.execute("""
                CREATE TRIGGER reject_release BEFORE UPDATE ON config WHEN new.config_key = 'DELIVERY_PENDING_REVIEW'
                BEGIN SELECT RAISE(ABORT, 'synthetic acknowledgement failure'); END
                """);
        assertThrows(org.springframework.dao.DataAccessException.class, () -> pool.acknowledgeDelivery(hold.id()));
        assertEquals(hold.id(), pool.pendingDelivery().id());
        assertNull(config.getConfigValue("DELIVERY_AUTOMATIC_REVIEWED"));
        assertEquals(1, pool.getTodayDeliveredCount());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{broken", "{}", "{\"items\":[{\"candidateId\":1}]}", "null", "[1,1]", "[1] []",
            "[\"1\"]", "[1.0]", "[null]", "[0]", "[-1]", "[9007199254740992]"})
    void malformedAutomaticReviewNeverAllowsAnAutomaticReservation(String malformed) {
        config.writeConfig("DELIVERY_AUTOMATIC_REVIEWED", malformed);
        assertThrows(IllegalStateException.class, () -> pool.protectedFromAutomaticDelivery(row.getId()));
        assertThrows(IllegalStateException.class, () -> pool.reserveDelivery("liepin", List.of(row)));
        assertNotNull(pool.automaticStartBlock());
        assertNull(pool.pendingDelivery());
        assertEquals(0, pool.getTodayDeliveredCount());
    }

    @Test void automaticReviewCapacityNeverEvictsTheOldestOrChargesAnUnprotectableBatch() {
        String ids = java.util.stream.IntStream.rangeClosed(1, 7_500).mapToObj(String::valueOf)
                .collect(java.util.stream.Collectors.joining(",", "[", "]"));
        config.writeConfig("DELIVERY_AUTOMATIC_REVIEWED", ids);
        row.setId(7_501L);
        assertTrue(pool.automaticStartBlock().contains("已满"));
        assertThrows(IllegalStateException.class, () -> pool.reserveDelivery("liepin", List.of(row)));
        assertTrue(pool.protectedFromAutomaticDelivery(1L));
        assertNull(pool.pendingDelivery());
        assertEquals(0, pool.getTodayDeliveredCount());
    }

    @Test void automaticWorkerRechecksForASelectionAfterAdmissionBeforeOpeningTheBrowser() {
        withQueue(() -> {
            assertEquals(200, single.startLiepinJob(Map.of("confirmed", true)).getStatusCode().value());
            assertTrue(gate.busy());
            pool.beginSelection(List.of(row));
            tasks.remove().run();
            verify(browser, never()).ensureReady();
            verify(browser, never()).callOnPlaywright(any());
            assertFalse(gate.busy());
            assertEquals(0, pool.getTodayDeliveredCount());
        });
    }

    @Test void unfinishedSelectionBlocksOtherAutomaticEntriesButNotPreviewOrResume() {
        var other = secondCandidate();
        config.writeConfig(KEY_PLATFORMS, "51job");
        pool.beginSelection(List.of(row));
        withQueue(() -> {
            assertThrows(Rejected.class, () -> scheduler.startQueueRun("deliver", null, null, null, "桌面", null));
            assertThrows(Rejected.class, () -> scheduler.deliverNow(scheduler.loadConfig().revision()));
            pool.checkSelectedItem(row);
            assertThrows(Rejected.class, () -> scheduler.startQueueRun("deliver", List.of("liepin"), null, null, null, null));
            assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                    () -> pool.reserveDelivery("liepin", List.of(other)));
            assertTrue(tasks.isEmpty());
            assertFalse(gate.busy());
            assertTrue(scheduler.triggerNow(null));
            tasks.remove().run();
            verify(jobs).executeDeliveryWithOptions(eq(true), isNull(), anyInt(), any(), any());
            verify(button, never()).click();
            assertEquals(0, pool.getTodayDeliveredCount());
            var hold = pool.reserveDelivery("liepin", List.of(row));
            assertThrows(Rejected.class, () -> scheduler.startQueueRun("deliver", null, null, null, null, null));
            pool.acknowledgeDelivery(hold.id());
            assertNull(pool.automaticStartBlock());
        });
    }
}
