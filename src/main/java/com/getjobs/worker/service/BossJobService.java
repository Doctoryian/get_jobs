package com.getjobs.worker.service;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.CandidateRadar;
import com.getjobs.application.service.ConfigService;
import com.getjobs.application.service.NotificationService;
import com.getjobs.worker.boss.Boss;
import com.getjobs.worker.boss.BossConfig;
import com.getjobs.worker.dto.JobProgressMessage;
import com.getjobs.worker.manager.PlaywrightManager;
import com.microsoft.playwright.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Boss直聘任务服务
 * 管理Boss平台的投递任务执行和状态
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BossJobService implements JobPlatformService {
    private static final String PLATFORM = "boss";

    private final PlaywrightManager playwrightManager;
    private final ConfigService configService;
    private final NotificationService notificationService;
    private final com.getjobs.application.service.ResumeMatchService resumeMatchService;
    private final ObjectProvider<Boss> bossProvider;

    // 原子任务运行状态 + 代次编号（防止并发双启动与看门狗 ABA 误清）
    private final JobStartGate jobStartGate;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong runSequence = new AtomicLong(0L);
    // 停止标志
    private volatile boolean shouldStop = false;
    // 本次任务的开始时间（毫秒），用于判断任务是不是卡死了
    private volatile long runningSince = 0L;

    @Override
    public void executeDelivery(Consumer<JobProgressMessage> progressCallback) {
        executeDeliveryWithOptions(false, null, null, progressCallback);
    }

    /**
     * 执行 Boss 抓岗打分预览或带定量上限的投递任务，返回本次达标/投递数量。
     */
    @Override
    public int executeDeliveryWithOptions(
            boolean scanOnly,
            Integer maxPerRun,
            Integer scanMaxPerKeyword,
            Consumer<JobProgressMessage> progressCallback,
            BooleanSupplier cancelled
    ) {
        return run(scanOnly, maxPerRun, scanMaxPerKeyword, null, progressCallback, cancelled);
    }

    @Override
    public int executeSelectedDelivery(List<JobMatchCandidateEntity> candidates,
                                       Consumer<JobProgressMessage> callback, BooleanSupplier cancelled) {
        if (candidates == null || candidates.isEmpty()) {
            callback.accept(JobProgressMessage.warning(PLATFORM, "未选择可投递岗位"));
            return 0;
        }
        return run(false, null, null, candidates, callback, cancelled);
    }

    private volatile Boss.RunReport lastRun;

    public Boss.RunReport lastRun() {
        return lastRun;
    }

    public String startBlock(boolean scanOnly) {
        String block = resumeMatchService.bossStartBlock(scanOnly);
        if (block != null || scanOnly) return block;
        BossConfig config = configService.getBossConfig();
        return config != null && Boolean.TRUE.equals(config.getDebugger()) ? "调试模式不发送，请关闭调试后再投递" : null;
    }

    private synchronized long reserve() {
        if (!jobStartGate.tryStart(running)) return 0;
        shouldStop = false;
        runningSince = System.currentTimeMillis();
        return runSequence.incrementAndGet();
    }

    private synchronized void release(long id) {
        if (runSequence.get() != id) return;
        shouldStop = false;
        runningSince = 0L;
        running.set(false);
    }

    /** 单平台入口先占位再返回受理，避免线程还未启动时收不到停止指令。 */
    public boolean startAsync(boolean scanOnly, Integer scanLimit, List<JobMatchCandidateEntity> selection,
                              Consumer<JobProgressMessage> callback) {
        if (selection != null && (selection.isEmpty() || scanOnly)) throw new IllegalArgumentException("勾选任务无效");
        long id = reserve();
        if (id == 0) return false;
        try {
            CompletableFuture.runAsync(() -> runReserved(id, scanOnly, null, scanLimit, selection, callback, () -> false))
                    .exceptionally(failure -> {
                        log.error("BOSS 任务回调异常：{}", failure.getClass().getSimpleName());
                        return null;
                    });
            return true;
        } catch (RuntimeException | Error failure) {
            release(id);
            throw failure;
        }
    }

    private int run(boolean scanOnly, Integer maxPerRun, Integer scanMaxPerKeyword,
                    List<JobMatchCandidateEntity> candidates,
                    Consumer<JobProgressMessage> callback, BooleanSupplier cancelled) {
        long id = reserve();
        if (id == 0) {
            callback.accept(JobProgressMessage.warning(PLATFORM, jobStartGate.isClosed() ? "工作台正在退出" : "任务已在运行中"));
            return 0;
        }
        return runReserved(id, scanOnly, maxPerRun, scanMaxPerKeyword, candidates, callback, cancelled);
    }

    private int runReserved(long currentRunId, boolean scanOnly, Integer maxPerRun, Integer scanMaxPerKeyword,
                            List<JobMatchCandidateEntity> candidates,
                            Consumer<JobProgressMessage> callback, BooleanSupplier cancelled) {
        String mode = scanOnly ? "scan" : candidates == null ? "auto" : "selected";
        BooleanSupplier stopped = () -> cancelled.getAsBoolean() || shouldStop() || runSequence.get() != currentRunId;
        boolean monitoringPaused = false;
        Boss worker = null;
        String interruption = null;
        int count = 0;
        try {
            if (stopped.getAsBoolean()) return 0;
            interruption = startBlock(scanOnly);
            if (interruption != null) return 0;
            callback.accept(JobProgressMessage.info(PLATFORM, "检查浏览器状态..."));
            playwrightManager.ensureReady();
            Page page = playwrightManager.getBossPage();
            if (page == null || !playwrightManager.isLoggedIn(PLATFORM)) {
                interruption = "请先登录 Boss 直聘";
                return 0;
            }
            if (stopped.getAsBoolean()) return 0;
            playwrightManager.pauseBossMonitoring();
            monitoringPaused = true;
            if (!scanOnly) notificationService.onTaskStart(PLATFORM);
            Boss boss = bossProvider.getObject();
            worker = boss;
            boss.setPage(page);
            boss.setConfig(configService.getBossConfig());
            boss.setScanOnlyMode(scanOnly);
            boss.setScanMaxJobsPerKeyword(scanMaxPerKeyword);
            boss.setMaxPerRunOverride(maxPerRun);
            boss.setProgressCallback((message, current, total) -> {
                callback.accept(current != null && total != null
                        ? JobProgressMessage.progress(PLATFORM, message, current, total)
                        : JobProgressMessage.info(PLATFORM, message));
                if (!scanOnly) notificationService.onProgress(PLATFORM, message, current, total);
            });
            boss.setShouldStopCallback(stopped::getAsBoolean);
            boss.prepare();
            count = playwrightManager.callOnPlaywright(CandidateRadar.capture(resumeMatchService, stopped,
                    () -> candidates == null ? boss.execute() : boss.deliverCandidates(candidates)));
            return count;
        } catch (Exception e) {
            interruption = "执行中断，请核实登录、页面与操作记录后再试";
            log.error("Boss 任务中断：{}", e.getClass().getSimpleName());
            return worker == null || scanOnly ? 0 : worker.getResultList().size();
        } finally {
            try {
                if (monitoringPaused && runSequence.get() == currentRunId) {
                    try {
                        playwrightManager.resumeBossMonitoring();
                    } catch (RuntimeException failure) {
                        log.warn("恢复 BOSS 状态监测失败：{}", failure.getClass().getSimpleName());
                        interruption = "监测未恢复，请检查浏览器状态";
                    }
                }
                if (worker == null && interruption == null && shouldStop()) interruption = "已在启动前停止";
                if (runSequence.get() == currentRunId && (worker != null || interruption != null)) {
                    var report = worker != null ? worker.report(mode, interruption)
                            : new Boss.RunReport(mode, System.currentTimeMillis(), 0, 0, 0, 0, 0, 0, Map.of(), interruption);
                    synchronized (this) {
                        if (runSequence.get() == currentRunId) lastRun = report;
                    }
                    String summary = report.summary();
                    log.info("[BOSS] {}", summary);
                    callback.accept(report.stopReason() != null || (!scanOnly && count == 0)
                            ? JobProgressMessage.warning(PLATFORM, summary) : JobProgressMessage.success(PLATFORM, summary));
                    if (!scanOnly && monitoringPaused) notificationService.onTaskFinish(PLATFORM, report.initiated(), summary);
                }
            } finally {
                release(currentRunId);
            }
        }
    }

    @Override
    public synchronized void stopDelivery() {
        if (!running.get() || shouldStop) {
            return;
        }
        final long targetRunId = runSequence.get();
        log.info("收到停止Boss投递任务的请求 (runId={})", targetRunId);
        shouldStop = true;

        Thread watchdog = new Thread(() -> {
            long deadline = System.currentTimeMillis() + FORCE_RESET_GRACE_MS;
            while (running.get() && runSequence.get() == targetRunId && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            synchronized (this) {
                if (!running.get() || runSequence.get() != targetRunId) return;
                runSequence.incrementAndGet();
                log.warn("Boss投递任务 (runId={}) 在 {} 秒内未响应停止指令，强制复位运行状态",
                        targetRunId, FORCE_RESET_GRACE_MS / 1000);
                try {
                    playwrightManager.resumeBossMonitoring();
                } catch (RuntimeException error) {
                    log.warn("停止后未能恢复 BOSS 状态监测：{}", error.getClass().getSimpleName());
                } finally {
                    runningSince = 0L;
                    running.set(false);
                }
            }
        }, "boss-stop-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    /** 停止指令发出后，等待任务自行退出的宽限时间 */
    private static final long FORCE_RESET_GRACE_MS = 15_000L;

    /** 任务已经跑了多久（毫秒）；没在跑返回 0 */
    public long runningForMillis() {
        long since = runningSince;
        return since == 0L ? 0L : System.currentTimeMillis() - since;
    }

    @Override
    public Map<String, Object> getStatus() {
        Map<String, Object> status = new HashMap<>();
        status.put("platform", PLATFORM);
        status.put("isRunning", running.get());
        status.put("isLoggedIn", playwrightManager.isLoggedIn(PLATFORM));
        status.put("lastRun", lastRun);
        return status;
    }

    @Override
    public String getPlatformName() {
        return PLATFORM;
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    /**
     * 检查是否应该停止
     * 供Boss.java调用
     */
    public boolean shouldStop() {
        return shouldStop;
    }

    
}
