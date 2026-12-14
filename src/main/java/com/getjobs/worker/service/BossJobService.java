package com.getjobs.worker.service;

import com.getjobs.application.entity.JobMatchCandidateEntity;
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
import java.util.Map;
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
        if (!jobStartGate.tryStart(running)) {
            progressCallback.accept(JobProgressMessage.warning(PLATFORM, jobStartGate.isClosed() ? "工作台正在退出" : "任务已在运行中"));
            return 0;
        }
        final long currentRunId = runSequence.incrementAndGet();
        shouldStop = false;
        BooleanSupplier stopped = () -> cancelled.getAsBoolean() || shouldStop() || runSequence.get() != currentRunId;
        runningSince = System.currentTimeMillis();
        boolean monitoringPaused = false;
        int countResult = 0;

        try {
            if (stopped.getAsBoolean()) return 0;
            progressCallback.accept(JobProgressMessage.info(PLATFORM, "检查浏览器状态..."));
            playwrightManager.ensureReady();

            Page page = playwrightManager.getBossPage();
            if (page == null) {
                progressCallback.accept(JobProgressMessage.error(PLATFORM, "Boss页面未初始化"));
                return 0;
            }

            if (!playwrightManager.isLoggedIn(PLATFORM)) {
                progressCallback.accept(JobProgressMessage.error(PLATFORM, "请先登录Boss直聘"));
                return 0;
            }

            playwrightManager.pauseBossMonitoring();
            monitoringPaused = true;

            if (!scanOnly) {
                notificationService.onTaskStart(PLATFORM);
            }

            BossConfig config = configService.getBossConfig();
            progressCallback.accept(JobProgressMessage.info(PLATFORM, "配置加载成功"));
            progressCallback.accept(JobProgressMessage.info(PLATFORM,
                    scanOnly ? "开始抓岗并 AI 匹配打分（不发起聊天）..." : "开始投递任务..."));

            Boss.ProgressCallback bossCallback = (message, current, total) -> {
                if (current != null && total != null) {
                    progressCallback.accept(JobProgressMessage.progress(PLATFORM, message, current, total));
                } else {
                    progressCallback.accept(JobProgressMessage.info(PLATFORM, message));
                }
                if (!scanOnly) {
                    notificationService.onProgress(PLATFORM, message, current, total);
                }
            };

            Boss boss = bossProvider.getObject();
            boss.setPage(page);
            boss.setConfig(config);
            boss.setScanOnlyMode(scanOnly);
            boss.setScanMaxJobsPerKeyword(scanMaxPerKeyword);
            boss.setMaxPerRunOverride(maxPerRun);
            boss.setProgressCallback(bossCallback);
            boss.setShouldStopCallback(stopped::getAsBoolean);
            boss.prepare();

            countResult = playwrightManager.callOnPlaywright(() -> stopped.getAsBoolean() ? 0 : boss.execute());

            if (scanOnly) {
                progressCallback.accept(JobProgressMessage.success(PLATFORM,
                        String.format("抓岗打分完成，共发现 %d 个达标岗位（未发送打招呼，可在下方预览勾选）", countResult)));
            } else {
                if (countResult > 0) {
                    resumeMatchService.incrementTodayDeliveredCount(countResult);
                }
                progressCallback.accept(JobProgressMessage.success(PLATFORM,
                        String.format("投递任务完成，共发起%d个聊天", countResult)));
                notificationService.onTaskFinish(PLATFORM, countResult, "任务正常结束");
            }
            return countResult;
        } catch (Exception e) {
            log.error("Boss任务执行失败", e);
            progressCallback.accept(JobProgressMessage.error(PLATFORM, "执行失败: " + e.getMessage()));
            if (!scanOnly) {
                notificationService.onTaskFinish(PLATFORM, notificationService.deliveredTotal(),
                        "任务异常中断：" + e.getMessage());
            }
            return countResult;
        } finally {
            if (runSequence.get() == currentRunId) {
                shouldStop = false;
                runningSince = 0L;
                running.set(false);
            }
            if (monitoringPaused) {
                try {
                    playwrightManager.resumeBossMonitoring();
                } catch (Exception ignored) {}
            }
        }
    }

    /**
     * 精准投递用户在候选预览列表中勾选的高分 Boss 岗位。
     */
    @Override
    public int executeSelectedDelivery(
            java.util.List<JobMatchCandidateEntity> candidates,
            Consumer<JobProgressMessage> progressCallback,
            BooleanSupplier cancelled
    ) {
        if (candidates == null || candidates.isEmpty()) {
            progressCallback.accept(JobProgressMessage.warning(PLATFORM, "未选择可投递岗位"));
            return 0;
        }
        if (!jobStartGate.tryStart(running)) {
            progressCallback.accept(JobProgressMessage.warning(PLATFORM, jobStartGate.isClosed() ? "工作台正在退出" : "任务已在运行中"));
            return 0;
        }
        final long currentRunId = runSequence.incrementAndGet();
        shouldStop = false;
        BooleanSupplier stopped = () -> cancelled.getAsBoolean() || shouldStop() || runSequence.get() != currentRunId;
        runningSince = System.currentTimeMillis();
        boolean monitoringPaused = false;
        int deliveredCount = 0;

        try {
            if (stopped.getAsBoolean()) return 0;
            playwrightManager.ensureReady();
            Page page = playwrightManager.getBossPage();
            if (page == null || !playwrightManager.isLoggedIn(PLATFORM)) {
                progressCallback.accept(JobProgressMessage.error(PLATFORM, "请先登录Boss直聘"));
                return 0;
            }
            playwrightManager.pauseBossMonitoring();
            monitoringPaused = true;

            notificationService.onTaskStart(PLATFORM);
            BossConfig config = configService.getBossConfig();
            Boss.ProgressCallback bossCallback = (message, current, total) -> {
                if (current != null && total != null) {
                    progressCallback.accept(JobProgressMessage.progress(PLATFORM, message, current, total));
                } else {
                    progressCallback.accept(JobProgressMessage.info(PLATFORM, message));
                }
                notificationService.onProgress(PLATFORM, message, current, total);
            };

            Boss boss = bossProvider.getObject();
            boss.setPage(page);
            boss.setConfig(config);
            boss.setProgressCallback(bossCallback);
            boss.setShouldStopCallback(stopped::getAsBoolean);
            boss.prepare();

            deliveredCount = playwrightManager.callOnPlaywright(() -> stopped.getAsBoolean() ? 0 : boss.deliverCandidates(candidates));
            if (deliveredCount > 0) {
                resumeMatchService.incrementTodayDeliveredCount(deliveredCount);
            }
            progressCallback.accept(JobProgressMessage.success(PLATFORM,
                    String.format("精准投递完成，共发起 %d 个聊天", deliveredCount)));
            notificationService.onTaskFinish(PLATFORM, deliveredCount, "精准勾选投递完成");
            return deliveredCount;
        } catch (Exception e) {
            log.error("Boss精准投递失败", e);
            progressCallback.accept(JobProgressMessage.error(PLATFORM, "精准投递失败: " + e.getMessage()));
            return deliveredCount;
        } finally {
            if (runSequence.get() == currentRunId) {
                shouldStop = false;
                runningSince = 0L;
                running.set(false);
            }
            if (monitoringPaused) {
                try {
                    playwrightManager.resumeBossMonitoring();
                } catch (Exception ignored) {}
            }
        }
    }

    @Override
    public void stopDelivery() {
        if (!running.get()) {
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
            if (running.get() && runSequence.get() == targetRunId) {
                log.warn("Boss投递任务 (runId={}) 在 {} 秒内未响应停止指令，强制复位运行状态",
                        targetRunId, FORCE_RESET_GRACE_MS / 1000);
                running.set(false);
                runningSince = 0L;
                try {
                    playwrightManager.resumeBossMonitoring();
                } catch (Exception ignored) {}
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
