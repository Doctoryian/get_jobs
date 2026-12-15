package com.getjobs.application.service;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClawbotRemoteCommandServiceTest {

    private static class StubConfigStore implements AppConfigStore {
        private final Map<String, String> kv = new HashMap<>();
        @Override public String getConfigValue(String key) { return kv.get(key); }
        @Override public boolean updateConfig(String key, String value) { kv.put(key, value); return true; }
        @Override public Map<String, String> getAiConfigs() { return Map.of(); }
        @Override public String getActiveAiProvider() { return "deepseek"; }
        @Override public Map<String, String> readScopedAiConfig(String providerKey) { return Map.of(); }
    }

    @Test
    void routesCommandsSafelyAndBlocksRemoteScanWhenAlertActive() {
        StubConfigStore store = new StubConfigStore();
        store.updateConfig(AccountRiskService.KEY_ACTIVE_HOURS_ENABLED, "false");
        AccountRiskService risk = new AccountRiskService(store, null);

        NotificationService notify = mock(NotificationService.class);
        ResumeMatchService match = mock(ResumeMatchService.class);
        ScheduledDeliveryService sched = mock(ScheduledDeliveryService.class);

        when(match.getTodayDeliveredCount(anyString())).thenReturn(3);
        when(match.getPacePreset()).thenReturn("balanced");
        when(match.countPendingMatchedCandidates()).thenReturn(7);
        when(sched.loadConfig()).thenReturn(new ScheduledDeliveryService.ScheduleConfig(
                false, java.util.List.of("09:30"), true, java.util.List.of("boss"), 15, "scan"));
        when(sched.buildWeChatDigest(anyString(), eq("scan"))).thenReturn("[GetJob 日报] 第 2 轮观察 0 个岗位");
        when(sched.startQueueRun(eq("scan"), isNull(), isNull(), eq(20), anyString(), isNull())).thenReturn(true);

        ClawbotRemoteCommandService svc = new ClawbotRemoteCommandService(notify, risk, match, sched, null);

        assertNull(svc.handleCommand("今天天气不错"));
        assertTrue(svc.handleCommand("帮助").contains("状态"));
        assertTrue(svc.handleCommand("状态").contains("待投高分：7 个"));
        for (String alias : java.util.List.of("日报", "高分", "精选", "digest")) {
            assertTrue(svc.handleCommand(alias).contains("第 2 轮观察 0 个岗位"));
        }
        assertTrue(svc.handleCommand("帮助").contains("轮次"));
        assertFalse(svc.handleCommand("状态").contains("查看清单"));
        String accepted = svc.handleCommand("抓岗");
        assertTrue(accepted.contains("已受理"));
        assertFalse(accepted.contains("Top 8"));

        String stopReply = svc.handleCommand("停止");
        assertTrue(stopReply.contains("已发送停止指令"));
        verify(sched, times(1)).stopQueueAndWorkers();

        // 存在未解除人工接管告警时，远程「抓岗」必须拒绝启动
        risk.raiseHumanTakeoverAlert("BOSS直聘", "触发安全滑块验证");
        String blocked = svc.handleCommand("抓岗");
        assertTrue(blocked.contains("无法启动"));
        assertTrue(blocked.contains("BOSS直聘"));
    }
}
