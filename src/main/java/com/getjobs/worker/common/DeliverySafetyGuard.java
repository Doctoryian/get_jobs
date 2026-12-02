package com.getjobs.worker.common;

import com.getjobs.application.service.NotificationService;
import com.getjobs.application.service.RoleFamilyNormalizer;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;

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

    private final Deque<Long> hourlyWindow = new ArrayDeque<>();
    private int runDeliveries = 0;
    private int consecutiveErrors = 0;
    private volatile String trippedReason;

    public DeliverySafetyGuard() {
        this(
                readIntEnv("GETJOBS_SAFE_MAX_PER_RUN", 30, 1, 200),
                readIntEnv("GETJOBS_SAFE_MAX_PER_HOUR", 20, 1, 120),
                readIntEnv("GETJOBS_SAFE_MIN_DELAY_SEC", 8, 1, 120),
                readIntEnv("GETJOBS_SAFE_MAX_DELAY_SEC", 18, 2, 180),
                readIntEnv("GETJOBS_SAFE_MAX_CONSECUTIVE_ERRORS", 3, 1, 20)
        );
    }

    public DeliverySafetyGuard(int maxPerRun, int maxPerHour, int minDelaySeconds, int maxDelaySeconds, int maxConsecutiveErrors) {
        this.maxPerRun = Math.max(1, maxPerRun);
        this.maxPerHour = Math.max(1, maxPerHour);
        this.minDelaySeconds = Math.max(0, minDelaySeconds);
        this.maxDelaySeconds = Math.max(this.minDelaySeconds, maxDelaySeconds);
        this.maxConsecutiveErrors = Math.max(1, maxConsecutiveErrors);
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
                notificationService.send(null, "[" + platform + " 安全护栏暂停] " + trippedReason);
            } catch (Exception e) {
                log.debug("[安全护栏] 通知发送失败: {}", e.getMessage());
            }
        }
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

    /**
     * 按保守随机间隔等待，每 500ms 检查停止信号，确保用户点击「停止」能立刻响应。
     */
    public void humanPacedWait(BooleanSupplier shouldStop) {
        if (maxDelaySeconds <= 0) return;
        int delaySec = minDelaySeconds == maxDelaySeconds
                ? minDelaySeconds
                : ThreadLocalRandom.current().nextInt(minDelaySeconds, maxDelaySeconds + 1);
        long deadline = System.currentTimeMillis() + delaySec * 1000L;
        while (System.currentTimeMillis() < deadline) {
            if (shouldStop != null && shouldStop.getAsBoolean()) {
                return;
            }
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) return;
            try {
                Thread.sleep(Math.min(500L, remain));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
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
