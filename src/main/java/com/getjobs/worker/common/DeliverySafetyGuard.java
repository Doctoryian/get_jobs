package com.getjobs.worker.common;

import com.getjobs.application.service.NotificationService;
import com.getjobs.application.service.RoleFamilyNormalizer;
import com.microsoft.playwright.Page;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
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
    static final List<String> BODY_RISK_PROMPTS = List.of("访问过于频繁", "请完成安全验证", "向右滑动完成验证",
            "拖动滑块", "请求过于频繁，请稍后再试", "操作太频繁");

    public enum Decision {
        ALLOW,
        SKIP_COMPANY_ROLE_REJECTED,
        STOP_RUN_LIMIT,
        STOP_HOURLY_LIMIT,
        STOP_CARD_CLICK_LIMIT,
        STOP_SESSION_DURATION_LIMIT,
        STOP_HUMAN_TAKEOVER
    }

    public record CheckResult(Decision decision, String reason) {
        public boolean allowed() {
            return decision == Decision.ALLOW;
        }

        public boolean shouldStopRun() {
            return decision == Decision.STOP_RUN_LIMIT
                    || decision == Decision.STOP_HOURLY_LIMIT
                    || decision == Decision.STOP_CARD_CLICK_LIMIT
                    || decision == Decision.STOP_SESSION_DURATION_LIMIT
                    || decision == Decision.STOP_HUMAN_TAKEOVER;
        }
    }

    private static final long ONE_HOUR_MILLIS = 60L * 60L * 1000L;

    private final int maxPerRun;
    private final int maxPerHour;
    private final int minDelaySeconds;
    private final int maxDelaySeconds;
    private final int maxConsecutiveErrors;
    private final int maxCardClicksPerRun;
    private final int maxCardClicksPerHour;
    private final int maxCardsPerKeyword;
    private final int maxSessionMinutes;
    private final PacePreset preset;
    private final HumanBehaviorPacer.MicroBreakTracker breakTracker;
    private final long sessionStartMillis;

    private final Deque<Long> hourlyWindow = new ArrayDeque<>();
    private final Deque<Long> hourlyCardClickWindow = new ArrayDeque<>();
    private int runDeliveries = 0;
    private int runCardClicks = 0;
    private int consecutiveErrors = 0;
    private volatile String trippedReason;
    private volatile java.util.function.IntSupplier externalHourlyCardClickSupplier;
    private volatile Runnable externalCardClickRecorder;

    public enum PacePreset {
        RECOVERY("recovery", "养号恢复期", 6, 6, 25, 55, 2, 25, 25, 25, 12, true),
        CONSERVATIVE("conservative", "保守护号", 15, 12, 14, 28, 2, 45, 45, 35, 20, false),
        BALANCED("balanced", "标准均衡", 30, 20, 8, 18, 3, 70, 70, 45, 25, false),
        FAST("fast", "高效冲刺", 40, 35, 4, 10, 3, 110, 110, 65, 35, false);

        public final String code;
        public final String label;
        public final int maxPerRun;
        public final int maxPerHour;
        public final int minDelaySec;
        public final int maxDelaySec;
        public final int maxConsecutiveErrors;
        public final int maxCardClicksPerRun;
        public final int maxCardClicksPerHour;
        public final int maxCardsPerKeyword;
        public final int maxSessionMinutes;
        public final boolean suppressFirstImgResume;

        PacePreset(
                String code,
                String label,
                int maxPerRun,
                int maxPerHour,
                int minDelaySec,
                int maxDelaySec,
                int maxConsecutiveErrors,
                int maxCardClicksPerRun,
                int maxCardClicksPerHour,
                int maxCardsPerKeyword,
                int maxSessionMinutes,
                boolean suppressFirstImgResume
        ) {
            this.code = code;
            this.label = label;
            this.maxPerRun = maxPerRun;
            this.maxPerHour = maxPerHour;
            this.minDelaySec = minDelaySec;
            this.maxDelaySec = maxDelaySec;
            this.maxConsecutiveErrors = maxConsecutiveErrors;
            this.maxCardClicksPerRun = maxCardClicksPerRun;
            this.maxCardClicksPerHour = maxCardClicksPerHour;
            this.maxCardsPerKeyword = maxCardsPerKeyword;
            this.maxSessionMinutes = maxSessionMinutes;
            this.suppressFirstImgResume = suppressFirstImgResume;
        }

        public static PacePreset parse(String raw) {
            if (raw == null || raw.isBlank()) return BALANCED;
            String normalized = raw.trim().toLowerCase();
            return switch (normalized) {
                case "recovery", "warmup", "nurture", "cool", "cooldown" -> RECOVERY;
                case "conservative", "safe", "slow" -> CONSERVATIVE;
                case "fast", "sprint", "turbo" -> FAST;
                default -> BALANCED;
            };
        }
    }

    public static DeliverySafetyGuard fromPreset(String presetCode, Integer maxPerRunOverride) {
        PacePreset preset = PacePreset.parse(presetCode);
        int runCap = (maxPerRunOverride != null && maxPerRunOverride > 0)
                ? Math.min(preset.maxPerRun, maxPerRunOverride)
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
    public int getMaxCardClicksPerRun() { return maxCardClicksPerRun; }
    public int getMaxCardClicksPerHour() { return maxCardClicksPerHour; }
    public int getMaxCardsPerKeyword() { return maxCardsPerKeyword; }
    public int getMaxSessionMinutes() { return maxSessionMinutes; }
    public boolean shouldSuppressFirstImgResume() { return preset.suppressFirstImgResume; }
    public PacePreset getPreset() { return preset; }

    public DeliverySafetyGuard withExternalCardClickTracker(
            java.util.function.IntSupplier hourlyCountSupplier,
            Runnable clickRecorder
    ) {
        this.externalHourlyCardClickSupplier = hourlyCountSupplier;
        this.externalCardClickRecorder = clickRecorder;
        return this;
    }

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
        this(maxPerRun, maxPerHour, minDelaySeconds, maxDelaySeconds, maxConsecutiveErrors, preset, System.currentTimeMillis());
    }

    public DeliverySafetyGuard(
            int maxPerRun,
            int maxPerHour,
            int minDelaySeconds,
            int maxDelaySeconds,
            int maxConsecutiveErrors,
            PacePreset preset,
            long sessionStartMillis
    ) {
        this.maxPerRun = Math.max(1, maxPerRun);
        this.maxPerHour = Math.max(1, maxPerHour);
        this.minDelaySeconds = Math.max(0, minDelaySeconds);
        this.maxDelaySeconds = Math.max(this.minDelaySeconds, maxDelaySeconds);
        this.maxConsecutiveErrors = Math.max(1, maxConsecutiveErrors);
        this.preset = preset != null ? preset : PacePreset.BALANCED;
        this.maxCardClicksPerRun = readIntEnv("GETJOBS_SAFE_MAX_CARDS_PER_RUN", this.preset.maxCardClicksPerRun, 5, 300);
        this.maxCardClicksPerHour = readIntEnv("GETJOBS_SAFE_MAX_CARDS_PER_HOUR", this.preset.maxCardClicksPerHour, 5, 300);
        this.maxCardsPerKeyword = readIntEnv("GETJOBS_SAFE_MAX_CARDS_PER_KEYWORD", this.preset.maxCardsPerKeyword, 5, 200);
        this.maxSessionMinutes = readIntEnv("GETJOBS_SAFE_MAX_SESSION_MIN", this.preset.maxSessionMinutes, 3, 120);
        this.breakTracker = new HumanBehaviorPacer.MicroBreakTracker(this.preset);
        this.sessionStartMillis = sessionStartMillis;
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

    /** 批量提交前也必须逐岗占用剩余名额；查询不消耗额度。 */
    public synchronized int remainingDeliverySlots() {
        if (trippedReason != null) return 0;
        evictExpired(System.currentTimeMillis());
        return Math.max(0, Math.min(maxPerRun - runDeliveries, maxPerHour - hourlyWindow.size()));
    }

    public synchronized CheckResult checkBeforeCardClick() {
        return checkBeforeCardClickAt(System.currentTimeMillis());
    }

    /**
     * 每次准备点击卡片触发详情接口（如 Boss /wapi/zpgeek/job/detail.json）前检查：
     * - 是否已触发人工接管熔断；
     * - 本轮/跨轮滑动 1 小时详情点击数是否达到护号上限；
     * - 单次会话连续运行时长是否已到休整上限。
     */
    public synchronized CheckResult checkBeforeCardClickAt(long nowMillis) {
        if (trippedReason != null) {
            return new CheckResult(Decision.STOP_HUMAN_TAKEOVER, trippedReason);
        }
        long elapsedMs = Math.max(0L, nowMillis - sessionStartMillis);
        if (elapsedMs >= maxSessionMinutes * 60_000L) {
            return new CheckResult(
                    Decision.STOP_SESSION_DURATION_LIMIT,
                    "本轮已连续运行满 " + maxSessionMinutes + " 分钟（" + preset.label + "），自动收尾休整以防长时间高频刷岗触发风控"
            );
        }
        if (runCardClicks >= maxCardClicksPerRun) {
            return new CheckResult(
                    Decision.STOP_CARD_CLICK_LIMIT,
                    "本轮详情卡片浏览已达上限（" + maxCardClicksPerRun + " 次，" + preset.label + "），自动收尾保护账号"
            );
        }
        evictExpiredCardClicks(nowMillis);
        int localHourly = hourlyCardClickWindow.size();
        int externalHourly = 0;
        java.util.function.IntSupplier supplier = this.externalHourlyCardClickSupplier;
        if (supplier != null) {
            try {
                externalHourly = Math.max(0, supplier.getAsInt());
            } catch (RuntimeException error) {
                return new CheckResult(Decision.STOP_CARD_CLICK_LIMIT, "无法读取详情额度，请检查本机存储后重试");
            }
        }
        int effectiveHourly = Math.max(localHourly, externalHourly);
        if (effectiveHourly >= maxCardClicksPerHour) {
            return new CheckResult(
                    Decision.STOP_CARD_CLICK_LIMIT,
                    "本小时岗位详情点击已达护号上限（" + effectiveHourly + "/" + maxCardClicksPerHour + " 次/时），自动休眠避开风控"
            );
        }
        return new CheckResult(Decision.ALLOW, "OK");
    }

    public synchronized void recordCardClick() {
        recordCardClickAt(System.currentTimeMillis());
    }

    public synchronized void recordCardClickAt(long nowMillis) {
        evictExpiredCardClicks(nowMillis);
        hourlyCardClickWindow.addLast(nowMillis);
        runCardClicks++;
        Runnable recorder = this.externalCardClickRecorder;
        if (recorder != null) recorder.run();
    }

    public synchronized void recordCardClickSuccess() {
        consecutiveErrors = 0;
    }

    public synchronized int getRunCardClicks() {
        return runCardClicks;
    }

    public synchronized void recordDeliverySuccess() {
        recordDeliverySuccessAt(System.currentTimeMillis());
    }

    public synchronized void recordDeliverySuccessAt(long nowMillis) {
        recordDeliveryAttemptAt(nowMillis);
        confirmRecordedAttempt();
    }

    synchronized void confirmRecordedAttempt() {
        consecutiveErrors = 0;
    }

    /** 待核实也占用本轮及小时额度，但不算成功，不能清空连续异常。 */
    synchronized void recordDeliveryAttemptAt(long nowMillis) {
        evictExpired(nowMillis);
        hourlyWindow.addLast(nowMillis);
        runDeliveries++;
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
        if (BODY_RISK_PROMPTS.stream().anyMatch(b::contains)) {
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

    /** 关键词切换间自然冷却（右偏态 4-22 秒，养号恢复期与保守档更缓，可随时被停止信号中断）。 */
    public void keywordSwitchCooldown(BooleanSupplier shouldStop) {
        long minMs = switch (preset) {
            case RECOVERY -> 10_000L;
            case CONSERVATIVE -> 6000L;
            case FAST -> 3000L;
            default -> 4500L;
        };
        long maxMs = switch (preset) {
            case RECOVERY -> 22_000L;
            case CONSERVATIVE -> 13000L;
            case FAST -> 6500L;
            default -> 10000L;
        };
        HumanBehaviorPacer.interruptibleSleepMillis(HumanBehaviorPacer.sampleHumanDelayMillis(minMs, maxMs), shouldStop);
    }

    /** 列表翻页间自然冷却（右偏态 2.5-11 秒，可随时被停止信号中断）。 */
    public void pageTurnCooldown(BooleanSupplier shouldStop) {
        long minMs = switch (preset) {
            case RECOVERY -> 5500L;
            case CONSERVATIVE -> 3800L;
            case FAST -> 1800L;
            default -> 2600L;
        };
        long maxMs = switch (preset) {
            case RECOVERY -> 11_000L;
            case CONSERVATIVE -> 8500L;
            case FAST -> 4200L;
            default -> 6500L;
        };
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

    private void evictExpiredCardClicks(long nowMillis) {
        long cutoff = nowMillis - ONE_HOUR_MILLIS;
        while (!hourlyCardClickWindow.isEmpty() && hourlyCardClickWindow.peekFirst() < cutoff) {
            hourlyCardClickWindow.removeFirst();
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
