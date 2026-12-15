package com.getjobs.worker.service;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.CandidateRadar;
import com.getjobs.application.service.ConfigService;
import com.getjobs.application.service.NotificationService;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.worker.dto.JobProgressMessage;
import com.getjobs.worker.manager.PlaywrightManager;
import com.getjobs.worker.zhilian.ZhiLian;
import com.getjobs.worker.zhilian.ZhilianConfig;
import com.microsoft.playwright.Page;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 智联招聘任务服务（支持自动投递、仅抓岗 AI 打分预览、勾选定向投递与统一每日额度记账）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ZhilianJobService implements JobPlatformService {
    private static final String PLATFORM = "zhilian";
    private static final long FORCE_RESET_GRACE_MS = 15_000L;

    private final PlaywrightManager playwrightManager;
    private final ObjectProvider<ZhiLian> zhilianProvider;
    private final ConfigService configService;
    private final ResumeMatchService resumeMatchService;
    private final NotificationService notificationService;

    private final JobStartGate jobStartGate;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong runSequence = new AtomicLong(0);
    private volatile boolean shouldStop = false;

    @Override
    public void executeDelivery(Consumer<JobProgressMessage> progressCallback) {
        executeDeliveryWithOptions(false, null, null, progressCallback);
    }

    public int executeDeliveryWithLimit(Integer maxPerRun, Consumer<JobProgressMessage> progressCallback) {
        return executeDeliveryWithOptions(false, maxPerRun, null, progressCallback);
    }

    public int executeScan(Integer scanMaxPerKeyword, Consumer<JobProgressMessage> progressCallback) {
        return executeDeliveryWithOptions(true, null, scanMaxPerKeyword, progressCallback);
    }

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
        boolean monitoringPaused = false;
        int resultCount = 0;

        try {
            if (stopped.getAsBoolean()) return 0;
            progressCallback.accept(JobProgressMessage.info(PLATFORM, "检查浏览器状态..."));
            playwrightManager.ensureReady();

            Page page = playwrightManager.getZhilianPage();
            if (page == null) {
                progressCallback.accept(JobProgressMessage.error(PLATFORM, "智联招聘页面未初始化"));
                return 0;
            }
            if (!playwrightManager.isLoggedIn(PLATFORM)) {
                progressCallback.accept(JobProgressMessage.error(PLATFORM, "请先登录智联招聘"));
                return 0;
            }

            playwrightManager.pauseZhilianMonitoring();
            monitoringPaused = true;

            if (!scanOnly) {
                notificationService.onTaskStart(PLATFORM);
            }

            ZhilianConfig config = configService.getZhilianConfig();
            progressCallback.accept(JobProgressMessage.info(PLATFORM,
                    scanOnly ? "开始智联招聘抓岗并 AI 打分（不投递）..." : "开始智联招聘投递任务..."));

            ZhiLian.ProgressCallback zhilianCallback = (message, current, total) -> {
                if (current != null && total != null) {
                    progressCallback.accept(JobProgressMessage.progress(PLATFORM, message, current, total));
                } else {
                    progressCallback.accept(JobProgressMessage.info(PLATFORM, message));
                }
                if (!scanOnly) {
                    notificationService.onProgress(PLATFORM, message, current, total);
                }
            };

            ZhiLian zhilian = zhilianProvider.getObject();
            zhilian.setPage(page);
            zhilian.setConfig(config);
            zhilian.setScanOnlyMode(scanOnly);
            zhilian.setScanMaxJobsPerKeyword(scanMaxPerKeyword);
            zhilian.setMaxPerRunOverride(maxPerRun);
            zhilian.setProgressCallback(zhilianCallback);
            zhilian.setShouldStopCallback(stopped::getAsBoolean);
            zhilian.prepare();

            resultCount = playwrightManager.callOnPlaywright(CandidateRadar.capture(resumeMatchService, stopped,
                    () -> zhilian.execute()));

            if (scanOnly) {
                progressCallback.accept(JobProgressMessage.success(PLATFORM,
                        String.format("智联抓岗打分完成，共发现 %d 个达标岗位（未投递，可预览勾选）", resultCount)));
            } else {
                if (resultCount > 0) {
                    resumeMatchService.incrementTodayDeliveredCount(resultCount);
                }
                progressCallback.accept(JobProgressMessage.success(PLATFORM,
                        String.format("投递任务完成，共投递%d个职位", resultCount)));
                notificationService.onTaskFinish(PLATFORM, resultCount, "任务正常结束");
            }
            return resultCount;
        } catch (Exception e) {
            log.error("智联招聘任务执行失败", e);
            progressCallback.accept(JobProgressMessage.error(PLATFORM, "执行失败: " + e.getMessage()));
            if (!scanOnly) {
                notificationService.onTaskFinish(PLATFORM, notificationService.deliveredTotal(),
                        "任务异常中断：" + e.getMessage());
            }
            return resultCount;
        } finally {
            if (runSequence.get() == currentRunId) {
                shouldStop = false;
                running.set(false);
            }
            if (monitoringPaused) {
                try { playwrightManager.resumeZhilianMonitoring(); } catch (Exception ignored) {}
            }
        }
    }

    @Override
    public int executeSelectedDelivery(List<JobMatchCandidateEntity> candidates,
                                       Consumer<JobProgressMessage> progressCallback, BooleanSupplier cancelled) {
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
        boolean monitoringPaused = false;
        int sent = 0;
        try {
            if (stopped.getAsBoolean()) return 0;
            playwrightManager.ensureReady();
            Page page = playwrightManager.getZhilianPage();
            if (page == null || !playwrightManager.isLoggedIn(PLATFORM)) {
                progressCallback.accept(JobProgressMessage.error(PLATFORM, "请先登录智联招聘"));
                return 0;
            }
            playwrightManager.pauseZhilianMonitoring();
            monitoringPaused = true;

            notificationService.onTaskStart(PLATFORM);
            ZhiLian zhilian = zhilianProvider.getObject();
            zhilian.setPage(page);
            zhilian.setConfig(configService.getZhilianConfig());
            zhilian.setShouldStopCallback(stopped::getAsBoolean);
            zhilian.setProgressCallback((msg, cur, tot) -> {
                progressCallback.accept(
                        (cur != null && tot != null) ? JobProgressMessage.progress(PLATFORM, msg, cur, tot) : JobProgressMessage.info(PLATFORM, msg));
                notificationService.onProgress(PLATFORM, msg, cur, tot);
            });
            sent = playwrightManager.callOnPlaywright(CandidateRadar.capture(resumeMatchService, stopped,
                    () -> zhilian.deliverCandidates(candidates)));
            if (sent > 0) {
                resumeMatchService.incrementTodayDeliveredCount(sent);
            }
            String summary = "智联定向任务：" + sent + "/" + candidates.size() + " 个岗位已点击，"
                    + (sent < candidates.size() ? "其余未操作，请重新核对。" : "请在原平台核实结果。");
            progressCallback.accept(sent < candidates.size() ? JobProgressMessage.warning(PLATFORM, summary)
                    : JobProgressMessage.success(PLATFORM, summary));
            notificationService.onTaskFinish(PLATFORM, sent, summary);
            return sent;
        } catch (Exception e) {
            log.error("智联定向投递失败", e);
            progressCallback.accept(JobProgressMessage.error(PLATFORM, "定向投递失败: " + e.getMessage()));
            notificationService.onTaskFinish(PLATFORM, sent, "定向投递异常中断：" + e.getMessage());
            return sent;
        } finally {
            if (runSequence.get() == currentRunId) {
                shouldStop = false;
                running.set(false);
            }
            if (monitoringPaused) {
                try { playwrightManager.resumeZhilianMonitoring(); } catch (Exception ignored) {}
            }
        }
    }

    @Override
    public void stopDelivery() {
        if (!running.get()) return;
        final long targetRunId = runSequence.get();
        log.info("收到停止智联招聘投递任务的请求 (runId={})", targetRunId);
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
                log.warn("智联招聘任务 (runId={}) 在 {} 秒内未响应停止指令，强制复位运行状态",
                        targetRunId, FORCE_RESET_GRACE_MS / 1000);
                running.set(false);
                try { playwrightManager.resumeZhilianMonitoring(); } catch (Exception ignored) {}
            }
        }, "zhilian-stop-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    @Override
    public Map<String, Object> getStatus() {
        Map<String, Object> status = new HashMap<>();
        status.put("platform", PLATFORM);
        status.put("isRunning", running.get());
        status.put("isLoggedIn", playwrightManager.isLoggedIn(PLATFORM));
        return status;
    }

    @Override public String getPlatformName() { return PLATFORM; }
    @Override public boolean isRunning() { return running.get(); }
    public boolean shouldStop() { return shouldStop; }
}
