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
        config.batchUpdateConfigs(Map.of(KEY_DAILY_LIMIT, "1", KEY_ENABLED, "false", KEY_MODE, "deliver",
                KEY_PLATFORMS, "liepin", KEY_TIMES, "09:30", ResumeMatchService.KEY_CROSS_PLATFORM_DEDUP, "false"));
        risk = new AccountRiskService(config, null);
        pool = spy(new ResumeMatchService(mock(JobMatchCandidateMapper.class), config, null,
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
        doReturn(List.of(row)).when(pool).findCandidatesByIds(List.of(1L));
        selection = Map.of("candidateIds", List.of(1L), "expectedGreetings", Map.of("1", ""),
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
            http.post("boss/start", confirmed, 401);
            http.post("local-access/session", json.writeValueAsString(Map.of("code", code)), 200);
            http.request("boss/start", "POST", confirmed, "https://outside.invalid", 403);
            for (String endpoint : List.of("boss/start", "boss/execute", "liepin/start", "51job/start", "zhilian/start")) {
                for (String body : List.of("", "{}", "{\"confirmed\":false}", "{\"confirmed\":\"true\"}")) {
                    assertTrue(http.post(endpoint, body, 400).contains("确认"));
                }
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
            var pending = pool.reserveDelivery("liepin", List.of(row));
            http.request("match/candidates", "DELETE", "", base, 409);
            http.post("match/ack-delivery", "{\"reviewed\":true,\"id\":\"old\"}", 409);
            http.post("match/ack-delivery", json.writeValueAsString(Map.of("id", pending.id())), 400);
            assertTrue(http.post("match/ack-delivery", json.writeValueAsString(Map.of(
                    "id", pending.id(), "reviewed", true)), 200).contains("未启动或重试"));
            assertNull(pool.pendingDelivery());
            assertEquals(1, pool.getTodayDeliveredCount());
            verify(browser, never()).ensureReady();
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
        doReturn(List.of(row, second)).when(pool).findCandidatesByIds(List.of(1L, 2L));
        Map<String, Object> batch = Map.of("candidateIds", List.of(1L, 2L),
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

    @Test void oneClickIsChargedOnlyOnceAndBeforeTheExternalAction() {
        config.batchUpdateConfigs(Map.of(KEY_TODAY_DATE, LocalDate.now().minusDays(1).toString(), KEY_TODAY_COUNT, "25",
                AccountRiskService.KEY_HOURLY_TIMESTAMPS, Long.toString(System.currentTimeMillis() - 3_601_000)));
        doAnswer(call -> {
            assertEquals(1, pool.getTodayDeliveredCount());
            assertEquals(1, risk.getHourlyDeliveredCount());
            assertEquals(List.of(1L), pool.pendingDelivery().candidateIds());
            assertTrue(api.acknowledgeDelivery(Map.of("reviewed", true, "id", pool.pendingDelivery().id()))
                    .getStatusCode().is4xxClientError(), "运行中不能清除占位");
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
        doReturn(List.of(row, second)).when(pool).findCandidatesByIds(List.of(1L, 2L));
        doReturn(false).when(pool).markCandidateAction(row);
        Map<String, Object> batch = Map.of("candidateIds", List.of(1L, 2L),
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
}
