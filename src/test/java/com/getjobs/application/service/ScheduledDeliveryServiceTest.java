package com.getjobs.application.service;

import com.getjobs.application.controller.BossController;
import com.getjobs.application.controller.ResumeMatchController;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.worker.manager.PlaywrightManager;
import com.getjobs.worker.service.BossJobService;
import com.getjobs.worker.service.Job51JobService;
import com.getjobs.worker.service.JobStartGate;
import com.getjobs.worker.service.LiepinJobService;
import com.getjobs.worker.service.ZhilianJobService;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScheduledDeliveryServiceTest {

    private static final class QueueFixture {
        final ResumeMatchService pool = mock(ResumeMatchService.class);
        final PlaywrightManager browser = mock(PlaywrightManager.class);
        final BossJobService boss = mock(BossJobService.class);
        final LiepinJobService liepin = mock(LiepinJobService.class);
        final JobStartGate gate = new JobStartGate();
        final ConfigService config = mock(ConfigService.class);
        final ScheduledDeliveryService scheduler = new ScheduledDeliveryService(config, pool,
                null, null, browser, boss, liepin, mock(Job51JobService.class),
                mock(ZhilianJobService.class), gate);
        final ResumeMatchController controller = new ResumeMatchController(pool, scheduler);
        final Map<String, Object> request = Map.of("sameAccount", true, "candidateIds", List.of(1L), "expectedGreetings", Map.of("1", "原稿"),
                "expectedReviews", Map.of("1", "a".repeat(64)));

        QueueFixture() {
            when(config.updateConfig(anyString(), anyString())).thenReturn(true);
            when(config.batchUpdateConfigs(anyMap())).thenReturn(2);
            when(pool.deliverySlots()).thenReturn(10);
            when(pool.findCandidatesByIds(List.of(1L))).thenReturn(List.of(job(1L, "原稿")));
            when(browser.isLoggedIn("boss")).thenReturn(true);
        }

        static JobMatchCandidateEntity job(long id, String draft) {
            var row = new JobMatchCandidateEntity();
            row.setId(id);
            row.setPlatform("boss");
            row.setJobUrl("https://www.zhipin.com/job_detail/fixture-" + id + ".html");
            row.setGreetingDraft(draft);
            row.setDelivered(0);
            row.setDeliveryReview(new JobMatchCandidateEntity.DeliveryReview("a".repeat(64), draft, null, null, 0, null, null));
            return row;
        }

        boolean scan() {
            return scheduler.startQueueRun("scan", List.of("boss"), 10, 5, "本机模拟", null);
        }
    }

    @Test
    void roundStartupFailureIsVisibleWithoutStartingOrRetryingAnyPlatform() {
        var f = new QueueFixture();
        var messages = new java.util.ArrayList<String>();
        when(f.pool.beginRound()).thenThrow(new IllegalStateException("private fixture details"));
        when(f.config.getConfigValue(ScheduledDeliveryService.KEY_LAST_SUMMARY)).thenReturn("上一轮已完成");
        when(f.config.batchUpdateConfigs(anyMap())).thenReturn(0);
        try (var async = mockStatic(CompletableFuture.class)) {
            async.when(() -> CompletableFuture.runAsync(any(Runnable.class))).thenAnswer(call -> {
                call.<Runnable>getArgument(0).run();
                return new CompletableFuture<Void>();
            });
            assertTrue(f.scheduler.startQueueRun("scan", List.of("boss"), 10, 5, "本机模拟", messages::add));
            assertFalse(f.scheduler.isQueueRunning());
            assertEquals(1, messages.size());
            String message = messages.getFirst();
            assertTrue(message.contains("未启动") && message.contains("观察轮次"));
            assertFalse(message.contains("private"));
            verify(f.config).batchUpdateConfigs(argThat(values -> message.equals(values.get(ScheduledDeliveryService.KEY_LAST_SUMMARY))
                    && values.containsKey(ScheduledDeliveryService.KEY_LAST_RUN_AT)));
            assertEquals(message, f.scheduler.getStatusMap().get("lastSummary"));
            verify(f.pool, times(1)).beginRound();
            verifyNoInteractions(f.browser);
            verify(f.boss, never()).executeSelectedDelivery(anyList(), any(), any());
        }
    }

    @Test
    void staleMaterialOrIncompleteSelectionMustNeverStartAWorker() {
        var f = new QueueFixture();
        try (var async = mockStatic(CompletableFuture.class)) {
            var reply = f.controller.deliverSelectedAcrossPlatforms(Map.of("sameAccount", true, "candidateIds", List.of(1L),
                    "expectedGreetings", Map.of("1", "原稿"), "expectedReviews", Map.of("1", "f".repeat(64))));
            assertEquals(409, reply.getStatusCode().value());
            assertFalse(f.scheduler.isQueueRunning());
            when(f.pool.findCandidatesByIds(List.of(1L, 2L))).thenReturn(List.of(QueueFixture.job(1, "原稿")));
            var partial = f.controller.deliverSelectedAcrossPlatforms(Map.of("sameAccount", true, "candidateIds", List.of(1L, 2L),
                    "expectedGreetings", Map.of("1", "原稿", "2", "原稿"),
                    "expectedReviews", Map.of("1", "a".repeat(64), "2", "a".repeat(64))));
            assertEquals(409, partial.getStatusCode().value());
            assertFalse(f.scheduler.isQueueRunning());
            async.verifyNoInteractions();
            verifyNoInteractions(f.browser);
        }
    }

    @Test
    void changedWhileQueuedDoesNotStartTheWorker() {
        var f = new QueueFixture();
        var pending = new ArrayDeque<Runnable>();
        try (var async = mockStatic(CompletableFuture.class)) {
            async.when(() -> CompletableFuture.runAsync(any(Runnable.class))).thenAnswer(call -> {
                pending.add(call.getArgument(0));
                return new CompletableFuture<Void>();
            });
            assertEquals(200, f.controller.deliverSelectedAcrossPlatforms(f.request).getStatusCode().value());
            when(f.pool.findCandidatesByIds(List.of(1L))).thenReturn(List.of());
            pending.remove().run();
            verify(f.boss, never()).executeSelectedDelivery(anyList(), any(), any());
            assertFalse(f.scheduler.isQueueRunning());
        }
    }

    @Test
    void everySelectedPlatformMustBeLoggedInBeforeAdmissionAndAgainAtHandoff() {
        var f = new QueueFixture();
        var next = QueueFixture.job(2, "");
        next.setPlatform("liepin");
        next.setJobUrl("https://www.liepin.com/job/12.shtml");
        var rows = List.of(QueueFixture.job(1, "原稿"), next);
        when(f.pool.findCandidatesByIds(List.of(1L, 2L))).thenReturn(rows);
        var request = Map.<String, Object>of("sameAccount", true, "candidateIds", List.of(1L, 2L),
                "expectedGreetings", Map.of("1", "原稿", "2", ""),
                "expectedReviews", Map.of("1", "a".repeat(64), "2", "a".repeat(64)));
        var queued = new ArrayDeque<Runnable>();
        try (var async = mockStatic(CompletableFuture.class)) {
            async.when(() -> CompletableFuture.runAsync(any(Runnable.class))).thenAnswer(call -> {
                queued.add(call.getArgument(0));
                return new CompletableFuture<Void>();
            });
            var rejected = f.controller.deliverSelectedAcrossPlatforms(request);
            assertEquals(400, rejected.getStatusCode().value());
            assertTrue(rejected.getBody().get("message").toString().contains("猎聘未登录"));
            verify(f.pool, never()).beginSelection(anyList());
            assertTrue(queued.isEmpty());
            assertFalse(f.gate.busy());
            when(f.browser.isLoggedIn("liepin")).thenReturn(true, false);
            assertEquals(200, f.controller.deliverSelectedAcrossPlatforms(request).getStatusCode().value());
            verify(f.pool).beginSelection(rows);
            queued.remove().run();
            verify(f.boss, never()).executeSelectedDelivery(anyList(), any(), any());
            verify(f.liepin, never()).executeSelectedDelivery(anyList(), any(), any());
            verify(f.pool, never()).reserveDelivery(anyString(), anyList());
            verify(f.config).batchUpdateConfigs(argThat(changes ->
                    changes.get(ScheduledDeliveryService.KEY_LAST_SUMMARY).contains("猎聘未登录")));
            assertFalse(f.gate.busy());
        }
    }

    @Test
    void lastTextClickDoesNotResumeTheQueueAfterAnAttachmentStop() {
        var f = new QueueFixture();
        var next = QueueFixture.job(2, "");
        next.setPlatform("liepin");
        next.setJobUrl("https://www.liepin.com/job/12.shtml");
        when(f.pool.findCandidatesByIds(List.of(1L, 2L))).thenReturn(List.of(QueueFixture.job(1, "原稿"), next));
        when(f.browser.isLoggedIn("liepin")).thenReturn(true);
        when(f.boss.executeSelectedDelivery(anyList(), any(), any())).thenReturn(1);
        var stopped = new com.getjobs.worker.boss.Boss.RunReport("selected", 2L, 1, 1, 0, 1, 1, 0,
                Map.of(), "已点击文字发送，但图片已变化，未上传图片");
        when(f.boss.lastRun()).thenReturn(null, stopped);
        var messages = new java.util.ArrayList<String>();
        try (var async = mockStatic(CompletableFuture.class)) {
            async.when(() -> CompletableFuture.runAsync(any(Runnable.class))).thenAnswer(call -> {
                call.<Runnable>getArgument(0).run();
                return new CompletableFuture<Void>();
            });
            f.scheduler.startSelectedBatchDelivery(DeliverySelection.parse(Map.of("candidateIds", List.of(1L, 2L),
                    "expectedGreetings", Map.of("1", "原稿", "2", ""),
                    "expectedReviews", Map.of("1", "a".repeat(64), "2", "a".repeat(64)))), messages::add);
            verify(f.liepin, never()).executeSelectedDelivery(anyList(), any(), any());
            assertTrue(messages.getLast().contains("已停止") && messages.getLast().contains("未上传图片"));
            assertFalse(f.scheduler.isQueueRunning());
        }
    }

    @Test
    void requestedQueueScopeCannotSilentlyExpandToAllPlatforms() {
        var f = new QueueFixture();
        try (var async = mockStatic(CompletableFuture.class)) {
            for (Object bad : List.of("boss", List.of(), List.of("typo"), List.of("boss", "unknown"),
                    List.of("boss,liepin"))) {
                var reply = f.controller.runAllPlatforms(Map.of("mode", "deliver", "confirmed", true, "platforms", bad));
                assertEquals(400, reply.getStatusCode().value());
            }
            assertFalse(f.scheduler.isQueueRunning());
            async.verifyNoInteractions();
            var response = f.controller.runAllPlatforms(Map.of("mode", "deliver", "confirmed", true, "platforms", List.of("boss")));
            assertEquals(200, response.getStatusCode().value());
            var message = response.getBody().get("message").toString();
            assertTrue(message.contains("BOSS直聘"));
            assertFalse(message.contains("全平台") || message.contains("微信"));
            assertTrue(f.scheduler.getActiveQueueLabel().contains("BOSS直聘"));
        }
    }

    @Test
    void bossLimitRejectsBeforeDispatchAndReleasesBatchReservation() {
        var f = new QueueFixture();
        when(f.boss.startBlock(false)).thenReturn("详情额度已用完");
        try (var async = mockStatic(CompletableFuture.class)) {
            var response = f.controller.deliverSelectedAcrossPlatforms(f.request);
            assertEquals(400, response.getStatusCode().value());
            assertTrue(response.getBody().get("message").toString().contains("详情额度已用完"));
            assertFalse(f.scheduler.isQueueRunning());
            async.verifyNoInteractions();
            verifyNoInteractions(f.browser);
        }
    }

    @Test
    void selectedSummaryIncludesOnlyTheCurrentBossOutcome() {
        var f = new QueueFixture();
        var previous = new com.getjobs.worker.boss.Boss.RunReport("scan", 1L, 3, 2, 0, 0, 0, 0, Map.of(), "上次停止");
        var current = new com.getjobs.worker.boss.Boss.RunReport("selected", 2L, 1, 1, 1, 0, 0, 0, Map.of("岗位已关闭", 1), null);
        when(f.boss.lastRun()).thenReturn(previous, current);
        var messages = new java.util.ArrayList<String>();
        try (var async = mockStatic(CompletableFuture.class)) {
            async.when(() -> CompletableFuture.runAsync(any(Runnable.class))).thenAnswer(call -> {
                call.<Runnable>getArgument(0).run();
                return new CompletableFuture<Void>();
            });
            f.scheduler.startSelectedBatchDelivery(DeliverySelection.parse(f.request), messages::add);
            assertTrue(messages.getLast().contains("岗位已关闭 1"));
            assertFalse(messages.getLast().contains("上次停止"));
            f.scheduler.startSelectedBatchDelivery(DeliverySelection.parse(f.request), messages::add);
            assertFalse(messages.getLast().contains("岗位已关闭"), "本轮未生成报告时不能照搬上一轮");
        }
    }

    @Test
    void bossSinglePlatformAlsoRequiresTheReviewedDraft() {
        var f = new QueueFixture();
        var single = new BossController(f.boss, f.browser, null, f.pool);
        try (var async = mockStatic(CompletableFuture.class)) {
            assertEquals(409, single.deliverSelectedBoss(Map.of("sameAccount", true, "candidateIds", List.of(1L))).getStatusCode().value());
            assertEquals(409, single.deliverSelectedBoss(Map.of("sameAccount", true, "candidateIds", List.of(1L),
                    "expectedGreetings", Map.of("1", "旧稿"), "expectedReviews", Map.of("1", "a".repeat(64))))
                    .getStatusCode().value());
            when(f.boss.startBlock(false)).thenReturn("详情额度已用完");
            assertEquals(400, single.deliverSelectedBoss(f.request).getStatusCode().value());
            async.verifyNoInteractions();
        }
    }

    @Test
    void uninstallDoesNotInterruptAWorkerAndClosesAdmissionOnlyWhenIdle() {
        var f = new QueueFixture();
        when(f.boss.isRunning()).thenReturn(true, false);
        assertFalse(f.scheduler.prepareForUninstall());
        assertFalse(f.gate.isClosed());
        verify(f.boss, never()).stopDelivery();
        assertTrue(f.scheduler.prepareForUninstall());
        assertTrue(f.gate.isClosed());
        assertFalse(f.scan());
        assertFalse(f.scheduler.isQueueRunning());
        assertTrue(f.controller.deliverSelectedAcrossPlatforms(f.request).getStatusCode().is4xxClientError());
        verifyNoInteractions(f.browser);
    }

    @Test
    void reservationPrecedesAcceptanceAndEarlyStopSurvivesUntilDispatch() {
        var f = new QueueFixture();
        var pending = new ArrayDeque<Runnable>();
        try (var async = mockStatic(CompletableFuture.class)) {
            async.when(() -> CompletableFuture.runAsync(any(Runnable.class))).thenAnswer(call -> {
                pending.add(call.getArgument(0));
                return new CompletableFuture<Void>();
            });
            assertEquals(200, f.controller.deliverSelectedAcrossPlatforms(f.request).getStatusCode().value());
            assertTrue(f.scheduler.isQueueRunning(), "受理后即使线程未启动也必须占有队列");
            assertFalse(f.scheduler.prepareForUninstall());
            assertFalse(f.gate.isClosed());
            assertFalse(f.scheduler.getActiveQueueLabel().isBlank());
            assertFalse(f.scan());
            assertTrue(f.controller.deliverSelectedAcrossPlatforms(f.request).getStatusCode().is4xxClientError());
            assertEquals(1, pending.size());
            f.scheduler.stopQueueAndWorkers();
            assertFalse(f.scan(), "旧任务尚未退出，不得重用停止标志");
            pending.remove().run();
            assertFalse(f.scheduler.isQueueRunning());
            assertTrue(f.scan());
            assertTrue(f.scheduler.isQueueRunning());
            f.scheduler.stopQueueAndWorkers();
            pending.remove().run();
            verify(f.browser).isLoggedIn("boss"); // 仅受理前的登录预检；停止后不再读取或交接。
            verifyNoMoreInteractions(f.browser);
            verify(f.boss, never()).executeSelectedDelivery(anyList(), any(), any());
            verify(f.boss, never()).executeDeliveryWithOptions(anyBoolean(), any(), any(), any(), any());
            assertTrue(f.controller.deliverSelectedAcrossPlatforms(f.request).getStatusCode().is2xxSuccessful());
            pending.remove().run();
            verify(f.boss).executeSelectedDelivery(anyList(), any(), any());
            assertFalse(f.scheduler.isQueueRunning());
            assertEquals("", f.scheduler.getActiveQueueLabel());
        }
    }

    @Test
    void stopWhileCheckingLoginPreventsWorkerHandoffAndFailureReleasesReservation() {
        var f = new QueueFixture();
        when(f.browser.isLoggedIn("boss")).thenAnswer(call -> {
            f.scheduler.stopQueueAndWorkers();
            return true;
        });
        try (var async = mockStatic(CompletableFuture.class)) {
            async.when(() -> CompletableFuture.runAsync(any(Runnable.class)))
                    .thenThrow(new RejectedExecutionException("fixture"))
                    .thenAnswer(call -> {
                        call.<Runnable>getArgument(0).run();
                        return new CompletableFuture<Void>();
                    });
            assertThrows(RejectedExecutionException.class, f::scan);
            assertFalse(f.scheduler.isQueueRunning());
            assertTrue(f.scan());
            assertFalse(f.scheduler.isQueueRunning());
            assertEquals(400, f.controller.deliverSelectedAcrossPlatforms(f.request).getStatusCode().value());
            verify(f.pool, never()).beginSelection(anyList());
            verify(f.browser, times(2)).isLoggedIn("boss");
            verify(f.boss, never()).executeDeliveryWithOptions(anyBoolean(), any(), any(), any(), any());
            verify(f.boss, never()).executeSelectedDelivery(anyList(), any(), any());
            assertFalse(f.scheduler.isQueueRunning());
        }
    }

    @Test
    void selectedWorkerCancellationBelongsToThatBatchEvenAfterRestart() {
        var f = new QueueFixture();
        var signals = new ArrayDeque<BooleanSupplier>();
        when(f.boss.executeSelectedDelivery(anyList(), any(), any())).thenAnswer(call -> {
            BooleanSupplier stopped = call.getArgument(2);
            assertFalse(stopped.getAsBoolean());
            if (signals.isEmpty()) f.scheduler.stopQueueAndWorkers();
            signals.add(stopped);
            return 0;
        });
        try (var async = mockStatic(CompletableFuture.class)) {
            async.when(() -> CompletableFuture.runAsync(any(Runnable.class))).thenAnswer(call -> {
                call.<Runnable>getArgument(0).run();
                return new CompletableFuture<Void>();
            });
            assertEquals(200, f.controller.deliverSelectedAcrossPlatforms(f.request).getStatusCode().value());
            assertEquals(200, f.controller.deliverSelectedAcrossPlatforms(f.request).getStatusCode().value());
            assertEquals(2, signals.size());
            assertTrue(signals.getFirst().getAsBoolean());
            assertFalse(signals.getLast().getAsBoolean());
        }
    }

    @Test
    void stopAtWorkerHandoffMustSurviveTheWorkersOwnInitialization() {
        var browser = mock(PlaywrightManager.class);
        when(browser.isLoggedIn("boss")).thenReturn(true);
        var pool = mock(ResumeMatchService.class);
        var gate = new JobStartGate();
        var boss = spy(new BossJobService(browser, null, null, pool, null, gate));
        var scheduler = new ScheduledDeliveryService(mock(ConfigService.class), pool,
                null, null, browser, boss, mock(LiepinJobService.class), mock(Job51JobService.class),
                mock(ZhilianJobService.class), gate);
        var checks = new AtomicInteger();
        doAnswer(call -> {
            // 第一次是队列占用检查，第二次是即将交给平台；此刻平台尚未标记为运行中。
            if (checks.incrementAndGet() == 2) scheduler.stopQueueAndWorkers();
            return call.callRealMethod();
        }).when(boss).isRunning();
        try (var async = mockStatic(CompletableFuture.class)) {
            async.when(() -> CompletableFuture.runAsync(any(Runnable.class))).thenAnswer(call -> {
                call.<Runnable>getArgument(0).run();
                return new CompletableFuture<Void>();
            });
            assertTrue(scheduler.startQueueRun("scan", List.of("boss"), 10, 5, "模拟交接", null));
            assertTrue(checks.get() >= 3);
            verify(browser, never()).ensureReady();
            assertFalse(scheduler.isQueueRunning());
            assertFalse(boss.isRunning());
        }
    }

    @Test
    void staleOrMissingDraftRejectsTheWholeSelectionBeforeAnyWorkerStarts() {
        var f = new QueueFixture();
        var ids = List.of(1L, 2L);
        when(f.pool.findCandidatesByIds(ids)).thenReturn(List.of(
                QueueFixture.job(1, "原稿"), QueueFixture.job(2, "新稿")));
        try (var async = mockStatic(CompletableFuture.class)) {
            var conflict = f.controller.deliverSelectedAcrossPlatforms(Map.of(
                    "sameAccount", true, "candidateIds", ids, "expectedGreetings", Map.of("1", "原稿", "2", "旧稿"),
                    "expectedReviews", Map.of("1", "a".repeat(64), "2", "a".repeat(64))));
            assertEquals(409, conflict.getStatusCode().value());
            assertEquals(false, conflict.getBody().get("success"));
            assertFalse(f.scheduler.isQueueRunning());
            for (var invalid : List.of(Map.of(), Map.of("1", "原稿"), Map.of("1", "原稿", "2", 123),
                    Map.of("1", "原稿", "2", "新稿", "3", "未选择"))) {
                var response = f.controller.deliverSelectedAcrossPlatforms(Map.of("sameAccount", true, "candidateIds", ids, "expectedGreetings", invalid,
                        "expectedReviews", Map.of("1", "a".repeat(64), "2", "a".repeat(64))));
                assertEquals(400, response.getStatusCode().value());
            }
            assertEquals(400, f.controller.deliverSelectedAcrossPlatforms(Map.of("sameAccount", true, "candidateIds", ids)).getStatusCode().value());
            assertFalse(f.scheduler.isQueueRunning());
            async.verifyNoInteractions();
        }
    }

    @Test
    void digestKeepsUnscoredAndRejectedSeparateWithoutSendingMessages() {
        var pool = mock(ResumeMatchService.class);
        when(pool.getAnalytics("all")).thenReturn(Map.of("totals", Map.of(
                "skipOutsourcing", 0, "skipBlacklist", 0, "skipDuplicate", 1,
                "skipAi", 2, "unscored", 4, "scoreFailed", 3, "matchPending", 0)));
        when(pool.getTopPendingCandidates(8)).thenReturn(List.of());
        var scheduler = new ScheduledDeliveryService(null, pool, null, null, null, null, null, null, null, new JobStartGate());
        String digest = scheduler.buildWeChatDigest("试算完成", "scan");
        assertTrue(digest.contains("候选池累计"));
        assertTrue(digest.contains("AI 未达标 2｜未评分待核实 4（其中评分失败 3）｜达标待投 0"));
        assertFalse(digest.contains("微调门槛"));
        assertFalse(digest.contains("null"));
    }

    @Test
    void parsesTimesAndPlatformsSafely() {
        assertEquals(List.of("09:30", "14:05"), ScheduledDeliveryService.parseTimes("9:30， 14:05, invalid, 25:00"));
        assertEquals(List.of("boss", "liepin"), ScheduledDeliveryService.parsePlatforms("BOSS, liepin, unknown, boss"));
    }

    @Test
    void triggersOnlyOnConfiguredSlotAndRespectsWeekdays() {
        var cfg = new ScheduledDeliveryService.ScheduleConfig(
                true, List.of("09:30", "14:30"), true, List.of("boss"), 15, "deliver");

        // 2026-12-07 is Monday
        LocalDateTime mon0930 = LocalDateTime.of(2026, 12, 7, 9, 30, 10);
        assertTrue(ScheduledDeliveryService.shouldTriggerAt(mon0930, cfg, ""));
        // Same minute slot must not fire twice
        assertFalse(ScheduledDeliveryService.shouldTriggerAt(mon0930.plusSeconds(30), cfg, "2026-12-07 09:30"));
        // Different configured time later same day fires
        LocalDateTime mon1430 = LocalDateTime.of(2026, 12, 7, 14, 30, 0);
        assertTrue(ScheduledDeliveryService.shouldTriggerAt(mon1430, cfg, "2026-12-07 09:30"));
        // Non-matching minute does not fire
        assertFalse(ScheduledDeliveryService.shouldTriggerAt(LocalDateTime.of(2026, 12, 7, 9, 31, 0), cfg, ""));

        // 2026-12-12 is Saturday -> skipped when weekdaysOnly=true
        LocalDateTime sat0930 = LocalDateTime.of(2026, 12, 12, 9, 30, 0);
        assertFalse(ScheduledDeliveryService.shouldTriggerAt(sat0930, cfg, ""));

        // Allowed when weekdaysOnly=false
        var everyday = new ScheduledDeliveryService.ScheduleConfig(
                true, List.of("09:30"), false, List.of("boss"), 15, "scan");
        assertTrue(ScheduledDeliveryService.shouldTriggerAt(sat0930, everyday, ""));

        // Disabled schedule never fires
        var disabled = new ScheduledDeliveryService.ScheduleConfig(
                false, List.of("09:30"), false, List.of("boss"), 15, "scan");
        assertFalse(ScheduledDeliveryService.shouldTriggerAt(mon0930, disabled, ""));
    }

    @Test
    void dailyJitterVariesWithinZeroToTwelveMinutesAndFiresOncePerSlot() {
        java.util.Set<Integer> observed = new java.util.HashSet<>();
        java.time.LocalDate start = java.time.LocalDate.of(2026, 12, 1);
        for (int d = 0; d < 20; d++) {
            int j = ScheduledDeliveryService.computeDailyJitterMinutes(start.plusDays(d), "09:30");
            assertTrue(j >= 0 && j <= 12, "jitter out of range: " + j);
            observed.add(j);
        }
        assertTrue(observed.size() >= 4, "daily jitter should vary across days to avoid mechanical cadence");

        var cfg = new ScheduledDeliveryService.ScheduleConfig(
                true, List.of("09:30"), true, List.of("boss"), 15, "scan");
        java.time.LocalDate mon = java.time.LocalDate.of(2026, 12, 7);
        int jitter = ScheduledDeliveryService.computeDailyJitterMinutes(mon, "09:30");
        LocalDateTime target = LocalDateTime.of(2026, 12, 7, 9, 30).plusMinutes(jitter);

        String firedSlot = ScheduledDeliveryService.resolveTriggeredSlotWithJitter(target, cfg, "");
        assertEquals("2026-12-07 09:30", firedSlot);
        // Same jittered minute must not double-fire once recorded
        assertNull(ScheduledDeliveryService.resolveTriggeredSlotWithJitter(target.plusSeconds(30), cfg, firedSlot));
        // A different minute does not fire
        assertNull(ScheduledDeliveryService.resolveTriggeredSlotWithJitter(target.plusMinutes(1), cfg, ""));
    }
}
