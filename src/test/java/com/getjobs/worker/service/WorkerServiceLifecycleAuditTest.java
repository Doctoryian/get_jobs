package com.getjobs.worker.service;

import com.getjobs.application.controller.BossController;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.ConfigService;
import com.getjobs.application.service.NotificationService;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.worker.dto.JobProgressMessage;
import com.getjobs.worker.job51.Job51;
import com.getjobs.worker.job51.Job51Config;
import com.getjobs.worker.liepin.Liepin;
import com.getjobs.worker.liepin.LiepinConfig;
import com.getjobs.worker.manager.PlaywrightManager;
import com.getjobs.worker.zhilian.ZhiLian;
import com.getjobs.worker.zhilian.ZhilianConfig;
import com.microsoft.playwright.Page;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WorkerServiceLifecycleAuditTest {

    @Test void directBossStartReservesBeforeReplyAndStopCannotBeLostBeforeDispatch() {
        var browser = mock(PlaywrightManager.class);
        var pool = mock(ResumeMatchService.class);
        var notify = mock(NotificationService.class);
        var service = new BossJobService(browser, mock(ConfigService.class), notify, pool, null, new JobStartGate());
        var api = new BossController(service, browser, null, pool);
        when(browser.isLoggedIn("boss")).thenReturn(true);
        var job = new JobMatchCandidateEntity();
        job.setId(23L);
        job.setPlatform("boss");
        job.setDelivered(0);
        job.setGreetingDraft("已审核");
        job.setJobUrl("https://www.zhipin.com/job_detail/fixture-23.html");
        job.setDeliveryReview(new JobMatchCandidateEntity.DeliveryReview("a".repeat(64), "已审核", null, null, 0, null, null));
        when(pool.findCandidatesByIds(List.of(23L))).thenReturn(List.of(job));
        var pending = new ArrayList<Runnable>();
        try (var async = mockStatic(CompletableFuture.class)) {
            async.when(() -> CompletableFuture.runAsync(any(Runnable.class))).thenAnswer(invocation -> {
                pending.add(invocation.getArgument(0));
                return new CompletableFuture<Void>();
            });
            Map<String, Object> confirmed = Map.of("confirmed", true);
            assertTrue(api.startBoss(null).getStatusCode().is4xxClientError());
            assertFalse(service.isRunning());
            for (var action : List.of("auto", "scan", "selected")) {
                var response = switch (action) {
                    case "scan" -> api.scanBossCandidates(null);
                    case "selected" -> api.deliverSelectedBoss(Map.of("sameAccount", true, "candidateIds", List.of(23L),
                            "expectedGreetings", Map.of("23", "已审核"), "expectedReviews", Map.of("23", "a".repeat(64))));
                    default -> api.startBoss(confirmed);
                };
                assertTrue(response.getStatusCode().is2xxSuccessful());
                assertTrue(service.isRunning(), action);
                assertTrue(api.startBoss(confirmed).getStatusCode().is4xxClientError());
                assertTrue(api.stopBoss().getStatusCode().is2xxSuccessful());
                assertEquals(1, pending.size());
                pending.removeFirst().run();
                assertFalse(service.isRunning());
                assertEquals(0, service.lastRun().initiated());
                assertTrue(service.lastRun().stopReason().contains("停止"));
            }
            async.when(() -> CompletableFuture.runAsync(any(Runnable.class))).thenThrow(new RejectedExecutionException());
            assertTrue(api.startBoss(confirmed).getStatusCode().is5xxServerError());
            assertFalse(service.isRunning(), "派发失败也应释放占位");
        }
        verify(browser, never()).ensureReady();
        verifyNoInteractions(notify);
    }

    @Test void bossLimitIsReportedBeforeBrowserStartsAndNeverAsSuccess() {
        var browser = mock(PlaywrightManager.class);
        var pool = mock(ResumeMatchService.class);
        var notify = mock(NotificationService.class);
        var worker = new BossJobService(browser, mock(ConfigService.class), notify, pool, null, new JobStartGate());
        when(pool.bossStartBlock(anyBoolean())).thenReturn("最近一小时详情额度已用完");
        var events = new ArrayList<JobProgressMessage>();
        assertEquals(0, worker.executeDeliveryWithOptions(true, null, 20, events::add));
        assertEquals(0, worker.executeSelectedDelivery(List.of(new JobMatchCandidateEntity()), events::add));
        assertEquals(2, events.size());
        assertTrue(events.stream().allMatch(e -> "warning".equals(e.getType()) && e.getMessage().contains("详情额度")));
        assertFalse(worker.isRunning());
        verifyNoInteractions(browser, notify);
        var report = (com.getjobs.worker.boss.Boss.RunReport) worker.getStatus().get("lastRun");
        assertEquals("selected", report.mode());
        assertEquals(0, report.initiated());
        assertTrue(report.summary().contains("详情额度"));
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T instance) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(instance);
        return provider;
    }

    private static PlaywrightManager readyManager(String platform, Page page) {
        PlaywrightManager pm = mock(PlaywrightManager.class);
        when(pm.isLoggedIn(platform)).thenReturn(true);
        if ("liepin".equals(platform)) when(pm.getLiepinPage()).thenReturn(page);
        if ("51job".equals(platform)) when(pm.getJob51Page()).thenReturn(page);
        if ("zhilian".equals(platform)) when(pm.getZhilianPage()).thenReturn(page);
        when(pm.callOnPlaywright(any())).thenAnswer(inv -> {
            Callable<?> c = inv.getArgument(0);
            return c.call();
        });
        return pm;
    }

    @Test
    void platformStatusDistinguishesAcceptedStopFromExitAndTheNextRun() {
        var browser = mock(PlaywrightManager.class);
        var gate = new JobStartGate();
        var pending = new ArrayList<Runnable>();
        try (var async = mockStatic(CompletableFuture.class)) {
            async.when(() -> CompletableFuture.runAsync(any(Runnable.class))).thenAnswer(call -> {
                pending.add(call.getArgument(0));
                return new CompletableFuture<Void>();
            });
            for (var worker : platforms(browser, mock(ConfigService.class), mock(ResumeMatchService.class),
                    mock(NotificationService.class), gate)) {
                for (int run = 0; run < 2; run++) {
                    assertTrue(worker.startAsync(true, 1, null, message -> assertEquals("warning", message.getType())));
                    assertEquals(false, worker.getStatus().get("isStopping"));
                    worker.stopDelivery();
                    var stopping = worker.getStatus();
                    assertEquals(true, stopping.get("isRunning"));
                    assertEquals(true, stopping.get("isStopping"));
                    pending.removeFirst().run();
                    var exited = worker.getStatus();
                    assertEquals(false, exited.get("isRunning"));
                    assertEquals(false, exited.get("isStopping"));
                }
            }
        }
        verify(browser, never()).ensureReady();
    }

    private List<JobPlatformService> platforms(PlaywrightManager browser, ConfigService cfg, ResumeMatchService pool,
                                               NotificationService notify, JobStartGate gate) {
        return List.of(
                new BossJobService(browser, cfg, notify, pool, null, gate),
                new Job51JobService(browser, null, cfg, pool, notify, gate),
                new LiepinJobService(browser, cfg, pool, notify, null, gate),
                new ZhilianJobService(browser, null, cfg, pool, notify, gate));
    }

    @Test
    void allPlatformsReleaseCancelledRunsWithoutBrowserOrNotificationSideEffects() {
        var browser = mock(PlaywrightManager.class);
        var cfg = mock(ConfigService.class);
        var pool = mock(ResumeMatchService.class);
        var notify = mock(NotificationService.class);
        var gate = new JobStartGate();
        var workers = platforms(browser, cfg, pool, notify, gate);
        for (var worker : workers) {
            var progress = new ArrayList<JobProgressMessage>();
            assertEquals(0, worker.executeSelectedDelivery(List.of(new JobMatchCandidateEntity()), progress::add, () -> true));
            assertFalse(worker.isRunning());
            assertEquals(0, worker.executeDeliveryWithOptions(false, 1, null, progress::add, () -> true));
            assertFalse(worker.isRunning());
            assertEquals(0, worker.executeDeliveryWithOptions(true, null, 5, progress::add, () -> true));
            assertFalse(worker.isRunning());
            assertTrue(progress.isEmpty(), worker.getPlatformName());
        }
        assertTrue(gate.closeIfIdle(() -> workers.stream().anyMatch(JobPlatformService::isRunning)));
        for (var worker : workers) {
            var blocked = new ArrayList<JobProgressMessage>();
            assertEquals(0, worker.executeSelectedDelivery(List.of(new JobMatchCandidateEntity()), blocked::add));
            assertEquals(0, worker.executeDeliveryWithOptions(true, null, 5, blocked::add));
            assertFalse(worker.isRunning());
            assertEquals(2, blocked.size(), worker.getPlatformName());
        }
        verifyNoInteractions(browser, cfg, pool, notify);
    }

    @Test
    void cancellationWhileWaitingForTheBrowserPreventsThePlatformAction() {
        var browser = readyManager("liepin", mock(Page.class));
        var cancelled = new AtomicBoolean();
        doAnswer(inv -> {
            cancelled.set(true);
            return inv.<Callable<?>>getArgument(0).call();
        }).when(browser).callOnPlaywright(any());
        var pool = mock(ResumeMatchService.class);
        var platform = mock(Liepin.class);
        var worker = new LiepinJobService(browser, mock(ConfigService.class), pool,
                mock(NotificationService.class), providerOf(platform), new JobStartGate());
        assertEquals(0, worker.executeSelectedDelivery(List.of(new JobMatchCandidateEntity()), m -> {}, cancelled::get));
        assertTrue(cancelled.get());
        assertFalse(worker.isRunning());
        verify(platform, never()).deliverCandidates(anyList());
        verify(browser).resumeLiepinMonitoring();
        verifyNoInteractions(pool);
    }

    @Test
    void previewUsesTheBrowserRoundAndDoesNotReuseItWhenNextLoginFails() {
        var pm = readyManager("liepin", mock(Page.class));
        var cfg = mock(ConfigService.class);
        when(cfg.getLiepinConfig()).thenReturn(new LiepinConfig());
        var pool = mock(ResumeMatchService.class);
        when(pool.beginRound()).thenReturn(987L);
        when(pool.unscoredPreview(987L, "liepin")).thenReturn("本轮观察 5 岗，待本人核对 2 岗");
        when(pool.unscoredPreview(null, "liepin")).thenReturn("本轮观察和待核对数量暂不可用");
        var notify = mock(NotificationService.class);
        var svc = new LiepinJobService(pm, cfg, pool, notify, providerOf(mock(Liepin.class)), new JobStartGate());
        var progress = new ArrayList<JobProgressMessage>();
        assertEquals(0, svc.executeScan(10, progress::add));
        String first = svc.getStatus().get("lastSummary").toString();
        assertTrue(first.contains("本轮观察 5 岗，待本人核对 2 岗"));
        assertFalse(first.contains("AI 达标"));
        assertTrue(first.contains("未发送"));
        assertNull(com.getjobs.application.service.CandidateRadar.currentId());
        when(pm.isLoggedIn("liepin")).thenReturn(false);
        assertEquals(0, svc.executeScan(10, progress::add));
        String next = svc.getStatus().get("lastSummary").toString();
        assertTrue(next.contains("请先登录") && next.contains("暂不可用"));
        assertFalse(next.contains("本轮观察 5 岗"));
        verifyNoInteractions(notify);
        var report = new com.getjobs.worker.boss.Boss.RunReport("scan", 1, 5, 3, 1, 0, 0, 0, Map.of(), "详情额度用尽")
                .withPreview("本轮观察 4 岗，待本人核对 3 岗");
        for (String text : List.of(report.brief(), report.summary())) {
            assertTrue(text.contains("待本人核对 3 岗") && text.contains("详情额度用尽"));
            assertFalse(text.contains("AI 达标") || text.contains("可处理 0"));
        }
    }

    @Test
    void liepinServiceEmitsLifecycleNotificationsOnlyOnNonScanDeliveries() {
        Page page = mock(Page.class);
        PlaywrightManager pm = readyManager("liepin", page);
        ConfigService cfg = mock(ConfigService.class);
        when(cfg.getLiepinConfig()).thenReturn(new LiepinConfig());
        ResumeMatchService rms = mock(ResumeMatchService.class);
        NotificationService notify = mock(NotificationService.class);

        Liepin liepin = mock(Liepin.class);
        when(liepin.execute()).thenReturn(2);

        LiepinJobService svc = new LiepinJobService(pm, cfg, rms, notify, providerOf(liepin), new JobStartGate());
        List<JobProgressMessage> progress = new ArrayList<>();

        int sent = svc.executeDeliveryWithLimit(5, progress::add);
        assertEquals(2, sent);
        verify(notify, times(1)).onTaskStart("liepin");
        verify(rms).deliveryBlock(1);
        verify(rms, never()).reserveDelivery(anyString(), anyList());
        verify(notify, times(1)).onTaskFinish(eq("liepin"), eq(2), anyString());

        reset(notify, rms);
        int scanned = svc.executeScan(10, progress::add);
        assertEquals(2, scanned);
        verifyNoInteractions(notify);
        verify(rms, never()).reserveDelivery(anyString(), anyList());
        verify(rms, never()).markCandidateAction(any());
    }

    @Test
    void job51AndZhilianEmitNotificationsWithoutChargingASecondTime() {
        Page p51 = mock(Page.class);
        PlaywrightManager pm51 = readyManager("51job", p51);
        ConfigService cfg51 = mock(ConfigService.class);
        when(cfg51.getJob51Config()).thenReturn(new Job51Config());
        ResumeMatchService rms51 = mock(ResumeMatchService.class);
        NotificationService notify51 = mock(NotificationService.class);
        Job51 job51 = mock(Job51.class);
        when(job51.deliverCandidates(anyList())).thenReturn(1);

        Job51JobService s51 = new Job51JobService(pm51, providerOf(job51), cfg51, rms51, notify51, new JobStartGate());
        JobMatchCandidateEntity c51 = new JobMatchCandidateEntity();
        c51.setId(1L);
        assertEquals(1, s51.executeSelectedDelivery(List.of(c51), m -> {}));
        verify(notify51).onTaskStart("51job");
        verify(rms51).deliveryBlock(1);
        verify(notify51).onTaskFinish(eq("51job"), eq(1), anyString());

        Page pz = mock(Page.class);
        PlaywrightManager pmz = readyManager("zhilian", pz);
        ConfigService cfgz = mock(ConfigService.class);
        when(cfgz.getZhilianConfig()).thenReturn(new ZhilianConfig());
        ResumeMatchService rmsz = mock(ResumeMatchService.class);
        NotificationService notifyz = mock(NotificationService.class);
        ZhiLian zhilian = mock(ZhiLian.class);
        when(zhilian.deliverCandidates(anyList())).thenReturn(1);

        ZhilianJobService sz = new ZhilianJobService(pmz, providerOf(zhilian), cfgz, rmsz, notifyz, new JobStartGate());
        JobMatchCandidateEntity cz = new JobMatchCandidateEntity();
        cz.setId(2L);
        assertEquals(1, sz.executeSelectedDelivery(List.of(cz), m -> {}));
        verify(notifyz).onTaskStart("zhilian");
        verify(rmsz).deliveryBlock(1);
        verify(rms51, never()).reserveDelivery(anyString(), anyList());
        verify(rmsz, never()).reserveDelivery(anyString(), anyList());
        verify(notifyz).onTaskFinish(eq("zhilian"), eq(1), anyString());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "51job,https://jobs.51job.com/shanghai/123.html",
            "liepin,https://www.liepin.com/job/123.shtml",
            "zhilian,https://www.zhaopin.com/jobdetail/abc123.htm"
    })
    void selectedWorkerRechecksQueueRedirectStopAndLastMomentChanges(String platform, String url) {
        for (String scenario : List.of("stale", "redirect", "changed", "stop", "valid", "stale-second", "timeout", "write-failed", "quota-failed", "stop-after-reserve")) {
            var job = new JobMatchCandidateEntity();
            job.setId(32L);
            job.setPlatform(platform);
            job.setCompanyName("合成单位");
            job.setJobName("合成岗位");
            job.setJobUrl(url);
            job.setDeliveryReview(new JobMatchCandidateEntity.DeliveryReview("a".repeat(64), null, null, null, 0, null, null));
            var pool = mock(ResumeMatchService.class);
            var guard = spy(com.getjobs.worker.common.DeliverySafetyGuard.fromPreset("balanced", 1));
            doNothing().when(guard).humanPacedWaitAndMaybeBreak(any(), any());
            var second = new JobMatchCandidateEntity();
            second.setId(33L);
            second.setPlatform(platform);
            second.setJobUrl(url.replace("123", "234"));
            second.setDeliveryReview(job.getDeliveryReview());
            var batch = scenario.equals("stale-second") ? List.of(job, second) : List.of(job);
            when(pool.findCandidatesByIds(List.of(32L, 33L))).thenReturn(List.of(job));
            when(pool.createSafetyGuard(batch.size())).thenReturn(guard);
            when(pool.isSelectionCurrent(job)).thenReturn(!scenario.equals("stale"), !scenario.equals("changed"));
            when(pool.markCandidateAction(job)).thenReturn(!"write-failed".equals(scenario));
            var cancelled = new AtomicBoolean();
            var reservation = new ResumeMatchService.DeliveryReservation("fixture", Map.of());
            when(pool.reserveDelivery(platform, batch)).thenAnswer(inv -> {
                if ("quota-failed".equals(scenario)) throw new IllegalStateException("synthetic storage failure");
                if ("stop-after-reserve".equals(scenario)) cancelled.set(true);
                return reservation;
            });
            var listing = mock(Page.class);
            var context = mock(com.microsoft.playwright.BrowserContext.class);
            var detail = mock(Page.class);
            var action = mock(com.microsoft.playwright.Locator.class);
            when(listing.context()).thenReturn(context);
            when(context.newPage()).thenReturn(detail);
            when(detail.url()).thenReturn(scenario.equals("redirect") ? url.replace("123", "567") : url + "?from=test");
            when(detail.locator(anyString())).thenReturn(action);
            when(action.first()).thenReturn(action);
            when(action.count()).thenReturn(1);
            if ("timeout".equals(scenario)) doThrow(new IllegalStateException("lost response")).when(action).click();
            when(action.isVisible()).thenAnswer(call -> {
                cancelled.set(scenario.equals("stop"));
                return true;
            });
            Object worker = switch (platform) {
                case "51job" -> new Job51(null);
                case "liepin" -> new Liepin();
                default -> new ZhiLian(null);
            };
            org.springframework.test.util.ReflectionTestUtils.setField(worker, "page", listing);
            org.springframework.test.util.ReflectionTestUtils.setField(worker, "resumeMatchService", pool);
            org.springframework.test.util.ReflectionTestUtils.setField(worker, "shouldStopCallback",
                    (java.util.function.Supplier<Boolean>) cancelled::get);
            int expected = "valid".equals(scenario) || "write-failed".equals(scenario) ? 1 : 0;
            boolean attempted = expected == 1 || "timeout".equals(scenario);
            try (var pacer = mockStatic(com.getjobs.worker.common.HumanBehaviorPacer.class);
                 var wait = mockStatic(com.getjobs.worker.utils.PlaywrightUtil.class)) {
                int actual = switch (worker) {
                    case Job51 jobs -> jobs.deliverCandidates(batch);
                    case Liepin jobs -> jobs.deliverCandidates(batch);
                    case ZhiLian jobs -> jobs.deliverCandidates(batch);
                    default -> throw new AssertionError(platform);
                };
                assertEquals(expected, actual, scenario);
                if ("valid".equals(scenario)) {
                    pacer.verify(() -> com.getjobs.worker.common.HumanBehaviorPacer.dwellOnJobCard(
                            eq(detail), anyString(), anyInt(), any(), any()));
                    wait.verify(() -> com.getjobs.worker.utils.PlaywrightUtil.sleep(2));
                }
            }
            verify(action, times(attempted ? 1 : 0)).click();
            verify(pool, times(expected)).markCandidateAction(job);
            verify(pool, times("valid".equals(scenario) ? 1 : 0)).finishDelivery("fixture");
            verify(pool, times("stop-after-reserve".equals(scenario) ? 1 : 0)).cancelBeforeClick(reservation);
            if (attempted) {
                var order = inOrder(pool, action);
                order.verify(pool).reserveDelivery(platform, batch);
                order.verify(action).click();
                if (expected == 1) order.verify(pool).markCandidateAction(job);
                if (!"valid".equals(scenario)) assertTrue(guard.isTripped());
            }
            verify(context, times(scenario.startsWith("stale") ? 0 : 1)).newPage();
        }
    }
}
