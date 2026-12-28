package com.getjobs.worker.service;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.CandidateRadar;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.worker.dto.JobProgressMessage;
import com.getjobs.worker.manager.PlaywrightManager;
import lombok.extern.slf4j.Slf4j;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 四个平台共用同一受理、停止和释放顺序。仅真正退出的执行线程可以归还席位。 */
@Slf4j
public abstract class ManagedJobService implements JobPlatformService {
    protected final PlaywrightManager playwrightManager;
    protected final ResumeMatchService resumeMatchService;
    private final JobStartGate gate;
    private final String platform;
    private volatile JobStartGate.Run current;
    private volatile long runningSince;
    private volatile Long observationRound;

    protected ManagedJobService(String platform, PlaywrightManager browser, ResumeMatchService pool, JobStartGate gate) {
        this.platform = platform;
        this.playwrightManager = browser;
        this.resumeMatchService = pool;
        this.gate = gate;
    }

    public String getPlatformName() { return platform; }
    public boolean isRunning() { return current != null; }
    public long runningForMillis() {
        long since = runningSince;
        return since == 0L ? 0L : System.currentTimeMillis() - since;
    }
    public void stopDelivery() {
        var run = current;
        if (run != null) run.stop();
    }

    @Override
    public Map<String, Object> getStatus() {
        // 同一个执行席位的快照。收到停止信号后仍占用席位，直到执行线程退出。
        var run = current;
        Map<String, Object> status = new HashMap<>();
        status.put("platform", platform);
        status.put("isRunning", run != null);
        status.put("isStopping", run != null && run.stopped());
        status.put("isLoggedIn", playwrightManager.isLoggedIn(platform));
        return status;
    }

    public String startBlock(boolean scanOnly) {
        return scanOnly ? resumeMatchService.takeoverBlock() : resumeMatchService.deliveryBlock(1);
    }

    private JobStartGate.Run reserve(BooleanSupplier cancelled) {
        synchronized (gate) {
            if (current != null) return null;
            var run = gate.acquire(cancelled);
            if (run == null) return null;
            observationRound = null;
            runningSince = System.currentTimeMillis();
            current = run;
            return run;
        }
    }

    private void release(JobStartGate.Run run, boolean owned) {
        synchronized (gate) {
            if (current != run) return;
            runningSince = 0;
            current = null;
            if (owned) gate.release(run);
        }
    }

    public boolean startAsync(boolean scanOnly, Integer scanLimit, List<JobMatchCandidateEntity> selection,
                              Consumer<JobProgressMessage> callback) {
        if (selection != null && (selection.isEmpty() || scanOnly)) throw new IllegalArgumentException("勾选任务无效");
        var run = reserve(() -> false);
        if (run == null) return false;
        try {
            if (selection != null) resumeMatchService.beginSelection(selection);
            CompletableFuture.runAsync(() -> execute(run, true, scanOnly, null, scanLimit, selection, callback))
                    .exceptionally(failure -> {
                        log.error("{} 任务回调异常：{}", platform, failure.getClass().getSimpleName());
                        return null;
                    });
            return true;
        } catch (RuntimeException | Error failure) {
            release(run, true);
            throw failure;
        }
    }

    public void executeDelivery(Consumer<JobProgressMessage> cb) {
        executeDeliveryWithOptions(false, null, null, cb);
    }

    public int executeDeliveryWithOptions(boolean scan, Integer limit, Integer cap, Consumer<JobProgressMessage> cb,
                                          BooleanSupplier cancelled) {
        return run(scan, limit, cap, null, cb, cancelled);
    }

    public int executeSelectedDelivery(List<JobMatchCandidateEntity> items, Consumer<JobProgressMessage> cb,
                                       BooleanSupplier cancelled) {
        if (items == null || items.isEmpty()) {
            cb.accept(JobProgressMessage.warning(platform, "未选择可投递岗位"));
            return 0;
        }
        return run(false, null, null, items, cb, cancelled);
    }

    private int run(boolean scan, Integer limit, Integer cap, List<JobMatchCandidateEntity> items,
                    Consumer<JobProgressMessage> cb, BooleanSupplier cancelled) {
        // 调用方在交接前已取消时不创建新报告，也不发进度或通知。
        if (cancelled.getAsBoolean()) return 0;
        var run = reserve(cancelled);
        if (run == null) {
            cb.accept(JobProgressMessage.warning(platform, gate.isClosed() ? "工作台正在退出" : "任务已在运行中"));
            return 0;
        }
        return execute(run, run != cancelled, scan, limit, cap, items, cb);
    }

    private int execute(JobStartGate.Run run, boolean owned, boolean scan, Integer limit, Integer cap,
                        List<JobMatchCandidateEntity> items, Consumer<JobProgressMessage> cb) {
        try {
            if (!scan && items == null && !run.getAsBoolean()) {
                String block = resumeMatchService.automaticStartBlock();
                if (block != null) {
                    run.pause(block);
                    cb.accept(JobProgressMessage.warning(platform, block));
                    return 0;
                }
            }
            return runReserved(run, scan, limit, cap, items, cb);
        } finally {
            release(run, owned);
        }
    }

    protected int onBrowser(JobStartGate.Run run, Callable<Integer> work) {
        return playwrightManager.callOnPlaywright(new PlaywrightManager.JobTask<>(
                CandidateRadar.capture(resumeMatchService, run, () -> {
                    // 浏览器线程结束会还原上下文。把本席位的确切轮次留给 finally，绝不查询“最近一轮”。
                    observationRound = CandidateRadar.currentId();
                    return work.call();
                }), run::stop));
    }

    protected String unscoredPreview() {
        return resumeMatchService.unscoredPreview(observationRound, platform);
    }

    protected abstract int runReserved(JobStartGate.Run run, boolean scan, Integer limit, Integer cap,
                                       List<JobMatchCandidateEntity> items, Consumer<JobProgressMessage> callback);
}
