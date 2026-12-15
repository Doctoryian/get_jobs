package com.getjobs.application.service;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.worker.common.HumanBehaviorPacer;
import com.getjobs.worker.dto.JobProgressMessage;
import com.getjobs.worker.manager.PlaywrightManager;
import com.getjobs.worker.service.BossJobService;
import com.getjobs.worker.service.Job51JobService;
import com.getjobs.worker.service.JobPlatformService;
import com.getjobs.worker.service.JobStartGate;
import com.getjobs.worker.service.LiepinJobService;
import com.getjobs.worker.service.ZhilianJobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * 每日定时定量自动化投递 / 四平台统一抓岗打分队列调度器（v2.3.0）：
 * - 支持全 4 平台（BOSS / 猎聘 / 51job / 智联）串行抓岗打分（scan）与定量自动投递（deliver）；
 * - 支持桌面端与网页端一键「全平台队列巡航」与跨平台批量勾选定向投递；
 * - 与手动投递共用 ResumeMatchService 单点每日额度记账，绝不重复累加或超额；
 * - 按通知配置推送本轮变化和候选池累计数字，岗位详情留在本机。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScheduledDeliveryService {

    public static final String KEY_ENABLED = "SCHEDULE_ENABLED";
    public static final String KEY_TIMES = "SCHEDULE_TIMES";
    public static final String KEY_WEEKDAYS_ONLY = "SCHEDULE_WEEKDAYS_ONLY";
    public static final String KEY_PLATFORMS = "SCHEDULE_PLATFORMS";
    public static final String KEY_DAILY_LIMIT = "SCHEDULE_DAILY_LIMIT";
    public static final String KEY_MODE = "SCHEDULE_MODE";
    public static final String KEY_TODAY_DATE = ResumeMatchService.KEY_TODAY_DATE;
    public static final String KEY_TODAY_COUNT = ResumeMatchService.KEY_TODAY_COUNT;
    public static final String KEY_LAST_SLOT = "SCHEDULE_LAST_SLOT";
    public static final String KEY_LAST_RUN_AT = "SCHEDULE_LAST_RUN_AT";
    public static final String KEY_LAST_SUMMARY = "SCHEDULE_LAST_SUMMARY";

    private static final DateTimeFormatter SLOT_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final List<String> ORDERED_PLATFORMS = List.of("boss", "liepin", "51job", "zhilian");
    private static final Set<String> VALID_PLATFORMS = Set.of("boss", "liepin", "51job", "zhilian");

    public record ScheduleConfig(
            boolean enabled,
            List<String> times,
            boolean weekdaysOnly,
            List<String> platforms,
            int dailyLimit,
            String mode
    ) {}

    private final ConfigService configService;
    private final ResumeMatchService resumeMatchService;
    private final NotificationService notificationService;
    private final AccountRiskService accountRiskService;
    private final PlaywrightManager playwrightManager;
    private final BossJobService bossJobService;
    private final LiepinJobService liepinJobService;
    private final Job51JobService job51JobService;
    private final ZhilianJobService zhilianJobService;
    private final JobStartGate jobStartGate;

    private volatile QueueRun activeQueue;
    private record LastRun(String time, String summary) {}
    private volatile LastRun unsavedRun;

    // 停止信号随本批传到平台线程；下一批启动不能重置上一批的信号。
    private static final class QueueRun {
        volatile String label;
        volatile boolean stopped;
        boolean started;

        QueueRun(String label) {
            this.label = label;
        }
    }

    static int dailyLimit(ConfigService config) {
        return clampInt(parseInt(config.getConfigValue(KEY_DAILY_LIMIT), 15), 1, 80);
    }

    public ScheduleConfig loadConfig() {
        boolean enabled = "true".equalsIgnoreCase(defaultStr(configService.getConfigValue(KEY_ENABLED), "false"));
        List<String> times = parseTimes(defaultStr(configService.getConfigValue(KEY_TIMES), "09:30"));
        if (times.isEmpty()) times = List.of("09:30");
        boolean weekdaysOnly = !"false".equalsIgnoreCase(defaultStr(configService.getConfigValue(KEY_WEEKDAYS_ONLY), "true"));
        List<String> platforms = parsePlatforms(defaultStr(configService.getConfigValue(KEY_PLATFORMS), "boss,liepin,51job,zhilian"));
        if (platforms.isEmpty()) platforms = List.of("boss");
        int dailyLimit = dailyLimit(configService);
        String rawMode = defaultStr(configService.getConfigValue(KEY_MODE), "scan").trim().toLowerCase(Locale.ROOT);
        String mode = "deliver".equals(rawMode) ? "deliver" : "scan";
        return new ScheduleConfig(enabled, times, weekdaysOnly, platforms, dailyLimit, mode);
    }

    public Map<String, Object> getStatusMap() {
        ScheduleConfig cfg = loadConfig();
        String today = LocalDate.now().toString();
        int todayCount = resumeMatchService.getTodayDeliveredCount(today);
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("enabled", cfg.enabled());
        map.put("times", cfg.times());
        map.put("timesText", String.join(", ", cfg.times()));
        map.put("weekdaysOnly", cfg.weekdaysOnly());
        map.put("platforms", cfg.platforms());
        map.put("dailyLimit", cfg.dailyLimit());
        map.put("mode", cfg.mode());
        map.put("todayDate", today);
        map.put("todayDeliveredCount", todayCount);
        map.put("remainingToday", Math.max(0, cfg.dailyLimit() - todayCount));
        String label = getActiveQueueLabel();
        map.put("running", !label.isEmpty());
        map.put("activeQueueLabel", label);
        LastRun fallback = unsavedRun;
        map.put("lastRunAt", fallback != null ? fallback.time() : defaultStr(configService.getConfigValue(KEY_LAST_RUN_AT), ""));
        map.put("lastSummary", fallback != null ? fallback.summary() : defaultStr(configService.getConfigValue(KEY_LAST_SUMMARY), ""));
        return map;
    }

    public boolean isQueueRunning() {
        return activeQueue != null;
    }

    public String getActiveQueueLabel() {
        QueueRun run = activeQueue;
        return run == null ? "" : run.label;
    }

    public synchronized void stopQueueAndWorkers() {
        QueueRun run = activeQueue;
        if (run != null) run.stopped = true;
        if (bossJobService.isRunning()) bossJobService.stopDelivery();
        if (liepinJobService.isRunning()) liepinJobService.stopDelivery();
        if (job51JobService.isRunning()) job51JobService.stopDelivery();
        if (zhilianJobService.isRunning()) zhilianJobService.stopDelivery();
    }

    public synchronized boolean prepareForUninstall() {
        return jobStartGate.closeIfIdle(() -> isQueueRunning() || anyWorkerRunning());
    }

    private synchronized QueueRun reserveQueue(String label) {
        if (jobStartGate.isClosed() || isQueueRunning() || anyWorkerRunning()) return null;
        activeQueue = new QueueRun(label);
        return activeQueue;
    }

    private void dispatchReserved(QueueRun run, Consumer<String> statusListener, Runnable task) {
        try {
            CompletableFuture.runAsync(() -> {
                try {
                    if (run.stopped) {
                        saveLastRun(LocalDateTime.now().format(TS_FMT), run.label + "：已在启动前停止");
                        return;
                    }
                    CandidateRadar.run(resumeMatchService, () -> {
                        run.started = true;
                        task.run();
                    });
                } catch (RuntimeException failure) {
                    // 队列受理后才创建轮次。这里不能让异步失败静默保留上一轮的成功提示。
                    String message = run.started ? "队列异常中断，请先核实原平台记录，勿重复操作。"
                            : "未启动：本机观察轮次创建失败，请检查数据目录和磁盘空间。未执行平台操作。";
                    log.error("[调度队列] {} ({})", message, failure.getClass().getSimpleName());
                    saveLastRun(LocalDateTime.now().format(TS_FMT), message);
                    if (statusListener != null) {
                        try {
                            statusListener.accept(message);
                        } catch (RuntimeException callbackFailure) {
                            log.warn("[调度队列] 未能更新窗口状态：{}", callbackFailure.getClass().getSimpleName());
                        }
                    }
                } finally {
                    activeQueue = null;
                }
            });
        } catch (RuntimeException | Error failure) {
            activeQueue = null;
            throw failure;
        }
    }

    public Map<String, Object> updateSchedule(
            Boolean enabled,
            String timesText,
            Boolean weekdaysOnly,
            List<String> platforms,
            Integer dailyLimit,
            String mode
    ) {
        if (enabled != null) {
            configService.updateConfig(KEY_ENABLED, String.valueOf(enabled));
        }
        if (timesText != null) {
            List<String> parsed = parseTimes(timesText);
            if (parsed.isEmpty()) {
                throw new IllegalArgumentException("请输入至少一个有效时间点（HH:mm，如 09:30 或 09:30, 14:30）");
            }
            configService.updateConfig(KEY_TIMES, String.join(",", parsed));
        }
        if (weekdaysOnly != null) {
            configService.updateConfig(KEY_WEEKDAYS_ONLY, String.valueOf(weekdaysOnly));
        }
        if (platforms != null) {
            List<String> clean = parsePlatforms(String.join(",", platforms));
            if (clean.isEmpty()) {
                throw new IllegalArgumentException("请至少选择一个平台");
            }
            configService.updateConfig(KEY_PLATFORMS, String.join(",", clean));
        }
        if (dailyLimit != null) {
            configService.updateConfig(KEY_DAILY_LIMIT, String.valueOf(clampInt(dailyLimit, 1, 80)));
        }
        if (mode != null && !mode.isBlank()) {
            String m = "deliver".equalsIgnoreCase(mode.trim()) ? "deliver" : "scan";
            configService.updateConfig(KEY_MODE, m);
        }
        return getStatusMap();
    }

    /** 每 30 秒检查一次定时触发槽位（叠加每日 0–12 分钟去规律随机起跑偏移，同一槽位绝不重复触发，并遵守安全时段与告警护栏）。 */
    @Scheduled(fixedDelay = 30_000L, initialDelay = 30_000L)
    public void pollSchedule() {
        ScheduleConfig cfg = loadConfig();
        LocalDateTime now = LocalDateTime.now();
        String lastSlot = defaultStr(configService.getConfigValue(KEY_LAST_SLOT), "");
        String matchedSlotKey = resolveTriggeredSlotWithJitter(now, cfg, lastSlot);
        if (matchedSlotKey == null) {
            return;
        }
        configService.updateConfig(KEY_LAST_SLOT, matchedSlotKey);
        if (accountRiskService != null && accountRiskService.hasActiveAlert()) {
            log.warn("[定时任务] 存在未解除的人工接管风控告警（{}），自动跳过本次计划 {}", accountRiskService.getActiveAlertPlatform(), matchedSlotKey);
            return;
        }
        if (accountRiskService != null && !accountRiskService.isWithinActiveHoursNow()) {
            log.info("[定时任务] 当前不在安全工作时段（{}-{}），为保护账号安全自动避让本次计划 {}",
                    accountRiskService.getActiveStart(), accountRiskService.getActiveEnd(), matchedSlotKey);
            return;
        }
        log.info("[定时任务] 命中去规律随机偏移时间点 {} (当前 {}, mode={}, limit={}, platforms={})",
                matchedSlotKey, now.format(SLOT_FMT), cfg.mode(), cfg.dailyLimit(), cfg.platforms());
        if (!startQueueRun(cfg.mode(), cfg.platforms(), cfg.dailyLimit(), 20, "定时触发(" + now.format(SLOT_FMT) + ")", null)) {
            log.info("[定时任务] 已有任务在运行，跳过本次计划 {}", matchedSlotKey);
        }
    }

    /** 手动立即按当前定时定量规则执行一次。 */
    public boolean triggerNow() {
        ScheduleConfig cfg = loadConfig();
        return startQueueRun(cfg.mode(), cfg.platforms(), cfg.dailyLimit(), 20, "手动立即触发", null);
    }

    /** 一键全平台队列巡航（支持只抓岗打分 scan 或定量投递 deliver）。 */
    public boolean startQueueRun(
            String mode,
            List<String> requestedPlatforms,
            Integer dailyLimitOverride,
            Integer scanMaxPerKeyword,
            String triggerLabel,
            Consumer<String> statusListener
    ) {
        String safeMode = "deliver".equalsIgnoreCase(mode) ? "deliver" : "scan";
        // 只有明确调用默认队列时才用全平台。不能把指定范围的拼写错误扩大为全平台任务。
        List<String> targets = requestedPlatforms == null ? ORDERED_PLATFORMS : requestedPlatforms.stream()
                .map(p -> p == null ? "" : p.trim().toLowerCase(Locale.ROOT)).distinct().toList();
        if (targets.isEmpty() || !VALID_PLATFORMS.containsAll(targets)) {
            throw new IllegalArgumentException("请选择有效的招聘平台");
        }
        int limit = (dailyLimitOverride != null && dailyLimitOverride > 0)
                ? clampInt(dailyLimitOverride, 1, 80)
                : loadConfig().dailyLimit();
        int scanCap = (scanMaxPerKeyword != null && scanMaxPerKeyword > 0)
                ? clampInt(scanMaxPerKeyword, 5, 50)
                : 20;
        String label = (triggerLabel == null || triggerLabel.isBlank())
                ? ("scan".equals(safeMode) ? "全平台抓岗打分" : "全平台定量投递")
                : triggerLabel;
        QueueRun run = reserveQueue(label);
        if (run == null) return false;
        dispatchReserved(run, statusListener, () -> executeQueueRun(run, safeMode, targets, limit, scanCap, label, statusListener));
        return true;
    }

    /** 跨平台批量勾选定向投递：自动按平台分组串行投递，杜绝单线程浏览器冲突。 */
    public Map<String, Object> startSelectedBatchDelivery(DeliverySelection selection, Consumer<String> statusListener) {
        QueueRun run = reserveQueue("定向投递：核对所选岗位");
        if (run == null) {
            throw new IllegalStateException("当前已有投递或抓岗任务在运行，请先停止或等待完成");
        }
        Map<String, List<JobMatchCandidateEntity>> grouped;
        try {
            grouped = prepareSelection(selection);
        } catch (RuntimeException | Error failure) {
            activeQueue = null;
            throw failure;
        }
        int accepted = grouped.values().stream().mapToInt(List::size).sum();
        dispatchReserved(run, statusListener, () -> executeSelectedBatch(run, selection, grouped, statusListener));
        return Map.of("accepted", accepted, "skipped", 0,
                "platforms", List.copyOf(grouped.keySet()));
    }

    private Map<String, List<JobMatchCandidateEntity>> prepareSelection(DeliverySelection selection) {
        Map<String, List<JobMatchCandidateEntity>> grouped = new LinkedHashMap<>();
        for (var row : selection.resolve(resumeMatchService, null)) {
            grouped.computeIfAbsent(row.getPlatform(), k -> new ArrayList<>()).add(row);
        }
        if (grouped.containsKey("boss")) {
            String blocked = bossJobService.startBlock(false);
            if (blocked != null) throw new IllegalStateException("BOSS：" + blocked + "。本批未启动，可取消勾选 BOSS 后重试");
        }
        return grouped;
    }

    private JobPlatformService worker(String platform) {
        return switch (platform) {
            case "boss" -> bossJobService;
            case "liepin" -> liepinJobService;
            case "51job" -> job51JobService;
            case "zhilian" -> zhilianJobService;
            default -> throw new IllegalArgumentException("未知招聘平台");
        };
    }

    private void executeSelectedBatch(QueueRun run, DeliverySelection selection,
                                      Map<String, List<JobMatchCandidateEntity>> grouped, Consumer<String> statusListener) {
        String startedAt = LocalDateTime.now().format(TS_FMT);
        List<String> notes = new ArrayList<>();
        int totalSent = 0;
        // 运行结果需要暂停后续平台，但不能回写为用户对当前执行器发出的停止信号。
        boolean paused = false;
        try {
            // 入队到获得执行权之间，任一岗位失效都不能让剩余岗位自动开始。
            if (!run.stopped) selection.resolve(resumeMatchService, null);
            Consumer<JobProgressMessage> logCb = pm -> {
                log.info("[跨平台定向投递][{}] {}", pm.getPlatform(), pm.getMessage());
                if (statusListener != null) {
                    statusListener.accept("[" + ResumeMatchService.platformLabel(pm.getPlatform()) + "] " + pm.getMessage());
                }
            };
            int idx = 0;
            int totalPlatforms = grouped.size();
            for (Map.Entry<String, List<JobMatchCandidateEntity>> entry : grouped.entrySet()) {
                if (run.stopped) {
                    notes.add("用户已手动中止后续平台");
                    break;
                }
                idx++;
                String p = entry.getKey();
                List<JobMatchCandidateEntity> batch = entry.getValue();
                String pName = ResumeMatchService.platformLabel(p);
                run.label = String.format("定向投递 %d/%d：%s（%d个）", idx, totalPlatforms, pName, batch.size());
                if (!playwrightManager.isLoggedIn(p)) {
                    notes.add(pName + "未登录，已暂停后续操作");
                    paused = true;
                    break;
                }
                if (run.stopped) {
                    notes.add("用户已手动中止后续平台");
                    break;
                }
                var previous = "boss".equals(p) ? bossJobService.lastRun() : null;
                int sent = worker(p).executeSelectedDelivery(batch, logCb, () -> run.stopped);
                totalSent += sent;
                var report = "boss".equals(p) ? bossJobService.lastRun() : null;
                boolean fresh = report != null && report != previous;
                notes.add(pName + ":" + (fresh ? report.brief() : "操作" + sent + "/" + batch.size()));
                // 最后一条文字已点击时，附件仍可能因材料变化而暂停。
                if (sent < batch.size() || (fresh && report.stopReason() != null)) {
                    notes.add(run.stopped ? "用户已手动中止后续平台" : "已暂停后续平台，请重新核对");
                    paused = true;
                    break;
                }
            }
            String summary = String.format("跨平台定向任务%s：已操作 %d 个岗位（%s）。请在原平台核实投递结果。",
                    run.stopped || paused ? "已停止" : "结束", totalSent, String.join("；", notes));
            saveLastRun(startedAt, summary);
            if (statusListener != null) statusListener.accept(summary);
            sendNotificationSafe("[GetJob 定向投递] " + summary);
        } catch (org.springframework.dao.OptimisticLockingFailureException stale) {
            String message = "排队期间岗位、门槛或材料已变化，本批已暂停，请重新核对。";
            saveLastRun(startedAt, message);
            if (statusListener != null) statusListener.accept(message);
        } catch (Exception e) {
            String err = "跨平台定向投递异常，请先核实平台操作记录。";
            saveLastRun(startedAt, err);
            log.error("[跨平台定向投递] 异常：{}", e.getClass().getSimpleName());
        }
    }

    public boolean anyWorkerRunning() {
        return bossJobService.isRunning()
                || liepinJobService.isRunning()
                || job51JobService.isRunning()
                || zhilianJobService.isRunning();
    }

    public static boolean shouldTriggerAt(LocalDateTime now, ScheduleConfig cfg, String lastTriggeredSlot) {
        if (now == null || cfg == null || !cfg.enabled()) {
            return false;
        }
        if (cfg.weekdaysOnly()) {
            DayOfWeek dow = now.getDayOfWeek();
            if (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) {
                return false;
            }
        }
        String hhmm = String.format("%02d:%02d", now.getHour(), now.getMinute());
        if (!cfg.times().contains(hhmm)) {
            return false;
        }
        String currentSlot = now.format(SLOT_FMT);
        return !currentSlot.equals(lastTriggeredSlot);
    }

    /**
     * 基于「日期 + 计划槽位」生成确定性每日 0–12 分钟起跑随机偏移：
     * 避免每天精确到 09:30:00 准秒机械运行，同时确保同一天同一槽位只触发一次。
     */
    public static int computeDailyJitterMinutes(LocalDate date, String hhmm) {
        if (date == null || hhmm == null) return 0;
        long seed = date.toEpochDay() * 131L + hhmm.hashCode() * 31L;
        // 轻量可复现混合哈希（0..12 分钟）
        long x = seed ^ (seed >>> 16);
        x *= 0x45d9f3bL;
        x = x ^ (x >>> 16);
        return (int) Math.floorMod(x, 13L);
    }

    /**
     * 检查当前时刻是否命中任一配置时间点的「今日随机偏移分钟」，命中返回槽位去重键（yyyy-MM-dd HH:mm），否则返回 null。
     */
    public static String resolveTriggeredSlotWithJitter(LocalDateTime now, ScheduleConfig cfg, String lastTriggeredSlot) {
        if (now == null || cfg == null || !cfg.enabled()) {
            return null;
        }
        if (cfg.weekdaysOnly()) {
            DayOfWeek dow = now.getDayOfWeek();
            if (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) {
                return null;
            }
        }
        LocalDate today = now.toLocalDate();
        int nowMin = now.getHour() * 60 + now.getMinute();
        for (String hhmm : cfg.times()) {
            String[] hm = hhmm.split(":");
            int baseMin = Integer.parseInt(hm[0]) * 60 + Integer.parseInt(hm[1]);
            int jitter = computeDailyJitterMinutes(today, hhmm);
            int targetMin = Math.min(23 * 60 + 59, baseMin + jitter);
            if (nowMin == targetMin) {
                String slotKey = today + " " + hhmm;
                if (!slotKey.equals(lastTriggeredSlot)) {
                    return slotKey;
                }
            }
        }
        return null;
    }

    private String outcome(String platform, com.getjobs.worker.boss.Boss.RunReport previous, String fallback) {
        if (!"boss".equals(platform)) return fallback;
        var report = bossJobService.lastRun();
        return report == null || report == previous ? fallback : report.brief();
    }

    private void executeQueueRun(
            QueueRun run,
            String mode,
            List<String> platforms,
            int dailyLimit,
            int scanMaxPerKeyword,
            String triggerLabel,
            Consumer<String> statusListener
    ) {
        String today = LocalDate.now().toString();
        String startedAt = LocalDateTime.now().format(TS_FMT);
        int totalRunDelivered = 0;
        int totalRunScannedMatches = 0;
        List<String> notes = new ArrayList<>();

        try {
            int alreadyToday = resumeMatchService.getTodayDeliveredCount(today);
            int remaining = Math.max(0, dailyLimit - alreadyToday);
            if ("deliver".equals(mode) && remaining <= 0) {
                String msg = String.format("今日已达到定量上限（%d/%d），自动跳过投递", alreadyToday, dailyLimit);
                saveLastRun(startedAt, msg);
                if (statusListener != null) statusListener.accept(msg);
                log.info("[调度队列] {}", msg);
                return;
            }

            sendNotificationSafe(String.format(
                    "[GetJob 任务启动] %s｜模式：%s｜平台：%s｜今日余量：%d/%d",
                    triggerLabel,
                    "deliver".equals(mode) ? "自动定量投递" : "抓岗预览",
                    String.join("/", platforms.stream().map(ResumeMatchService::platformLabel).toList()),
                    remaining,
                    dailyLimit
            ));

            Consumer<JobProgressMessage> logCb = pm -> {
                log.info("[调度队列][{}] {}", pm.getPlatform(), pm.getMessage());
                if (statusListener != null) {
                    statusListener.accept("[" + ResumeMatchService.platformLabel(pm.getPlatform()) + "] " + pm.getMessage());
                }
            };

            // 多平台巡航时每轮随机打乱平台执行顺序，消除固定顺序机械特征
            List<String> orderedRunPlatforms = platforms.size() > 1
                    ? HumanBehaviorPacer.shuffledCopy(platforms)
                    : platforms;

            int idx = 0;
            for (String platform : orderedRunPlatforms) {
                if (run.stopped) {
                    notes.add("已收到停止指令，中止后续平台");
                    break;
                }
                idx++;
                String pName = ResumeMatchService.platformLabel(platform);
                run.label = String.format("%s %d/%d：%s",
                        "scan".equals(mode) ? "抓岗预览" : "自动投递", idx, orderedRunPlatforms.size(), pName);

                if ("deliver".equals(mode)) {
                    remaining = Math.max(0, dailyLimit - resumeMatchService.getTodayDeliveredCount(today));
                    if (remaining <= 0) {
                        notes.add(pName + ":已达今日定量上限跳过");
                        break;
                    }
                }
                if (!playwrightManager.isLoggedIn(platform)) {
                    notes.add(pName + ":未登录跳过");
                    continue;
                }

                if (run.stopped) {
                    notes.add("已收到停止指令，中止后续平台");
                    break;
                }
                JobPlatformService service = worker(platform);
                if (service.isRunning()) {
                    notes.add(pName + ":任务占用跳过");
                    continue;
                }
                var previous = "boss".equals(platform) ? bossJobService.lastRun() : null;
                if ("scan".equals(mode)) {
                    int matched = service.executeDeliveryWithOptions(true, null, scanMaxPerKeyword, logCb, () -> run.stopped);
                    totalRunScannedMatches += matched;
                    notes.add(pName + ":" + outcome(platform, previous, "达标" + matched + "个"));
                } else {
                    int sent = service.executeDeliveryWithOptions(false, remaining, null, logCb, () -> run.stopped);
                    // 各平台已计入今日额度，此处只做汇总。
                    totalRunDelivered += sent;
                    notes.add(pName + ":" + outcome(platform, previous, "操作" + sent + "个"));
                }
            }

            int afterToday = resumeMatchService.getTodayDeliveredCount(today);
            String outcome = triggerLabel + (run.stopped ? " 已停止" : " 完成");
            String summary = "scan".equals(mode)
                    ? String.format("%s：发现达标候选 %d 个（%s）",
                    outcome, totalRunScannedMatches, String.join("；", notes))
                    : String.format("%s：本轮操作 %d 个岗位，今日已用额度 %d/%d（%s）。请在原平台核实投递结果。",
                    outcome, totalRunDelivered, afterToday, dailyLimit, String.join("；", notes));
            saveLastRun(startedAt, summary);
            if (statusListener != null) statusListener.accept(summary);
            log.info("[调度队列] {}", summary);

            String digest = buildWeChatDigest(summary, mode);
            sendNotificationSafe(digest);
        } catch (Exception e) {
            String err = triggerLabel + " 异常中断，请先核实原平台记录，勿重复操作。";
            saveLastRun(startedAt, err);
            if (statusListener != null) statusListener.accept(err);
            log.error("[调度队列] 执行异常：{}", e.getClass().getSimpleName());
        }
    }

    /** 只发本轮增量与库存计数；不把本机地址、简历标签或匹配依据放进通知。 */
    public String buildWeChatDigest(String summary, String mode) {
        StringBuilder sb = new StringBuilder("[GetJob 日报] ").append(summary);
        try {
            var counts = resumeMatchService.roundSummary(CandidateRadar.currentId());
            if (counts.get("id") instanceof Number id && id.longValue() > 0) {
                sb.append(String.format("\n第 %d 轮观察 %s 个岗位：新发现 %s｜有变化（含复开）%s｜重见 %s｜已关闭 %s｜状态待核实 %s",
                        id.longValue(), counts.get("observed"), counts.get("newCount"), counts.get("changed"),
                        counts.get("repeated"), counts.get("closed"), counts.get("uncertain")));
                if (CandidateRadar.actionCountIncomplete()) {
                    sb.append("\n本轮操作统计不完整，请用「打开待核实」对照原平台，勿重复发送。");
                } else {
                    sb.append("\n本轮发起操作 ").append(counts.get("actions")).append(" 个，结果请在原平台核实。");
                }
            } else {
                sb.append("\n暂无可核对的观察轮次。");
            }
            Map<String, Object> analytics = resumeMatchService.getAnalytics("all");
            if (analytics.get("totals") instanceof Map<?, ?> totals) {
                sb.append(String.format(
                        "\n候选池累计：外包 %s｜黑名单 %s｜跨平台去重 %s｜AI 未达标 %s｜未评分待核实 %s（其中评分失败 %s）｜达标待投 %s",
                        totals.get("skipOutsourcing"),
                        totals.get("skipBlacklist"),
                        totals.get("skipDuplicate"),
                        totals.get("skipAi"),
                        totals.get("unscored"),
                        totals.get("scoreFailed"),
                        totals.get("matchPending")
                ));
            }
            sb.append("\n在电脑打开 Get Job → 候选岗位 → 岗位变化雷达，按轮次查看；本人跟进记录见原浏览器「今天」。");
        } catch (RuntimeException failure) {
            sb.append("\n部分统计无法读取，请在电脑核实；缺失项不计作零。");
            log.warn("读取本机日报明细失败：{}", failure.getClass().getSimpleName());
        }
        return sb.toString();
    }

    private void sendNotificationSafe(String message) {
        if (notificationService == null || message == null || message.isBlank()) return;
        try {
            notificationService.broadcast(message);
        } catch (Exception failure) {
            log.warn("[调度队列] 通知发送失败：{}", failure.getClass().getSimpleName());
        }
    }

    private void saveLastRun(String ts, String summary) {
        // 数据库不可写时仍要让当前进程的状态接口显示本次结果，不回退到旧成功记录。
        unsavedRun = new LastRun(ts, summary);
        try {
            if (configService.updateConfig(KEY_LAST_SUMMARY, summary) && configService.updateConfig(KEY_LAST_RUN_AT, ts)) {
                unsavedRun = null;
            } else {
                log.warn("[调度队列] 运行摘要未完整保存，本次结果仅在当前进程可见");
            }
        } catch (RuntimeException failure) {
            log.warn("[调度队列] 运行摘要写入失败：{}", failure.getClass().getSimpleName());
        }
    }

    public static List<String> parseTimes(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        Set<String> out = new LinkedHashSet<>();
        for (String part : raw.replace('，', ',').replace('；', ',').replace(';', ',').split(",")) {
            String t = part.trim();
            if (t.matches("^([01]?\\d|2[0-3]):[0-5]\\d$")) {
                String[] hm = t.split(":");
                out.add(String.format("%02d:%02d", Integer.parseInt(hm[0]), Integer.parseInt(hm[1])));
            }
        }
        return new ArrayList<>(out);
    }

    public static List<String> parsePlatforms(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        Set<String> out = new LinkedHashSet<>();
        Arrays.stream(raw.replace('，', ',').split(","))
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(VALID_PLATFORMS::contains)
                .forEach(out::add);
        return new ArrayList<>(out);
    }

    private static String defaultStr(String v, String fallback) {
        return (v == null || v.isBlank()) ? fallback : v;
    }

    private static int parseInt(String raw, int fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
