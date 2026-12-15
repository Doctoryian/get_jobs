package com.getjobs.application.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 账号合规防风控与健康度中枢（v2.4.0）：
 * - 独立零循环依赖 Bean（仅依赖 AppConfigStore 与 NotificationService）；
 * - 负责安全工作时段护栏（默认 08:30-22:30）、跨重启持久化 1 小时滑动投递计数、
 *   AI 异常保守跳过开关（MATCH_AI_FAIL_CLOSED）以及四平台统一人工接管告警状态管理；
 * - 严格合规：遇到滑块/验证码/403/掉登录立即记录告警并穿透勿扰发送人工接管提醒，绝不绕过验证。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountRiskService {

    public static final String KEY_ACTIVE_HOURS_ENABLED = "RISK_ACTIVE_HOURS_ENABLED";
    public static final String KEY_ACTIVE_START = "RISK_ACTIVE_START";
    public static final String KEY_ACTIVE_END = "RISK_ACTIVE_END";
    public static final String KEY_HOURLY_TIMESTAMPS = "RISK_HOURLY_TIMESTAMPS";
    public static final String KEY_HOURLY_CARD_TIMESTAMPS = "RISK_HOURLY_CARD_TIMESTAMPS";
    public static final String KEY_AI_FAIL_CLOSED = "MATCH_AI_FAIL_CLOSED";

    public static final String DEFAULT_ACTIVE_START = "08:30";
    public static final String DEFAULT_ACTIVE_END = "22:30";

    private static final long ONE_HOUR_MILLIS = 60L * 60L * 1000L;
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AppConfigStore configService;
    private final NotificationService notificationService;

    private final Object hourlyLock = new Object();
    private final AtomicLong alertSeq = new AtomicLong(0);
    private volatile long activeAlertId = 0L;
    private volatile String activeAlertPlatform = "";
    private volatile String activeAlertReason = "";
    private volatile String activeAlertAt = "";

    public boolean isActiveHoursEnabled() {
        return !"false".equalsIgnoreCase(getConfigOrDefault(KEY_ACTIVE_HOURS_ENABLED, "true"));
    }

    public String getActiveStart() {
        return normalizeHhmm(getConfigOrDefault(KEY_ACTIVE_START, DEFAULT_ACTIVE_START), DEFAULT_ACTIVE_START);
    }

    public String getActiveEnd() {
        return normalizeHhmm(getConfigOrDefault(KEY_ACTIVE_END, DEFAULT_ACTIVE_END), DEFAULT_ACTIVE_END);
    }

    /** 默认开启 AI 异常保守跳过：AI 超时/故障时宁可跳过，绝不盲目放行误投。 */
    public boolean isAiFailClosed() {
        return !"false".equalsIgnoreCase(getConfigOrDefault(KEY_AI_FAIL_CLOSED, "true"));
    }

    public boolean isWithinActiveHoursNow() {
        return isWithinActiveHours(LocalTime.now(), isActiveHoursEnabled(), getActiveStart(), getActiveEnd());
    }

    public static boolean isWithinActiveHours(LocalTime now, boolean enabled, String startRaw, String endRaw) {
        if (!enabled || now == null) return true;
        LocalTime start = parseLocalTimeOrDefault(startRaw, LocalTime.of(8, 30));
        LocalTime end = parseLocalTimeOrDefault(endRaw, LocalTime.of(22, 30));
        if (start.equals(end)) return true;
        if (start.isBefore(end)) {
            return !now.isBefore(start) && !now.isAfter(end);
        }
        return !now.isBefore(start) || !now.isAfter(end);
    }

    /** 记录一次成功投递（跨重启持久化 1 小时滑动窗口）。 */
    public int recordHourlyDelivery() {
        return recordHourlyDeliveryAt(System.currentTimeMillis());
    }

    public int recordHourlyDeliveryAt(long nowMillis) {
        synchronized (hourlyLock) {
            List<Long> valid = loadValidTimestamps(KEY_HOURLY_TIMESTAMPS, nowMillis);
            valid.add(nowMillis);
            persistTimestamps(KEY_HOURLY_TIMESTAMPS, valid);
            return valid.size();
        }
    }

    public int getHourlyDeliveredCount() {
        return getHourlyDeliveredCountAt(System.currentTimeMillis());
    }

    public int getHourlyDeliveredCountAt(long nowMillis) {
        synchronized (hourlyLock) {
            List<Long> valid = loadValidTimestamps(KEY_HOURLY_TIMESTAMPS, nowMillis);
            return valid.size();
        }
    }

    /** 记录一次岗位详情卡片点击（跨抓岗/投递会话与重启持久化 1 小时滑动窗口，防止短时连点刷爆详情接口）。 */
    public int recordHourlyCardClick() {
        return recordHourlyCardClickAt(System.currentTimeMillis());
    }

    public int recordHourlyCardClickAt(long nowMillis) {
        synchronized (hourlyLock) {
            List<Long> valid = loadValidTimestamps(KEY_HOURLY_CARD_TIMESTAMPS, nowMillis);
            valid.add(nowMillis);
            persistTimestamps(KEY_HOURLY_CARD_TIMESTAMPS, valid);
            return valid.size();
        }
    }

    public int getHourlyCardClickCount() {
        return getHourlyCardClickCountAt(System.currentTimeMillis());
    }

    public int getHourlyCardClickCountAt(long nowMillis) {
        synchronized (hourlyLock) {
            List<Long> valid = loadValidTimestamps(KEY_HOURLY_CARD_TIMESTAMPS, nowMillis);
            return valid.size();
        }
    }

    /** 触发四平台统一人工接管告警（桌面自动弹窗 + 穿透勿扰推送微信/飞书）。 */
    public synchronized long raiseHumanTakeoverAlert(String platform, String reason) {
        String safePlatform = (platform == null || platform.isBlank()) ? "招聘平台" : platform.trim();
        String safeReason = (reason == null || reason.isBlank())
                ? "检测到安全验证或访问限流，请在本地浏览器手动处理后点击解除暂停"
                : reason.trim();
        // 避免同一平台同一原因在短时间内重复轰炸
        if (activeAlertId > 0 && safePlatform.equals(activeAlertPlatform) && safeReason.equals(activeAlertReason)) {
            return activeAlertId;
        }
        long id = alertSeq.incrementAndGet();
        activeAlertId = id;
        activeAlertPlatform = safePlatform;
        activeAlertReason = safeReason;
        activeAlertAt = LocalDateTime.now().format(TS_FMT);
        log.warn("[风控护航][告警#{}][{}] {}", id, safePlatform, safeReason);

        if (notificationService != null) {
            try {
                String msg = String.format(
                        "[GetJob 需人工接管 · %s] %s\n时间：%s\n请在本机受控浏览器中手动完成验证或重新登录后，在工作台/桌面端点击「已手动处理」。系统绝不会自动绕过验证码。",
                        safePlatform, safeReason, activeAlertAt
                );
                notificationService.broadcastUrgent(msg);
            } catch (Exception e) {
                log.debug("[风控护航] 发送人工接管紧急告警失败: {}", e.getMessage());
            }
        }
        return id;
    }

    /** 用户在浏览器手动完成验证或登录恢复后，解除当前告警状态。 */
    public synchronized boolean acknowledgeAlert() {
        boolean had = activeAlertId > 0;
        activeAlertId = 0L;
        activeAlertPlatform = "";
        activeAlertReason = "";
        activeAlertAt = "";
        if (had) {
            log.info("[风控护航] 用户已确认手动处理，告警状态已解除");
        }
        return had;
    }

    public boolean hasActiveAlert() {
        return activeAlertId > 0;
    }

    public long getActiveAlertId() {
        return activeAlertId;
    }

    public String getActiveAlertPlatform() {
        return activeAlertPlatform;
    }

    public String getActiveAlertReason() {
        return activeAlertReason;
    }

    public String getActiveAlertAt() {
        return activeAlertAt;
    }

    public void updateConfig(Boolean activeHoursEnabled, String activeStart, String activeEnd, Boolean aiFailClosed) {
        if (activeHoursEnabled != null) {
            configService.updateConfig(KEY_ACTIVE_HOURS_ENABLED, String.valueOf(activeHoursEnabled));
        }
        if (activeStart != null && !activeStart.isBlank()) {
            configService.updateConfig(KEY_ACTIVE_START, validateHhmm(activeStart, "安全时段开始时间格式须为 HH:mm（如 08:30）"));
        }
        if (activeEnd != null && !activeEnd.isBlank()) {
            configService.updateConfig(KEY_ACTIVE_END, validateHhmm(activeEnd, "安全时段结束时间格式须为 HH:mm（如 22:30）"));
        }
        if (aiFailClosed != null) {
            configService.updateConfig(KEY_AI_FAIL_CLOSED, String.valueOf(aiFailClosed));
        }
    }

    public Map<String, Object> buildStatusSnapshot(
            int todayDelivered,
            int dailyLimit,
            int hourlyLimit,
            int pendingHighScoreCount,
            String pacePreset
    ) {
        boolean activeHoursEnabled = isActiveHoursEnabled();
        String activeStart = getActiveStart();
        String activeEnd = getActiveEnd();
        boolean withinActiveHours = isWithinActiveHoursNow();
        long now = System.currentTimeMillis();
        List<Long> deliveries;
        List<Long> cards;
        synchronized (hourlyLock) {
            deliveries = loadValidTimestamps(KEY_HOURLY_TIMESTAMPS, now);
            cards = loadValidTimestamps(KEY_HOURLY_CARD_TIMESTAMPS, now);
        }
        int hourlyCount = deliveries.size();
        int hourlyCardClicks = cards.size();
        com.getjobs.worker.common.DeliverySafetyGuard.PacePreset preset =
                com.getjobs.worker.common.DeliverySafetyGuard.PacePreset.parse(pacePreset);
        int safeHourlyLimit = Math.max(1, hourlyLimit);
        var guard = com.getjobs.worker.common.DeliverySafetyGuard.fromPreset(preset.code, null);
        int safeHourlyCardClickLimit = guard.getMaxCardClicksPerHour();
        int safeDailyLimit = Math.max(1, dailyLimit);
        boolean hasAlert = hasActiveAlert();

        String healthLevel;
        String healthLabel;
        String healthSummary;
        if (hasAlert) {
            healthLevel = "alert";
            healthLabel = "需人工接管";
            healthSummary = activeAlertPlatform + "：" + activeAlertReason;
        } else if (hourlyCount >= safeHourlyLimit || todayDelivered >= safeDailyLimit || hourlyCardClicks >= safeHourlyCardClickLimit) {
            healthLevel = "caution";
            healthLabel = "额度已满";
            healthSummary = hourlyCardClicks >= safeHourlyCardClickLimit
                    ? "最近一小时详情额度已用完（" + hourlyCardClicks + "/" + safeHourlyCardClickLimit + "），暂停打开新详情"
                    : (hourlyCount >= safeHourlyLimit
                    ? "本小时保守额度已用满（" + hourlyCount + "/" + safeHourlyLimit + "），建议稍作休整"
                    : "今日定量额度已用满（" + todayDelivered + "/" + safeDailyLimit + "），明日自动重置");
        } else if (!withinActiveHours) {
            healthLevel = "caution";
            healthLabel = "非活跃时段";
            healthSummary = "当前不在安全工作时段（" + activeStart + "–" + activeEnd + "），定时任务将自动避让";
        } else if (hourlyCount * 100 >= safeHourlyLimit * 75 || todayDelivered * 100 >= safeDailyLimit * 80 || hourlyCardClicks * 100 >= safeHourlyCardClickLimit * 80) {
            healthLevel = "caution";
            healthLabel = "节流提醒";
            healthSummary = "本小时浏览/投递额度已接近上限，系统正按保守节奏护号";
        } else {
            healthLevel = "healthy";
            healthLabel = "风控健康";
            healthSummary = "安全时段内 · 配额充足 · 卡片预过滤与异常熔断护栏运行中";
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("healthLevel", healthLevel);
        out.put("healthLabel", healthLabel);
        out.put("healthSummary", healthSummary);
        out.put("activeHoursEnabled", activeHoursEnabled);
        out.put("activeStart", activeStart);
        out.put("activeEnd", activeEnd);
        out.put("withinActiveHours", withinActiveHours);
        out.put("hourlyCount", hourlyCount);
        out.put("hourlyLimit", safeHourlyLimit);
        out.put("hourlyCardClicks", hourlyCardClicks);
        out.put("hourlyCardClickLimit", safeHourlyCardClickLimit);
        out.put("remainingCardClicks", Math.max(0, safeHourlyCardClickLimit - hourlyCardClicks));
        out.put("cardRetryAt", nextSlot(cards, safeHourlyCardClickLimit));
        out.put("remainingDeliveries", Math.max(0, Math.min(safeDailyLimit - todayDelivered, safeHourlyLimit - hourlyCount)));
        long midnight = java.time.LocalDate.now().plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault())
                .toInstant().toEpochMilli();
        out.put("deliveryRetryAt", Math.max(todayDelivered >= safeDailyLimit ? midnight : 0L,
                nextSlot(deliveries, safeHourlyLimit)));
        out.put("maxSessionMinutes", guard.getMaxSessionMinutes());
        out.put("maxCardsPerKeyword", guard.getMaxCardsPerKeyword());
        out.put("maxCardClicksPerRun", guard.getMaxCardClicksPerRun());
        out.put("maxDeliveriesPerRun", guard.getMaxPerRun());
        out.put("todayDelivered", Math.max(0, todayDelivered));
        out.put("dailyLimit", safeDailyLimit);
        out.put("pendingHighScoreCount", Math.max(0, pendingHighScoreCount));
        out.put("pacePreset", preset.code);
        out.put("paceLabel", preset.label);
        out.put("aiFailClosed", isAiFailClosed());
        out.put("activeAlert", hasAlert);
        out.put("alertId", activeAlertId);
        out.put("alertPlatform", activeAlertPlatform);
        out.put("alertReason", activeAlertReason);
        out.put("alertAt", activeAlertAt);
        return out;
    }

    private static long nextSlot(List<Long> events, int limit) {
        if (events.size() < limit) return 0L;
        events.sort(Long::compare);
        // 时间窗含起点。即使刚切换到更低的限额，也要等到足够多的旧事件过期。
        return events.get(events.size() - limit) + ONE_HOUR_MILLIS + 1;
    }

    private List<Long> loadValidTimestamps(String configKey, long nowMillis) {
        String raw = getConfigOrDefault(configKey, "");
        List<Long> valid = new ArrayList<>();
        if (raw.isEmpty()) return valid;
        long cutoff = nowMillis - ONE_HOUR_MILLIS;
        for (String part : raw.split(",")) {
            String t = part.trim();
            if (t.isEmpty()) continue;
            try {
                long ts = Long.parseLong(t);
                if (ts >= cutoff && ts <= nowMillis + 60_000L) {
                    valid.add(ts);
                }
            } catch (NumberFormatException ignored) {}
        }
        return valid;
    }

    private void persistTimestamps(String configKey, List<Long> timestamps) {
        String joined = timestamps.stream().map(String::valueOf).reduce((a, b) -> a + "," + b).orElse("");
        if (!configService.updateConfig(configKey, joined)) {
            throw new IllegalStateException("本机操作额度未能保存，请先核实操作记录");
        }
    }

    private String getConfigOrDefault(String key, String fallback) {
        String v = configService.getConfigValue(key);
        return (v == null || v.isBlank()) ? fallback : v.trim();
    }

    private static String normalizeHhmm(String raw, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        String t = raw.trim();
        if (!t.matches("^([01]?\\d|2[0-3]):[0-5]\\d$")) return fallback;
        String[] parts = t.split(":");
        return String.format("%02d:%02d", Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
    }

    private static String validateHhmm(String raw, String errorMessage) {
        String t = raw == null ? "" : raw.trim();
        if (!t.matches("^([01]?\\d|2[0-3]):[0-5]\\d$")) {
            throw new IllegalArgumentException(errorMessage);
        }
        String[] parts = t.split(":");
        return String.format("%02d:%02d", Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
    }

    private static LocalTime parseLocalTimeOrDefault(String raw, LocalTime fallback) {
        try {
            String norm = normalizeHhmm(raw, "");
            if (norm.isEmpty()) return fallback;
            String[] parts = norm.split(":");
            return LocalTime.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
        } catch (Exception ignored) {
            return fallback;
        }
    }
}
