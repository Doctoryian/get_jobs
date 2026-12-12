package com.getjobs.application.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ScheduledDeliveryServiceTest {

    @Test
    void digestKeepsUnscoredAndRejectedSeparateWithoutSendingMessages() {
        var pool = mock(ResumeMatchService.class);
        when(pool.getAnalytics("all")).thenReturn(Map.of("totals", Map.of(
                "skipOutsourcing", 0, "skipBlacklist", 0, "skipDuplicate", 1,
                "skipAi", 2, "unscored", 4, "scoreFailed", 3, "matchPending", 0)));
        when(pool.getTopPendingCandidates(8)).thenReturn(List.of());
        var scheduler = new ScheduledDeliveryService(null, pool, null, null, null, null, null, null, null);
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
