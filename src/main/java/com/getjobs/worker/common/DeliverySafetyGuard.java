package com.getjobs.worker.common;

import com.getjobs.application.service.NotificationService;
import com.getjobs.application.service.RoleFamilyNormalizer;
import com.microsoft.playwright.Page;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 招聘平台自动化保守频控与人工接管护栏：
 * - 单次运行上限 + 滑动 1 小时上限，避免短时间高频触达触发平台风控；
 * - 随机化人类节奏停顿（可被停止信号实时中断）；
 * - 强制叠加「同公司同类型岗位被拒」拦截；
 * - 遇到滑块/验证码/登录失效/连续异常立即熔断暂停，并通过通知提醒人工接管，绝不绕过验证码。
 */
@Slf4j
public class DeliverySafetyGuard {

    public enum Decision {
        ALLOW,
        SKIP_COMPANY_ROLE_REJECTED,
        STOP_RUN_LIMIT,
        STOP_HOURLY_LIMIT,
        STOP_HUMAN_TAKEOVER
    }

    public record CheckResult(Decision decision, String reason) {
        public boolean allowed() {
            return decision == Decision.ALLOW;
        }

        public boolean shouldStopRun() {
            return decision == Decision.STOP_RUN_LIMIT
                    || decision == Decision.STOP_HOURLY_LIMIT
                    || decision == Decision.STOP_HUMAN_TAKEOVER;
        }
    }

    private static final long ONE_HOUR_MILLIS = 60L * 60L * 1000L;

    private final int maxPerRun;
    private final int maxPerHour;
    private final int minDelaySeconds;
    private final int maxDelaySeconds;
    private final int maxConsecutiveErrors;
    private final PacePreset preset;
    private final HumanBehaviorPacer.MicroBreakTracker breakTracker;

    private final Deque<Long> hourlyWindow = new ArrayDeque<>();
    private int runDeliveries = 0;
    private int consecutiveErrors = 0;
    private volatile String trippedReason;

    public enum PacePreset {
        CONSERVATIVE("conservative", "保守护号", 15, 12, 14, 28, 2),
        BALANCED("balanced", "标准均衡", 30, 20, 8, 18, 3),
        FAST("fast", "高效冲刺", 40, 35, 4, 10, 3);

        public final String code;
        public final String label;
        public final int maxPerRun;
        public final int maxPerHour;
        public final int minDelaySec;
        public final int maxDelaySec;
        public final int maxConsecutiveErrors;

        PacePreset(String code, String label, int maxPerRun, int maxPerHour, int minDelaySec, int maxDelaySec, int maxConsecutiveErrors) {
            this.code = code;
            this.label = label;
            this.maxPerRun = maxPerRun;
            this.maxPerHour = maxPerHour;
            this.minDelaySec = minDelaySec;
            this.maxDelaySec = maxDelaySec;
            this.maxConsecutiveErrors = maxConsecutiveErrors;
        }

        public static PacePreset parse(String raw) {
            if (raw == null || raw.isBlank()) return BALANCED;
            String normalized = raw.trim().toLowerCase();
            return switch (normalized) {
                case "conservative", "safe", "slow" -> CONSERVATIVE;
                case "fast", "sprint", "turbo" -> FAST;
                default -> BALANCED;
            };
        }
    }

    public static DeliverySafetyGuard fromPreset(String presetCode, Integer maxPerRunOverride) {
        PacePreset preset = PacePreset.parse(presetCode);
        int runCap = (maxPerRunOverride != null && maxPerRunOverride > 0)
                ? maxPerRunOverride
                : preset.maxPerRun;
        int hourCap = (maxPerRunOverride != null && maxPerRunOverride > 0)
                ? Math.max(1, Math.min(preset.maxPerHour, maxPerRunOverride))
                : preset.maxPerHour;
        return new DeliverySafetyGuard(
                runCap,
                hourCap,
                preset.minDelaySec,
                preset.maxDelaySec,
                preset.maxConsecutiveErrors,
                preset
        );
    }

    public int getMaxPerRun() { return maxPerRun; }
    public int getMaxPerHour() { return maxPerHour; }
    public int getMinDelaySeconds() { return minDelaySeconds; }
    public int getMaxDelaySeconds() { return maxDelaySeconds; }
    public int getMaxConsecutiveErrors() { return maxConsecutiveErrors; }
    public PacePreset getPreset() { return preset; }

    public DeliverySafetyGuard() {
        this(
                readIntEnv("GETJOBS_SAFE_MAX_PER_RUN", 30, 1, 200),
                readIntEnv("GETJOBS_SAFE_MAX_PER_HOUR", 20, 1, 120),
                readIntEnv("GETJOBS_SAFE_MIN_DELAY_SEC", 8, 1, 120),
                readIntEnv("GETJOBS_SAFE_MAX_DELAY_SEC", 18, 2, 180),
                readIntEnv("GETJOBS_SAFE_MAX_CONSECUTIVE_ERRORS", 3, 1, 20),
                PacePreset.BALANCED
        );
    }

    public DeliverySafetyGuard(int maxPerRun, int maxPerHour, int minDelaySeconds, int maxDelaySeconds, int maxConsecutiveErrors) {
        this(maxPerRun, maxPerHour, minDelaySeconds, maxDelaySeconds, maxConsecutiveErrors, PacePreset.BALANCED);
    }

    public DeliverySafetyGuard(int maxPerRun, int maxPerHour, int minDelaySeconds, int maxDelaySeconds, int maxConsecutiveErrors, PacePreset preset) {
        this.maxPerRun = Math.max(1, maxPerRun);
        this.maxPerHour = Math.max(1, maxPerHour);
        this.minDelaySeconds = Math.max(0, minDelaySeconds);
        this.maxDelaySeconds = Math.max(this.minDelaySeconds, maxDelaySeconds);
        this.maxConsecutiveErrors = Math.max(1, maxConsecutiveErrors);
        this.preset = preset != null ? preset : PacePreset.BALANCED;
        this.breakTracker = new HumanBehaviorPacer.MicroBreakTracker(this.preset);
    }

    public synchronized CheckResult checkBeforeDelivery(
            String company,
            String jobTitle,
            Collection<String> rejectedCompanyRoles
    ) {
        return checkBeforeDeliveryAt(System.currentTimeMillis(), company, jobTitle, rejectedCompanyRoles);
    }

    public synchronized CheckResult checkBeforeDeliveryAt(
            long nowMillis,
            String company,
            String jobTitle,
            Collection<String> rejectedCompanyRoles
    ) {
        if (trippedReason != null) {
            return new CheckResult(Decision.STOP_HUMAN_TAKEOVER, trippedReason);
        }
        if (RoleFamilyNormalizer.matchesAny(rejectedCompanyRoles, company, jobTitle)) {
            return new CheckResult(
                    Decision.SKIP_COMPANY_ROLE_REJECTED,
                    "同公司同类型岗位已被拒绝，自动跳过：" + company + " - " + jobTitle
            );
        }
        if (runDeliveries >= maxPerRun) {
            return new CheckResult(
                    Decision.STOP_RUN_LIMIT,
                    "已达到保守单次投递上限（" + maxPerRun + " 条），自动停止以降低风控风险"
            );
        }
        evictExpired(nowMillis);
        if (hourlyWindow.size() >= maxPerHour) {
            return new CheckResult(
                    Decision.STOP_HOURLY_LIMIT,
                    "已达到每小时保守投递上限（" + maxPerHour + " 条/小时），自动暂停以降低风控风险"
            );
        }
        return new CheckResult(Decision.ALLOW, "OK");
    }

    public synchronized void recordDeliverySuccess() {
        recordDeliverySuccessAt(System.currentTimeMillis());
    }

    public synchronized void recordDeliverySuccessAt(long nowMillis) {
        evictExpired(nowMillis);
        hourlyWindow.addLast(nowMillis);
        runDeliveries++;
        consecutiveErrors = 0;
    }

    public synchronized boolean recordErrorAndCheckBreaker(String platform, String reason, NotificationService notificationService) {
        consecutiveErrors++;
        if (consecutiveErrors >= maxConsecutiveErrors) {
            tripForHumanTakeover(
                    platform,
                    "连续异常 " + consecutiveErrors + " 次（最近原因：" + reason + "），已自动暂停并等待人工检查",
                    notificationService
            );
            return true;
        }
        return false;
    }

    public synchronized void tripForHumanTakeover(String platform, String reason, NotificationService notificationService) {
        if (trippedReason != null) return;
        trippedReason = reason == null || reason.isBlank() ? "触发风控或验证，请人工接管" : reason;
        log.warn("[安全护栏][{}] {}", platform, trippedReason);
        if (notificationService != null) {
            try {
                notificationService.broadcastUrgent("[" + platform + " 安全护栏暂停] " + trippedReason);
            } catch (Exception e) {
                log.debug("[安全护栏] 通知发送失败: {}", e.getMessage());
            }
        }
    }

    /**
     * 四平台统一合规异常感知（仅检测不绕过）：
     * 命中滑块/验证码/WAF/403/掉登录重定向时返回明确原因，否则返回 null。
     * 同时对合法岗位详情页标题（如「芯片安全验证工程师」「短信验证码研发」「403岗位」）做反误报豁免。
     */
    public static String detectPageRiskAnomaly(String platform, String url, String title, String bodySnippet) {
        String u = url == null ? "" : url.toLowerCase(java.util.Locale.ROOT);
        String t = title == null ? "" : title.trim().toLowerCase(java.util.Locale.ROOT);
        String b = bodySnippet == null ? "" : bodySnippet.toLowerCase(java.util.Locale.ROOT);

        if (u.contains("verify-slider") || u.contains("sec-verify") || u.contains("nc_verify")
                || u.contains("captcha") || u.contains("geetest") || u.contains("security-check")
                || u.contains("/waf") || u.contains("waf-verify") || u.contains("punish")
                || u.contains("/verify.html") || u.contains("/verify?") || u.endsWith("/verify")) {
            return "检测到安全验证页（" + platform + "），已暂停等待人工处理";
        }
        boolean isHttp403Title = "403".equals(t) || t.contains("403 forbidden") || t.contains("error 403")
                || t.contains("http 403") || t.startsWith("403 ");
        boolean isJobListingTitle = looksLikeJobListingTitle(t);
        if (isHttp403Title || t.contains("访问异常") || t.contains("访问受限")
                || (!isJobListingTitle && (t.contains("安全验证") || t.contains("人机验证") || t.contains("验证码")))) {
            return "页面触发安全验证或访问受限（标题：" + (title == null ? "" : title.trim()) + "），已暂停等待人工处理";
        }
        if (b.contains("访问过于频繁") || b.contains("请完成安全验证") || b.contains("向右滑动完成验证")
                || b.contains("拖动滑块") || b.contains("请求过于频繁，请稍后再试") || b.contains("操作太频繁")) {
            return "页面出现高频限流或验证提示，已暂停保护账号";
        }
        // 检查掉登录跳转（仅匹配明确登录页，避免正常列表页误报）
        if ((u.contains("passport.zhaopin.com") && u.contains("login"))
                || u.contains("login.51job.com")
                || u.contains("www.liepin.com/login")
                || u.contains("c.liepin.com/login")
                || u.contains("zhipin.com/web/user/?ka=header-login")) {
            return "检测到账号会话失效跳转至登录页（" + platform + "），请重新扫码登录";
        }
        return null;
    }

    private static boolean looksLikeJobListingTitle(String lowerTitle) {
        if (lowerTitle == null || lowerTitle.isEmpty()) return false;
        boolean hasPlatformBrand = lowerTitle.contains("boss直聘") || lowerTitle.contains("猎聘")
                || lowerTitle.contains("智联招聘") || lowerTitle.contains("前程无忧") || lowerTitle.contains("51job");
        boolean hasJobNoun = lowerTitle.contains("工程师") || lowerTitle.contains("招聘")
                || lowerTitle.contains("岗位") || lowerTitle.contains("职位") || lowerTitle.contains("专家")
                || lowerTitle.contains("研发") || lowerTitle.contains("开发") || lowerTitle.contains("经理");
        return hasJobNoun && (hasPlatformBrand || (!lowerTitle.startsWith("安全验证") && !lowerTitle.startsWith("人机验证")));
    }

    public boolean isTripped() {
        return trippedReason != null;
    }

    public String getTrippedReason() {
        return trippedReason;
    }

    public synchronized int getRunDeliveries() {
        return runDeliveries;
    }

    /** 关键词切换间自然冷却（右偏态 4-11 秒，保守档更缓，可随时被停止信号中断）。 */
    public void keywordSwitchCooldown(BooleanSupplier shouldStop) {
        long minMs = preset == PacePreset.CONSERVATIVE ? 6000L : (preset == PacePreset.FAST ? 3000L : 4500L);
        long maxMs = preset == PacePreset.CONSERVATIVE ? 13000L : (preset == PacePreset.FAST ? 6500L : 10000L);
        HumanBehaviorPacer.interruptibleSleepMillis(HumanBehaviorPacer.sampleHumanDelayMillis(minMs, maxMs), shouldStop);
    }

    /** 列表翻页间自然冷却（右偏态 2.5-7 秒，可随时被停止信号中断）。 */
    public void pageTurnCooldown(BooleanSupplier shouldStop) {
        long minMs = preset == PacePreset.CONSERVATIVE ? 3800L : (preset == PacePreset.FAST ? 1800L : 2600L);
        long maxMs = preset == PacePreset.CONSERVATIVE ? 8500L : (preset == PacePreset.FAST ? 4200L : 6500L);
        HumanBehaviorPacer.interruptibleSleepMillis(HumanBehaviorPacer.sampleHumanDelayMillis(minMs, maxMs), shouldStop);
    }

    /** 单张卡片浏览阅读停顿 + 温和滚动 + 阶段性休整（抓岗预览与跳过时同样生效）。 */
    public void paceCardBrowse(
            Page page,
            String jdScrollSelector,
            int jdCharLength,
            BooleanSupplier shouldStop,
            Consumer<String> statusCb
    ) {
        HumanBehaviorPacer.dwellOnJobCard(page, jdScrollSelector, jdCharLength, preset, shouldStop);
        breakTracker.recordCardBrowsedAndMaybeBreak(shouldStop, statusCb);
    }

    /** 投递完成后按类人长尾节奏停顿，并按周期自动插入阶段性休整（Micro-Break）。 */
    public void humanPacedWaitAndMaybeBreak(BooleanSupplier shouldStop, Consumer<String> statusCb) {
        humanPacedWait(shouldStop);
        breakTracker.recordDeliveryAndMaybeBreak(shouldStop, statusCb);
    }

    /**
     * 按类人右偏态随机间隔等待，每 250ms 检查停止信号，确保用户点击「停止」能立刻响应。
     */
    public void humanPacedWait(BooleanSupplier shouldStop) {
        if (maxDelaySeconds <= 0) return;
        long delayMs = HumanBehaviorPacer.sampleHumanDelayMillis(minDelaySeconds * 1000L, maxDelaySeconds * 1000L);
        HumanBehaviorPacer.interruptibleSleepMillis(delayMs, shouldStop);
    }

    private void evictExpired(long nowMillis) {
        long cutoff = nowMillis - ONE_HOUR_MILLIS;
        while (!hourlyWindow.isEmpty() && hourlyWindow.peekFirst() < cutoff) {
            hourlyWindow.removeFirst();
        }
    }

    private static int readIntEnv(String name, int defaultVal, int min, int max) {
        String raw = System.getenv(name);
        if (raw == null || raw.isBlank()) return defaultVal;
        try {
            int parsed = Integer.parseInt(raw.trim());
            return Math.max(min, Math.min(max, parsed));
        } catch (NumberFormatException ignored) {
            return defaultVal;
        }
    }
}
