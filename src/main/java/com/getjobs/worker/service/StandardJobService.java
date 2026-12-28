package com.getjobs.worker.service;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.NotificationService;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.worker.dto.JobProgressMessage;
import com.getjobs.worker.manager.PlaywrightManager;
import com.microsoft.playwright.Page;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 猎聘、前程无忧和智联共用浏览器生命周期。次数在点击边界计入，不再按返回值补记。 */
@Slf4j
public abstract class StandardJobService extends ManagedJobService {
    public interface Worker {
        void setScanOnlyMode(boolean scanOnly);
        void setMaxPerRunOverride(Integer limit);
        void setScanMaxJobsPerKeyword(Integer limit);
        void setShouldStopCallback(Supplier<Boolean> stopped);
        int execute();
        int deliverCandidates(List<JobMatchCandidateEntity> items);
        String pauseReason();
    }

    @FunctionalInterface
    protected interface Progress {
        void send(String message, Integer current, Integer total);
    }

    private final NotificationService notifications;
    private volatile String lastSummary = "";

    protected StandardJobService(String platform, PlaywrightManager browser, ResumeMatchService pool,
                                 NotificationService notifications, JobStartGate gate) {
        super(platform, browser, pool, gate);
        this.notifications = notifications;
    }

    protected abstract Page page();
    protected abstract void monitoring(boolean enabled);
    protected abstract Worker createWorker(Page page, Progress progress);

    public int executeDeliveryWithLimit(Integer limit, Consumer<JobProgressMessage> callback) {
        return executeDeliveryWithOptions(false, limit, null, callback);
    }

    public int executeScan(Integer cap, Consumer<JobProgressMessage> callback) {
        return executeDeliveryWithOptions(true, null, cap, callback);
    }

    @Override
    protected int runReserved(JobStartGate.Run run, boolean scan, Integer limit, Integer cap,
                              List<JobMatchCandidateEntity> items, Consumer<JobProgressMessage> callback) {
        String platform = getPlatformName();
        String label = ResumeMatchService.platformLabel(platform);
        boolean paused = false;
        boolean notified = false;
        int count = 0;
        lastSummary = "";
        try {
            if (run.getAsBoolean()) return 0;
            callback.accept(JobProgressMessage.info(platform, "检查浏览器状态…"));
            playwrightManager.ensureReady();
            Page page = page();
            if (page == null || !playwrightManager.isLoggedIn(platform)) {
                run.pause("请先登录" + label);
                return 0;
            }
            if (run.getAsBoolean()) return 0;
            monitoring(false);
            paused = true;
            if (!scan) {
                notifications.onTaskStart(platform);
                notified = true;
            }
            Worker worker = createWorker(page, (message, current, total) -> {
                callback.accept(current != null && total != null
                        ? JobProgressMessage.progress(platform, message, current, total)
                        : JobProgressMessage.info(platform, message));
                if (!scan) notifications.onProgress(platform, message, current, total);
            });
            worker.setScanOnlyMode(scan);
            worker.setScanMaxJobsPerKeyword(cap);
            worker.setMaxPerRunOverride(limit);
            worker.setShouldStopCallback(run::getAsBoolean);
            count = onBrowser(run, () -> {
                String block = scan ? resumeMatchService.takeoverBlock()
                        : resumeMatchService.deliveryBlock(items == null ? 1 : items.size());
                if (block != null) {
                    run.pause(block);
                    return 0;
                }
                if (run.getAsBoolean()) return 0;
                return items == null ? worker.execute() : worker.deliverCandidates(items);
            });
            if (worker.pauseReason() != null) run.pause(worker.pauseReason());
            if (items != null && count < items.size() && !run.getAsBoolean() && !resumeMatchService.selectionSettled(items))
                run.pause("部分岗位未操作，请重新核对");
            return count;
        } catch (RuntimeException failure) {
            log.warn("{} 任务中断：{}", platform, failure.getClass().getSimpleName());
            run.pause(scan ? "抓岗中断，请检查登录和页面状态" : "操作中断，请核实原平台记录，勿重复提交");
            return count;
        } finally {
            if (paused) {
                try {
                    monitoring(true);
                } catch (RuntimeException failure) {
                    log.warn("{} 状态监测未恢复：{}", platform, failure.getClass().getSimpleName());
                    run.pause("状态监测未恢复，请检查浏览器");
                }
            }
            String outcome = run.stopped() ? "已停止" : run.pauseReason() == null ? "结束" : "已暂停";
            String action = "liepin".equals(platform) ? "发起沟通" : "申请职位";
            String preview = scan ? unscoredPreview() : null;
            lastSummary = label + (scan ? "预览" : (items == null ? "按规则" : "定向") + action) + outcome + "："
                    + (scan ? (preview != null ? preview : "AI 达标 " + count + " 个") + "，未发送" : "已点击 " + count
                    + (items == null ? "" : "/" + items.size()) + " 个岗位，结果请在原平台核实")
                    + (run.pauseReason() == null ? "" : "；" + run.pauseReason());
            if (notified) notifications.onTaskFinish(platform, count, lastSummary);
            if (!run.stopped() || paused) {
                callback.accept(run.getAsBoolean() ? JobProgressMessage.warning(platform, lastSummary)
                        : JobProgressMessage.success(platform, lastSummary));
            }
        }
    }

    @Override
    public Map<String, Object> getStatus() {
        var status = super.getStatus();
        status.put("lastSummary", lastSummary);
        return status;
    }
}
