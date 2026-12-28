package com.getjobs.worker.common;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.DeliverySelection;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.application.service.SelectedDeliveryQueue.Reason;
import com.getjobs.worker.utils.PlaywrightUtil;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 只有点击前能退回额度。点击后保留占位，或将已区分的单岗疑点原子转入批末核实。 */
@Slf4j
public final class DeliveryAttempt {
    private DeliveryAttempt() {}

    /** 仅由 BOSS 入口准备阶段抛出；一旦调用点击（包括超时）便不能再退还占位。 */
    public static final class BeforeClick extends RuntimeException {
        public BeforeClick(RuntimeException cause) {
            super("沟通入口尚未点击", cause, false, false);
        }
    }

    /** 仅限已绑定的 BOSS 勾选任务。null、异常、未知弹窗和接管信号不能走这条路径。 */
    public static final class ForReview extends RuntimeException {
        private final Reason reason;
        public ForReview(Reason reason) {
            super(reason.name(), null, false, false);
            this.reason = reason;
        }
    }

    /** 猎聘、前程无忧、智联的单岗入口。无回执、反馈相互冲突或归属不明均保留占位。 */
    public static boolean clickSelected(ResumeMatchService pool, DeliverySafetyGuard guard, JobMatchCandidateEntity row,
                                        BooleanSupplier stopped, BooleanSupplier ready, Page page, Locator button,
                                        BooleanSupplier pageBlocked) {
        var platform = row.getPlatform();
        var rows = List.of(row);
        if (row.getSelectedBatchId() == null) {
            boolean clicked = click(pool, guard, platform, rows, stopped, ready, button::click);
            if (clicked && !guard.isTripped()) PlaywrightUtil.sleep(2);
            return clicked;
        }
        if (button.count() != 1 || !button.isVisible()) {
            guard.tripForHumanTakeover(platform, "未找到唯一的本岗操作入口，未点击，请核对岗位", null);
            return false;
        }
        String entry = button.innerText().strip();
        boolean expectedEntry = "liepin".equals(platform) ? List.of("聊一聊", "立即沟通").contains(entry)
                : List.of("申请职位", "立即投递", "投递简历").contains(entry);
        return perform(pool, guard, platform, rows, stopped, () -> expectedEntry && ready.getAsBoolean()
                && DeliverySelection.matchesTarget(row, page.url())
                && PlatformFeedback.inspect(page, platform) == PlatformFeedback.Signal.CLEAR
                && PlatformFeedback.unchangedEntry(page, button, entry), () -> {
            var popup = new java.util.concurrent.atomic.AtomicBoolean();
            Consumer<Page> opened = ignored -> popup.set(true);
            page.onPopup(opened);
            try {
                button.click();
                if (popup.get() || !DeliverySelection.matchesTarget(row, page.url())) return null;
                var latest = PlatformFeedback.inspect(page, platform);
                var signal = latest;
                boolean clean = PlatformFeedback.unchangedEntry(page, button, entry);
                int repeated = 1;
                // 保留原有两秒观察时间，期间也采样短暂出现的提示，不补点按钮。
                for (int i = 0; i < 5; i++) {
                    if (stopped.getAsBoolean() || Thread.currentThread().isInterrupted() || page.isClosed()) return null;
                    page.waitForTimeout(400);
                    if (popup.get() || page.isClosed() || !DeliverySelection.matchesTarget(row, page.url())) return null;
                    var sample = PlatformFeedback.inspect(page, platform);
                    repeated = sample == latest ? repeated + 1 : 1;
                    latest = sample;
                    signal = PlatformFeedback.merge(signal, sample);
                    clean = clean && PlatformFeedback.unchangedEntry(page, button, entry);
                }
                if (pageBlocked.getAsBoolean() || popup.get() || !DeliverySelection.matchesTarget(row, page.url())
                        || guard.isTripped() || stopped.getAsBoolean()) return null;
                if (signal.explicitRefusal() && clean && signal == latest && repeated >= 2)
                    throw new PlatformFeedback.Refused(signal);
                if (signal == PlatformFeedback.Signal.APPLICATION) {
                    pool.noteSelectedSignal(row, Reason.APPLICATION);
                } else if (signal != PlatformFeedback.Signal.CONTACT) {
                    String reason = signal == PlatformFeedback.Signal.CLEAR
                            ? "点击后未见本岗回执，请在原平台核实" : signal.pauseMessage();
                    guard.tripForHumanTakeover(platform, reason + "，额度已保留", null);
                    return null;
                }
                return Boolean.TRUE;
            } finally {
                page.offPopup(opened);
            }
        }, false, ignored -> {});
    }

    public static boolean click(ResumeMatchService pool, DeliverySafetyGuard guard, String platform,
                                List<JobMatchCandidateEntity> rows, BooleanSupplier stopped,
                                BooleanSupplier ready, Runnable click) {
        return click(pool, guard, platform, rows, stopped, ready, click, null);
    }

    /** 返回值只表示点击调用正常返回。即便为 true，留痕失败时护栏也会暂停余下操作。 */
    public static boolean click(ResumeMatchService pool, DeliverySafetyGuard guard, String platform,
                                List<JobMatchCandidateEntity> rows, BooleanSupplier stopped,
                                BooleanSupplier ready, Runnable click, Runnable afterRecord) {
        return perform(pool, guard, platform, rows, stopped, ready, () -> {
            click.run();
            return Boolean.TRUE;
        }, false, ignored -> {
            if (afterRecord != null) afterRecord.run();
        });
    }

    /** 平台可能在打开沟通入口时就发出系统招呼。一个岗位的入口、正文与附件共用一次占位。 */
    public static <T> boolean perform(ResumeMatchService pool, DeliverySafetyGuard guard, String platform,
                                      List<JobMatchCandidateEntity> rows, BooleanSupplier stopped,
                                      BooleanSupplier ready, Supplier<T> action, boolean repeatChat, Consumer<T> afterRecord) {
        if (stopped.getAsBoolean() || Thread.currentThread().isInterrupted() || guard.isTripped()) return false;
        if (rows.isEmpty() || rows.size() > guard.remainingDeliverySlots()
                || rows.stream().anyMatch(row -> Integer.valueOf(1).equals(row.getDelivered())
                && !(repeatChat && "boss".equals(platform)))) {
            guard.tripForHumanTakeover(platform, "岗位已操作或剩余额度不足，未提交，请重新核对", null);
            return false;
        }
        ResumeMatchService.DeliveryReservation reservation;
        try {
            reservation = java.util.Objects.requireNonNull(repeatChat && "boss".equals(platform)
                    ? pool.reserveRepeatChat(rows) : pool.reserveDelivery(platform, rows));
        } catch (RuntimeException failure) {
            log.warn("{} 预留额度失败：{}", platform, failure.getClass().getSimpleName());
            guard.tripForHumanTakeover(platform, "额度不足或本机记录不可用，未点击，请核实额度", null);
            return false;
        }

        boolean attempted = false;
        boolean clicked = false;
        boolean selectedBoss = "boss".equals(platform) && rows.size() == 1 && rows.getFirst().getSelectedBatchId() != null;
        try {
            boolean readyNow = ready.getAsBoolean();
            // 受理后可能切换服务商。只有已绑定本人核对批次的岗位可在无密钥时继续。
            String aiBlock = readyNow && rows.getFirst().getSelectedBatchId() == null ? pool.automaticAiBlock() : null;
            if (aiBlock != null) {
                guard.tripForHumanTakeover(platform, aiBlock, null);
                return false;
            }
            if (!readyNow || pool.takeoverBlock() != null || stopped.getAsBoolean()
                    || guard.isTripped() || Thread.currentThread().isInterrupted()) {
                guard.tripForHumanTakeover(platform, "岗位、勾选或任务状态已变化，未点击，请重新核对", null);
                return false;
            }
            attempted = true;
            T result;
            try {
                result = action.get();
            } catch (BeforeClick notStarted) {
                if (!selectedBoss) throw notStarted;
                attempted = false;
                if (notStarted.getCause() != null)
                    log.warn("沟通入口准备中断：{}", notStarted.getCause().getClass().getSimpleName());
                guard.tripForHumanTakeover(platform, "沟通前状态已变化，未点击，请重新核对", null);
                return false;
            } catch (PlatformFeedback.Refused refusal) {
                if (rows.size() != 1 || rows.getFirst().getSelectedBatchId() == null
                        || stopped.getAsBoolean() || guard.isTripped() || Thread.currentThread().isInterrupted())
                    throw refusal;
                guard.recordDeliverySuccess(); // 同步本轮已用额度，不写入操作成功标记。
                pool.finishRefused(reservation.id(), refusal.reason);
                return false;
            }
            if (result == null) {
                guard.tripForHumanTakeover(platform, "沟通入口已尝试，后续发送未确认，额度已保留，请在原平台核实", null);
                return false;
            }
            clicked = true;
            boolean recorded = true;
            for (var row : rows) {
                if (selectedBoss) guard.recordDeliveryAttemptAt(System.currentTimeMillis());
                else guard.recordDeliverySuccess();
                if (!Integer.valueOf(1).equals(row.getDelivered()) && !pool.markCandidateAction(row)) recorded = false;
            }
            if (!recorded) throw new IllegalStateException("本机岗位记录未写入");
            afterRecord.accept(result);
            if (!guard.isTripped()) {
                pool.finishDelivery(reservation.id());
                if (selectedBoss) guard.confirmRecordedAttempt();
            }
        } catch (ForReview review) {
            try {
                if (!attempted || !selectedBoss || Thread.currentThread().isInterrupted()
                        || stopped.getAsBoolean() || guard.isTripped() || pool.takeoverBlock() != null)
                    throw new IllegalStateException("不允许结转本次操作");
                pool.deferDelivery(reservation.id(), review.reason, rows.getFirst());
                if (!clicked) guard.recordDeliveryAttemptAt(System.currentTimeMillis());
                log.info("BOSS 本岗待集中核实（{}），已保留额度，不会重试", review.reason);
            } catch (org.springframework.dao.OptimisticLockingFailureException changed) {
                guard.tripForHumanTakeover(platform, "岗位、材料或本批记录已变化，保留占位，请核实后再继续", null);
            } catch (RuntimeException unsafe) {
                log.warn("单岗结转未完成：{}", unsafe.getClass().getSimpleName());
                guard.tripForHumanTakeover(platform, "无法安全记录待核实岗位，保留占位，已暂停本批", null);
            }
            return false;
        } catch (RuntimeException failure) {
            log.warn("{} 操作中断：{}", platform, failure.getClass().getSimpleName());
            String reason = !attempted ? "无法核对岗位，未点击"
                    : clicked ? "已点击但记录失败，额度已保留，请在原平台核实"
                    : "点击结果不明，额度已保留，请在原平台核实，勿重复提交";
            guard.tripForHumanTakeover(platform, reason, null);
        } finally {
            if (!attempted) {
                try {
                    pool.cancelBeforeClick(reservation);
                } catch (RuntimeException failure) {
                    log.warn("{} 未点击，但额度退回失败：{}", platform, failure.getClass().getSimpleName());
                    guard.tripForHumanTakeover(platform, "未点击但占位未能解除，请核实本机记录", null);
                }
            }
        }
        return clicked;
    }
}
