package com.getjobs.worker.common;

import com.getjobs.application.service.AccountRiskService;
import com.getjobs.application.service.AppConfigStore;
import com.getjobs.worker.boss.Boss;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AntiRiskV250GuardTest {

    @Test
    void unavailableOrUnwritableQuotaNeverBecomesExtraCapacity() {
        var guard = DeliverySafetyGuard.fromPreset("balanced", null).withExternalCardClickTracker(
                () -> { throw new IllegalStateException("synthetic read error"); },
                () -> { throw new IllegalStateException("synthetic write error"); });
        assertTrue(guard.checkBeforeCardClick().shouldStopRun());
        assertThrows(IllegalStateException.class, guard::recordCardClick);
        var config = org.mockito.Mockito.mock(AppConfigStore.class);
        var risk = new AccountRiskService(config, null);
        assertThrows(IllegalStateException.class, risk::recordHourlyCardClick);
        org.mockito.Mockito.when(config.getConfigValue(AccountRiskService.KEY_HOURLY_TIMESTAMPS)).thenReturn("broken");
        assertThrows(IllegalStateException.class, risk::getHourlyDeliveredCount);
    }

    @Test
    void recoveryPresetEnforcesWarmupBudgetsAndSuppressesFirstImgResume() {
        DeliverySafetyGuard recovery = DeliverySafetyGuard.fromPreset("recovery", null);
        assertEquals(DeliverySafetyGuard.PacePreset.RECOVERY, recovery.getPreset());
        assertEquals(6, recovery.getMaxPerRun());
        assertEquals(6, recovery.getMaxPerHour());
        assertEquals(25, recovery.getMinDelaySeconds());
        assertEquals(55, recovery.getMaxDelaySeconds());
        assertEquals(2, recovery.getMaxConsecutiveErrors());
        assertEquals(25, recovery.getMaxCardClicksPerRun());
        assertEquals(25, recovery.getMaxCardClicksPerHour());
        assertEquals(25, recovery.getMaxCardsPerKeyword());
        assertEquals(12, recovery.getMaxSessionMinutes());
        assertTrue(recovery.shouldSuppressFirstImgResume());

        // 别名解析兼容
        assertEquals(DeliverySafetyGuard.PacePreset.RECOVERY, DeliverySafetyGuard.PacePreset.parse("warmup"));
        assertFalse(DeliverySafetyGuard.fromPreset("conservative", null).shouldSuppressFirstImgResume());
    }

    @Test
    void cardClickBudgetAndSessionDurationLimitStopRunAcrossSessions() {
        long start = 1_700_000_000_000L;
        AtomicInteger externalHourlyClicks = new AtomicInteger(23);
        DeliverySafetyGuard guard = new DeliverySafetyGuard(
                6, 6, 25, 55, 2, DeliverySafetyGuard.PacePreset.RECOVERY, start
        ).withExternalCardClickTracker(externalHourlyClicks::get, externalHourlyClicks::incrementAndGet);

        // 23 -> 允许 -> 24 -> 允许 -> 25 -> 命中跨轮 1 小时详情点击上限（25/25）
        assertTrue(guard.checkBeforeCardClickAt(start + 60_000L).allowed());
        guard.recordCardClickAt(start + 60_000L);
        assertEquals(24, externalHourlyClicks.get());

        assertTrue(guard.checkBeforeCardClickAt(start + 120_000L).allowed());
        guard.recordCardClickAt(start + 120_000L);
        assertEquals(25, externalHourlyClicks.get());

        DeliverySafetyGuard.CheckResult capped = guard.checkBeforeCardClickAt(start + 180_000L);
        assertEquals(DeliverySafetyGuard.Decision.STOP_CARD_CLICK_LIMIT, capped.decision());
        assertTrue(capped.shouldStopRun());

        // 验证单次最长连续运行时长限制（RECOVERY 12 分钟）
        DeliverySafetyGuard fresh = new DeliverySafetyGuard(
                6, 6, 25, 55, 2, DeliverySafetyGuard.PacePreset.RECOVERY, start
        );
        assertTrue(fresh.checkBeforeCardClickAt(start + 11 * 60_000L).allowed());
        DeliverySafetyGuard.CheckResult timedOut = fresh.checkBeforeCardClickAt(start + 12 * 60_000L + 1000L);
        assertEquals(DeliverySafetyGuard.Decision.STOP_SESSION_DURATION_LIMIT, timedOut.decision());
        assertTrue(timedOut.shouldStopRun());
    }

    @Test
    void consecutiveDetailErrorsTripBreakerWhileSuccessResetsCounter() {
        DeliverySafetyGuard guard = DeliverySafetyGuard.fromPreset("recovery", null);
        // 1 次错误后成功，重置计数
        assertFalse(guard.recordErrorAndCheckBreaker("BOSS直聘", "超时1", null));
        guard.recordCardClickSuccess();
        assertFalse(guard.recordErrorAndCheckBreaker("BOSS直聘", "超时2", null));
        // 连续第 2 次错误立即触发熔断（不再盲撞 13 次）
        assertTrue(guard.recordErrorAndCheckBreaker("BOSS直聘", "超时3", null));
        assertTrue(guard.isTripped());
        assertEquals(DeliverySafetyGuard.Decision.STOP_HUMAN_TAKEOVER, guard.checkBeforeCardClick().decision());
    }

    @Test
    void bossDomPreFilterSkipsObviousMismatchesWithoutClickingDetailApi() {
        List<Integer> expectedSalary = List.of(12, 25);
        Set<String> blackCompanies = Set.of("某某外包");
        Set<String> blackJobs = Set.of("产品经理", "销售");
        Set<String> rejectedCompanyRoles = Set.of("深信服::backend");

        // 1. 外包公司直接跳过
        Boss.PreFilterDecision r1 = Boss.evaluateCardPreFilterRules(
                new Boss.CardPreview("Python开发工程师", "北京外企德科人力", "15-20K", "深圳"),
                false, blackCompanies, blackJobs, rejectedCompanyRoles, expectedSalary, null
        );
        assertNotNull(r1);
        assertEquals("SKIP_OUTSOURCING", r1.decision());

        // 2. 明显超出薪资范围（30-40K vs [12, 25]）直接跳过
        Boss.PreFilterDecision r2 = Boss.evaluateCardPreFilterRules(
                new Boss.CardPreview("系统驱动开发专家", "德赛西威", "30-40K·13薪", "深圳"),
                false, blackCompanies, blackJobs, rejectedCompanyRoles, expectedSalary, null
        );
        assertNotNull(r2);
        assertEquals("SKIP_SALARY", r2.decision());

        // 3. 实习岗位在非实习关键词下直接跳过
        Boss.PreFilterDecision r3 = Boss.evaluateCardPreFilterRules(
                new Boss.CardPreview("软件开发实习生", "思乐智科技", "150-200元/天", "深圳"),
                false, blackCompanies, blackJobs, rejectedCompanyRoles, expectedSalary, null
        );
        assertNotNull(r3);
        assertEquals("SKIP_BLACKLIST", r3.decision());

        // 4. 职位黑名单命中直接跳过
        Boss.PreFilterDecision r4 = Boss.evaluateCardPreFilterRules(
                new Boss.CardPreview("AI产品经理", "大疆创新", "18-25K", "深圳"),
                false, blackCompanies, blackJobs, rejectedCompanyRoles, expectedSalary, null
        );
        assertNotNull(r4);
        assertEquals("SKIP_BLACKLIST", r4.decision());

        // 5. 跨平台已投直接跳过
        Boss.PreFilterDecision r5 = Boss.evaluateCardPreFilterRules(
                new Boss.CardPreview("Python后端开发", "健康医疗科技", "15-22K", "深圳"),
                false, blackCompanies, blackJobs, rejectedCompanyRoles, expectedSalary, "猎聘"
        );
        assertNotNull(r5);
        assertEquals("SKIP_DUPLICATE", r5.decision());

        // 6. 合法目标岗位应放行点击
        Boss.PreFilterDecision ok = Boss.evaluateCardPreFilterRules(
                new Boss.CardPreview("Python应用开发工程师", "智慧医疗科技", "15-24K·14薪", "深圳"),
                false, blackCompanies, blackJobs, rejectedCompanyRoles, expectedSalary, null
        );
        assertNull(ok);

        // 7. 薪资未解码（含乱码/空字符串）绝不误杀，放行点击交由详情 JSON 判定
        Boss.PreFilterDecision garbled = Boss.evaluateCardPreFilterRules(
                new Boss.CardPreview("应用开发工程师", "某科技公司", "\uE8F1\uE8F5-\uE8F2\uE8F0K", "深圳"),
                false, blackCompanies, blackJobs, rejectedCompanyRoles, expectedSalary, null
        );
        assertNull(garbled);
    }

    @Test
    void accountRiskServiceTracksHourlyCardClicksAndSurfacesCautionWhenFull() {
        Map<String, String> store = new ConcurrentHashMap<>();
        AppConfigStore cfg = new AppConfigStore() {
            @Override public String getConfigValue(String key) { return store.get(key); }
            @Override public boolean updateConfig(String key, String value) { store.put(key, value); return true; }
            @Override public Map<String, String> getAiConfigs() { return Map.of(); }
            @Override public String getActiveAiProvider() { return "deepseek"; }
            @Override public Map<String, String> readScopedAiConfig(String providerKey) { return Map.of(); }
        };
        AccountRiskService risk = new AccountRiskService(cfg, null);
        long now = System.currentTimeMillis();
        // 过期记录（2 小时前）应被滑动窗口剔除
        risk.recordHourlyCardClickAt(now - 2L * 3600_000L);
        assertEquals(1, risk.recordHourlyCardClickAt(now));
        assertEquals(1, risk.getHourlyCardClickCountAt(now));

        // 写满恢复期上限（25 次）
        for (int i = 0; i < 24; i++) {
            risk.recordHourlyCardClickAt(now);
        }
        Map<String, Object> snap = risk.buildStatusSnapshot(2, 6, 6, 3, "recovery");
        assertEquals(25, snap.get("hourlyCardClicks"));
        assertEquals(25, snap.get("hourlyCardClickLimit"));
        assertEquals(12, snap.get("maxSessionMinutes"));
        assertEquals("caution", snap.get("healthLevel"));
        assertEquals("额度已满", snap.get("healthLabel"));
        assertEquals(0, snap.get("remainingCardClicks"));
        assertEquals(now + 3_600_001L, snap.get("cardRetryAt"));
        assertEquals(4, snap.get("remainingDeliveries"));
        assertEquals(0L, snap.get("deliveryRetryAt"));
        // 切换到更低的上限后，仅过期第一条仍然没有空位。
        store.put(AccountRiskService.KEY_HOURLY_CARD_TIMESTAMPS,
                (now - 50_000) + "," + store.get(AccountRiskService.KEY_HOURLY_CARD_TIMESTAMPS));
        assertEquals(now + 3_600_001L, risk.buildStatusSnapshot(2, 6, 6, 3, "recovery").get("cardRetryAt"));
        store.clear();
        var ready = risk.buildStatusSnapshot(2, 6, 6, 3, "recovery");
        assertEquals(25, ready.get("remainingCardClicks"));
        assertEquals(0L, ready.get("cardRetryAt"));
    }

    @Test
    void greetingStyleVariesAcrossDifferentJobsWhileStayingDeterministic() {
        String s1 = JobRelevanceFilter.selectGreetingStyle("东软集团", "医疗信息化实施工程师");
        String s1Repeat = JobRelevanceFilter.selectGreetingStyle("东软集团", "医疗信息化实施工程师");
        assertEquals(s1, s1Repeat);

        Set<String> styles = new HashSet<>();
        for (int i = 0; i < 20; i++) {
            styles.add(JobRelevanceFilter.selectGreetingStyle("公司" + i, "Python后端开发" + i));
        }
        assertTrue(styles.size() >= 3, "expected varied greeting opening styles across jobs, got " + styles.size());
    }
}
