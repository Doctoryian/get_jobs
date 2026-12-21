package com.getjobs.application.service;

import com.getjobs.worker.common.DeliverySafetyGuard;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.time.LocalTime;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AccountRiskServiceTest {

    private static class InMemoryConfigStore implements AppConfigStore {
        private final Map<String, String> map = new HashMap<>();

        @Override
        public String getConfigValue(String key) {
            return map.get(key);
        }

        @Override
        public boolean updateConfig(String key, String value) {
            map.put(key, value);
            return true;
        }

        @Override
        public Map<String, String> getAiConfigs() {
            return Map.of();
        }

        @Override
        public String getActiveAiProvider() {
            return "deepseek";
        }

        @Override
        public Map<String, String> readScopedAiConfig(String providerKey) {
            return Map.of();
        }
    }

    @Test
    void activeHoursGuardHandlesDaytimeAndOvernightCorrectly() {
        assertTrue(AccountRiskService.isWithinActiveHours(LocalTime.of(9, 0), true, "08:30", "22:30"));
        assertTrue(AccountRiskService.isWithinActiveHours(LocalTime.of(22, 30), true, "08:30", "22:30"));
        assertFalse(AccountRiskService.isWithinActiveHours(LocalTime.of(2, 15), true, "08:30", "22:30"));
        assertFalse(AccountRiskService.isWithinActiveHours(LocalTime.of(23, 0), true, "08:30", "22:30"));
        assertTrue(AccountRiskService.isWithinActiveHours(LocalTime.of(2, 15), false, "08:30", "22:30"));
    }

    @Test
    void persistentHourlyQuotaTracksAndEvictsRollingWindow() {
        InMemoryConfigStore store = new InMemoryConfigStore();
        AccountRiskService risk = new AccountRiskService(store, null);

        long base = 1_760_000_000_000L;
        store.updateConfig(AccountRiskService.KEY_HOURLY_TIMESTAMPS, Long.toString(base));
        assertEquals(1, risk.getHourlyDeliveredCountAt(base));
        store.updateConfig(AccountRiskService.KEY_HOURLY_TIMESTAMPS, base + "," + (base + 10 * 60_000L));
        assertEquals(2, risk.getHourlyDeliveredCountAt(base + 10 * 60_000L));
        assertEquals(2, risk.getHourlyDeliveredCountAt(base + 50 * 60_000L));
        assertEquals(2, risk.getHourlyDeliveredCountAt(base + 60 * 60_000L));
        assertEquals(1, risk.getHourlyDeliveredCountAt(base + 60 * 60_000L + 1));

        // 65 分钟后，第一条已滑出 1 小时窗口，第二条仍在窗口内
        assertEquals(1, risk.getHourlyDeliveredCountAt(base + 65 * 60_000L));
        // 模拟应用重启：新建 Bean 读取同一持久化存储
        AccountRiskService restarted = new AccountRiskService(store, null);
        assertEquals(1, restarted.getHourlyDeliveredCountAt(base + 65 * 60_000L));
    }

    @Test
    void humanTakeoverAlertTriggersUrgentBroadcastAndClearsOnAck() {
        InMemoryConfigStore store = new InMemoryConfigStore();
        AtomicInteger urgentCalls = new AtomicInteger(0);
        NotificationService stubNotify = new NotificationService(store, null) {
            @Override
            public boolean broadcastUrgent(String text) {
                urgentCalls.incrementAndGet();
                return true;
            }
        };

        AccountRiskService risk = new AccountRiskService(store, stubNotify);
        long id1 = risk.raiseHumanTakeoverAlert("BOSS直聘", "检测到滑块验证");
        long id2 = risk.raiseHumanTakeoverAlert("BOSS直聘", "检测到滑块验证");
        assertEquals(id1, id2, "相同平台同原因不重复刷屏告警");
        assertEquals(1, urgentCalls.get());
        assertTrue(risk.hasActiveAlert());

        Map<String, Object> snap = risk.buildStatusSnapshot(2, 15, 20, 5, "balanced");
        assertEquals("alert", snap.get("healthLevel"));
        assertEquals(true, snap.get("activeAlert"));

        assertTrue(risk.acknowledgeAlert());
        assertFalse(risk.hasActiveAlert());
    }

    @Test
    void unifiedPageRiskDetectorCatchesAllFourPlatformsWithoutFalsePositives() {
        assertNotNull(DeliverySafetyGuard.detectPageRiskAnomaly("BOSS直聘", "https://www.zhipin.com/web/passport/zp/verify.html", "安全验证", ""));
        assertNotNull(DeliverySafetyGuard.detectPageRiskAnomaly("猎聘", "https://www.liepin.com/login/", "登录", ""));
        assertNotNull(DeliverySafetyGuard.detectPageRiskAnomaly("前程无忧", "https://we.51job.com/pc/search", "403 访问受限", ""));
        assertNotNull(DeliverySafetyGuard.detectPageRiskAnomaly("智联招聘", "https://www.zhaopin.com/sou/", "职位搜索", "您的访问过于频繁，请完成安全验证"));
        assertNotNull(DeliverySafetyGuard.detectPageRiskAnomaly("智联招聘", "https://passport.zhaopin.com/org/login", "登录", ""));

        assertNull(DeliverySafetyGuard.detectPageRiskAnomaly("BOSS直聘", "https://www.zhipin.com/web/geek/job?query=python", "Python招聘-BOSS直聘", "职位列表 薪资 20-35K"));
        assertNull(DeliverySafetyGuard.detectPageRiskAnomaly("猎聘", "https://www.liepin.com/zhaopin/?key=java", "Java招聘-猎聘", "双休 五险一金"));
    }

    @Test
    void quietHoursAndClawbotTextExtractionWorkAsExpected() {
        // 跨夜勿扰 23:00 - 08:00
        assertTrue(NotificationService.isWithinQuietHours(LocalTime.of(23, 30), true, "23:00", "08:00"));
        assertTrue(NotificationService.isWithinQuietHours(LocalTime.of(7, 59), true, "23:00", "08:00"));
        assertFalse(NotificationService.isWithinQuietHours(LocalTime.of(8, 0), true, "23:00", "08:00"));
        assertFalse(NotificationService.isWithinQuietHours(LocalTime.of(14, 0), true, "23:00", "08:00"));
        assertFalse(NotificationService.isWithinQuietHours(LocalTime.of(1, 0), false, "23:00", "08:00"));

        JSONObject ilinkMsg = new JSONObject().put("item_list", new JSONArray()
                .put(new JSONObject().put("type", 1).put("text_item", new JSONObject().put("text", "  状态  "))));
        assertEquals("状态", NotificationService.extractClawbotText(ilinkMsg));
    }
}
