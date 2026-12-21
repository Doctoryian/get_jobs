package com.getjobs.worker.service;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.application.service.ConfigService;
import com.getjobs.application.service.NotificationService;
import com.getjobs.worker.boss.Boss;
import com.getjobs.worker.boss.BossConfig;
import com.getjobs.worker.dto.JobProgressMessage;
import com.getjobs.worker.manager.PlaywrightManager;
import com.microsoft.playwright.Page;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Boss直聘任务服务
 * 管理Boss平台的投递任务执行和状态
 */
@Slf4j
@Service
public class BossJobService extends ManagedJobService {
    private static final String PLATFORM = "boss";
    private final ConfigService configService;
    private final NotificationService notificationService;
    private final ObjectProvider<Boss> bossProvider;

    public BossJobService(PlaywrightManager browser, ConfigService config, NotificationService notifications,
                          ResumeMatchService pool, ObjectProvider<Boss> provider, JobStartGate gate) {
        super(PLATFORM, browser, pool, gate);
        this.configService = config;
        this.notificationService = notifications;
        this.bossProvider = provider;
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

    @Override
    protected int runReserved(JobStartGate.Run run, boolean scanOnly, Integer maxPerRun, Integer scanMaxPerKeyword,
                              List<JobMatchCandidateEntity> candidates, Consumer<JobProgressMessage> callback) {
        String mode = scanOnly ? "scan" : candidates == null ? "auto" : "selected";
        boolean monitoringPaused = false;
        Boss worker = null;
        String interruption = null;
        int count = 0;
        try {
            if (run.getAsBoolean()) return 0;
            interruption = startBlock(scanOnly);
            if (interruption == null && candidates != null) interruption = resumeMatchService.deliveryBlock(candidates.size());
            if (interruption == null && candidates != null) interruption = resumeMatchService.bossSelectionBlock(candidates.size());
            if (interruption != null) return 0;
            callback.accept(JobProgressMessage.info(PLATFORM, "检查浏览器状态..."));
            playwrightManager.ensureReady();
            Page page = playwrightManager.getBossPage();
            if (page == null || !playwrightManager.isLoggedIn(PLATFORM)) {
                interruption = "请先登录 Boss 直聘";
                return 0;
            }
            if (run.getAsBoolean()) return 0;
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
            boss.setShouldStopCallback(run::getAsBoolean);
            boss.prepare();
            count = onBrowser(run, () -> {
                String blocked = startBlock(scanOnly);
                if (blocked == null && candidates != null) blocked = resumeMatchService.deliveryBlock(candidates.size());
                if (blocked == null && candidates != null) blocked = resumeMatchService.bossSelectionBlock(candidates.size());
                if (blocked != null) {
                    run.pause(blocked);
                    return 0;
                }
                return candidates == null ? boss.execute() : boss.deliverCandidates(candidates);
            });
            return count;
        } catch (Exception e) {
            interruption = "执行中断，请核实登录、页面与操作记录后再试";
            log.error("Boss 任务中断：{}", e.getClass().getSimpleName());
            return worker == null || scanOnly ? 0 : worker.getResultList().size();
        } finally {
            if (monitoringPaused) {
                try {
                    playwrightManager.resumeBossMonitoring();
                } catch (RuntimeException failure) {
                    log.warn("恢复 BOSS 状态监测失败：{}", failure.getClass().getSimpleName());
                    interruption = "监测未恢复，请检查浏览器状态";
                }
            }
            if (interruption == null) interruption = run.pauseReason();
            if (interruption == null && run.stopped()) interruption = worker == null ? "已在启动前停止" : "已请求停止";
            if (worker != null || interruption != null) {
                var report = worker != null ? worker.report(mode, interruption)
                        : new Boss.RunReport(mode, System.currentTimeMillis(), 0, 0, 0, 0, 0, 0, Map.of(), interruption);
                lastRun = report;
                if (report.stopReason() != null && !scanOnly) run.pause(report.stopReason());
                String summary = report.summary();
                log.info("[BOSS] {}", summary);
                callback.accept(report.stopReason() != null || (!scanOnly && count == 0)
                        ? JobProgressMessage.warning(PLATFORM, summary) : JobProgressMessage.success(PLATFORM, summary));
                if (!scanOnly && monitoringPaused) notificationService.onTaskFinish(PLATFORM, report.initiated(), summary);
            }
        }
    }

    @Override
    public Map<String, Object> getStatus() {
        Map<String, Object> status = new HashMap<>();
        status.put("platform", PLATFORM);
        status.put("isRunning", isRunning());
        status.put("isLoggedIn", playwrightManager.isLoggedIn(PLATFORM));
        status.put("lastRun", lastRun);
        return status;
    }
}
