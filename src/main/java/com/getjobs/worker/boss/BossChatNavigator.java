package com.getjobs.worker.boss;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.DeliverySelection;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.worker.common.DeliverySafetyGuard;
import com.getjobs.worker.common.PlatformFeedback;
import com.microsoft.playwright.JSHandle;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 岗位详情 → 已沟通确认框 → 聊天页。不在此处输入或发送消息。 */
@Slf4j
final class BossChatNavigator implements AutoCloseable {
    static final String INPUT = "div#chat-input.chat-input[contenteditable='true']:visible, textarea.input-area:visible";
    // 首聊的入口本身可能发出招呼。消息列表内的待发送占位（包括尚无尺寸的图片）也算迹象，不读消息正文。
    private static final String SENT_MARKS = ".message-item.item-myself, .message-send, .send-success, .greet-boss-dialog";
    private static final String SENDING_IN_THREAD =
            ":is(.chat-record, .chat-message .im-list) :is(.item-myself, .sending, .send-progress, .send-fail, .send-error)";
    private static final String OUTGOING = ":is(" + SENT_MARKS + "):visible, " + SENDING_IN_THREAD;
    // evaluateHandle 中使用标准 CSS，不混入 Playwright 的 :visible 扩展。
    private static final String CONTACT_SIGNAL_ELEMENTS =
            ".message-item.item-myself, .message-send, .send-success, .greet-boss-dialog, "
                    + ".chat-record .item-myself, .chat-record .sending, .chat-record .send-progress, "
                    + ".chat-record .send-fail, .chat-record .send-error, "
                    + ".chat-message .im-list .item-myself, .chat-message .im-list .sending";
    private static final String EXISTING_CHAT = INPUT + ", .chat-window:visible, .chat-record:visible, "
            + ".chat-message .im-list:visible, " + OUTGOING;
    private static final String CURRENT_JOB = ".chat-header a[href*='/job_detail/']:visible, "
            + ".chat-position a[href*='/job_detail/']:visible, .chat-job a[href*='/job_detail/']:visible";
    // 2026-10-21 从真实 Boss 页面 DOM 采集确认：两个沟通入口都可能出现此通知框。
    static final String GREET_CONFIRM = ".greet-boss-dialog:visible .greet-boss-footer a.sure-btn";
    // 先定位可见的“留在此页”，再取同时包含两个按钮的最近共同祖先。
    // 排除 body/html，不能退化为全页面点击同名的岗位按钮。
    static final String STAY = ":text-is('留在此页'):visible";
    static final String CONFIRM_CONTAINER =
            "xpath=ancestor::*[not(self::body or self::html) and .//*[normalize-space(.)='继续沟通']][1]";

    record Chat(Page page, Locator input, boolean repeat, boolean platformGreetingSent) {
        Chat(Page page, Locator input, boolean repeat) {
            this(page, input, repeat, false);
        }
    }

    private final Page origin;
    private final List<Page> popups = new ArrayList<>();
    private final Map<Page, JSHandle> firstContactSignals = new IdentityHashMap<>();
    private final Consumer<Page> popupListener = this::trackPopup;
    private boolean firstContactObservationEnabled;
    private boolean observationLost;
    private JobMatchCandidateEntity selected;
    private DeliverySafetyGuard guard;

    void monitorSelection(JobMatchCandidateEntity row, DeliverySafetyGuard safety) {
        selected = row;
        guard = safety;
    }

    BossChatNavigator(Page origin) {
        this.origin = origin;
        origin.onPopup(popupListener);
    }

    private static boolean stopped(Supplier<Boolean> stop) {
        return Thread.currentThread().isInterrupted() || (stop != null && Boolean.TRUE.equals(stop.get()));
    }

    Chat open(Locator button, boolean repeat, boolean allowRepeat, Supplier<Boolean> stop, long timeoutMs) {
        if (timeoutMs <= 0 || (repeat && !allowRepeat) || stopped(stop)) return null;
        if (selected != null && !readyForSelectedEntry(button, repeat)) {
            guard.tripForHumanTakeover("boss", "沟通入口或会话无法唯一绑定本岗位，请本人核实", null);
            return null;
        }
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        String entryUrl = origin.url();
        // 首聊必须在点击入口前开始观察；否则入口同步发出的消息会在监听器安装前丢失。
        firstContactObservationEnabled = !repeat;
        if (!repeat) {
            watchFirstContact(origin);
            if (contactSignalDetected()) {
                tripForFirstContactReview();
                return null;
            }
        }
        try {
            if (!repeat) {
                // 观察窗口从入口点击前开始，但只有真正点击此按钮之后的新反馈才可能是本次回执。
                button.evaluate("""
                        (button, flag) => window.addEventListener('click', event => {
                          flag.clicked = event.isTrusted && event.composedPath().includes(button)
                            && button.innerText.trim() === '立即沟通' && !flag.seen;
                        }, {capture: true, once: true})
                        """, firstContactSignals.get(origin));
            }
            if (stopped(stop)) return null;
            button.click(new Locator.ClickOptions().setTimeout(Math.min(timeoutMs, 5_000)));
        } catch (PlaywrightException navigationError) {
            log.warn("沟通入口点击结果不明，暂停后续操作：{}", navigationError.getClass().getSimpleName());
            return null;
        }
        // 仅授权跟进可在首秒点击确认框。首聊始终只读核对代发迹象，不能随首秒窗口结束而停止检查。
        long confirmationDeadline = Math.min(deadline, System.nanoTime() + 1_000_000_000L);
        Page confirmationPage = null;
        String confirmationUrl = null;
        boolean confirmed = false;
        while (System.nanoTime() < deadline) {
            if (stopped(stop)) return null;
            List<Page> candidates = new ArrayList<>(popups);
            if (candidates.stream().allMatch(Page::isClosed)) candidates.add(origin);
            for (Page candidate : candidates) {
                if (candidate.isClosed()) continue;
                try {
                    Locator confirmation = repeat && !confirmed && System.nanoTime() < confirmationDeadline
                            ? findConfirmation(candidate) : null;
                    // 平台明确新增“已向 BOSS 发送消息”时，入口已经完成首聊；不再输入或补发，直接把本岗记为已发起。
                    if (!repeat && newlySentGreeting(candidate, entryUrl)) {
                        origin.waitForTimeout(350);
                        if (!stopped(stop) && newlySentGreeting(candidate, entryUrl))
                            return new Chat(candidate, null, false, true);
                        tripForFirstContactReview();
                        return null;
                    }
                    // 读取确认框期间本人也可能接管；此时不再查询页面或点击下一步。
                    if (stopped(stop) || pauseForOutgoing(candidate, repeat)) return null;
                    if (selected != null) {
                        var signal = PlatformFeedback.inspect(candidate, "boss");
                        // 原站可能已自动发过招呼。定向任务不能据此再点“继续沟通”并补发一遍。
                        if (signal != PlatformFeedback.Signal.CLEAR || confirmation != null) {
                            // 仅入口阶段、原详情页、无弹出窗口、无会话、无已发迹象的明确拒绝才可跳过。
                            if (signal.explicitRefusal() && confirmation == null && !confirmed && !repeat && candidate == origin
                                    && entryUrl.equals(origin.url()) && popups.isEmpty()
                                    && PlatformFeedback.unchangedEntry(origin, button, "立即沟通")) {
                                origin.waitForTimeout(350);
                                if (!stopped(stop) && !pauseForOutgoing(origin, repeat)
                                        && signal == PlatformFeedback.inspect(origin, "boss")
                                        && PlatformFeedback.unchangedEntry(origin, button, "立即沟通") && popups.isEmpty()
                                        && entryUrl.equals(origin.url()) && DeliverySelection.matchesTarget(selected, origin.url()))
                                    throw new PlatformFeedback.Refused(signal);
                            }
                            guard.tripForHumanTakeover("boss", signal.pauseMessage() + "，沟通入口已尝试，额度已保留", null);
                            return null;
                        }
                    }
                    if (confirmation != null) {
                        if (!confirmed) {
                            confirmationPage = candidate;
                            confirmationUrl = candidate.url();
                            // 每次只点击一次；弹框仍在或跳转未完成时继续等待，不能发送。
                            confirmed = true;
                            long remainingMs = (confirmationDeadline - System.nanoTime()) / 1_000_000L;
                            if (remainingMs <= 0 || stopped(stop)) return null;
                            try {
                                confirmation.click(new Locator.ClickOptions().setTimeout(remainingMs));
                            } catch (PlaywrightException clickError) {
                                log.warn("弹框确认未在1秒检测窗口内完成，跳过当前岗位");
                                return null;
                            }
                            log.info("已点击已沟通确认框内的【继续沟通】，等待聊天页跳转");
                        }
                        continue;
                    }
                    if (confirmed && candidate == confirmationPage && candidate.url().equals(confirmationUrl)) {
                        continue;
                    }
                    // 详情页可能先画出占位输入框再切到真正聊天页。锚点或查询参数变化不算离开原岗位。
                    if (repeat && candidate == origin && (candidate.url().equals(entryUrl)
                            || selected != null && DeliverySelection.matchesTarget(selected, candidate.url()))) continue;
                    // 每轮新建定位器，避免导航后继续使用旧 frame 的输入框。
                    Locator input = candidate.locator(INPUT);
                    int count = input.count();
                    if (selected != null && (count > 1 || popups.size() > 1)) return null;
                    if (count == 1 && input.isEditable(new Locator.IsEditableOptions().setTimeout(500))) {
                        if (selected != null && !boundToSelection(candidate)) return null;
                        if (!repeat) {
                            watchFirstContact(candidate);
                        }
                        return new Chat(candidate, input, repeat);
                    }
                } catch (PlaywrightException navigationError) {
                    if (!repeat) {
                        observationLost = true;
                        log.warn("首聊页面无法继续核实：{}", navigationError.getClass().getSimpleName());
                        tripForFirstContactReview();
                        return null;
                    }
                    if (selected != null) return null;
                    log.debug("聊天页正在切换，继续等待：{}", navigationError.getClass().getSimpleName());
                }
            }
            Page pump = !origin.isClosed() ? origin : popups.stream().filter(p -> !p.isClosed()).findFirst().orElse(null);
            if (pump == null) return null;
            try {
                pump.waitForTimeout(100);
            } catch (PlaywrightException navigationError) {
                log.debug("等待聊天页时页面已切换：{}", navigationError.getMessage());
            }
        }
        log.warn("等待聊天页超时，未点击文字发送；请核实平台是否已打招呼");
        return null;
    }

    /**
     * 首聊点击前即监听原页和本次会话。短暂的代发提示消失后也不能再发送。
     * 首个信号的节点引用只在当前文档内用于核对反馈层；后续冲突使回执失效，不收集聊天内容。
     */
    private void trackPopup(Page popup) {
        popups.add(popup);
        if (firstContactObservationEnabled) watchFirstContact(popup);
    }

    private void watchFirstContact(Page page) {
        if (!firstContactObservationEnabled || firstContactSignals.containsKey(page)) return;
        if (page == null || page.isClosed()) {
            observationLost = true;
            return;
        }
        try {
            JSHandle signal = page.evaluateHandle("""
                ({selector, feedback}) => {
                  const root = document.documentElement;
                  const notice = text => /^(已向\\s*BOSS\\s*发送消息|留在此页|发送成功|已发送)$/i.test(text.trim());
                  const visible = node => {
                    if (!node || !node.isConnected || node.nodeType !== Node.ELEMENT_NODE) return false;
                    const style = getComputedStyle(node);
                    return style.display !== 'none' && style.visibility !== 'hidden' && node.getClientRects().length > 0;
                  };
                  const ignored = node => node.closest(
                    'textarea,input,[contenteditable=true],.message-content,.job-sec-text,.job-detail');
                  const noticeText = text => {
                    const parent = text && text.parentElement;
                    return !!parent && !ignored(parent) && visible(parent)
                      && !!parent.closest('strong,b,p,span,h3,[role=alert],[role=status],.toast,.el-message,.ant-message-notice')
                      && notice(text.data);
                  };
                  const directNotice = node => {
                    if (!visible(node) || ignored(node)) return false;
                    return [...node.childNodes].filter(child => child.nodeType === Node.TEXT_NODE)
                      .some(noticeText);
                  };
                  const existingNotice = () => [...document.querySelectorAll(
                    'strong,b,p,span,h3,[role=alert],[role=status],.toast,.el-message,.ant-message-notice')].some(directNotice);
                  const hasSignal = () => [...document.querySelectorAll(selector)].some(visible) || existingNotice();
                  const flag = { seen: hasSignal(), clicked: false, feedbackChanges: 0, root };
                  const hasFeedback = node => node.nodeType === Node.ELEMENT_NODE
                    && (node.matches(feedback) || node.querySelector(feedback));
                  const introduced = node => {
                    if (node.nodeType === Node.TEXT_NODE) return notice(node.data);
                    if (node.nodeType !== Node.ELEMENT_NODE) return false;
                    if (node.matches(selector) && visible(node)) return true;
                    if (node.querySelector(selector) && [...node.querySelectorAll(selector)].some(visible)) return true;
                    if (directNotice(node)) return true;
                    const labels = document.createTreeWalker(node, NodeFilter.SHOW_TEXT);
                    while (labels.nextNode()) {
                      const text = labels.currentNode;
                      if (noticeText(text)) return true;
                    }
                    return false;
                  };
                  const observer = new MutationObserver(changes => {
                    for (const change of changes) {
                      // 两次核对之间闪现的冲突弹层，或回执被替换后恢复，也不能当作稳定回执。
                      const target = change.target.nodeType === Node.ELEMENT_NODE ? change.target : change.target.parentElement;
                      if (target?.closest(feedback) || [...change.addedNodes, ...change.removedNodes].some(hasFeedback))
                        flag.feedbackChanges++;
                      if (change.type === 'childList' ? [...change.addedNodes].some(introduced)
                          : change.type === 'characterData' ? noticeText(change.target)
                          : change.target.nodeType === Node.ELEMENT_NODE && change.target.matches(selector)) {
                        flag.additions = !flag.seen && flag.clicked && change.type === 'childList'
                          ? [...change.addedNodes] : null;
                        flag.seen = true;
                        if (!flag.additions) {
                          observer.disconnect();
                          break;
                        }
                      }
                    }
                  });
                  observer.observe(document.documentElement, {subtree: true, childList: true, characterData: true,
                      attributes: true, attributeFilter: ['class', 'style', 'hidden', 'aria-hidden']});
                  return flag;
                }
                """, Map.of("selector", CONTACT_SIGNAL_ELEMENTS, "feedback", PlatformFeedback.BOSS_FEEDBACK_ELEMENTS));
            if (signal == null) {
                observationLost = true;
                log.warn("首聊观察器返回空句柄，暂停当前岗位");
                return;
            }
            firstContactSignals.put(page, signal);
        } catch (PlaywrightException error) {
            observationLost = true;
            log.warn("首聊观察器无法安装，暂停当前岗位：{}", error.getClass().getSimpleName());
        }
    }

    private boolean newlySentGreeting(Page page, String entryUrl) {
        // 回执可以没有输入框。仅允许原岗位、同一文档、没有任何弹出页或冲突会话的情况。
        if (page != origin || page.isClosed() || !entryUrl.equals(page.url()) || observationLost || !popups.isEmpty()
                || firstContactSignals.size() != 1 || Boss.extractEncryptId(entryUrl) == null) return false;
        var flag = firstContactSignals.get(origin);
        if (flag == null || !Boolean.TRUE.equals(flag.evaluate(
                "s => !!s.additions && s.root === document.documentElement && s.root.isConnected"))) return false;
        if (selected != null && !DeliverySelection.matchesTarget(selected, entryUrl)
                || page.locator(INPUT).count() > 1 || page.locator(CURRENT_JOB).count() != 0
                || page.locator(".message-item.item-myself:visible, .message-send:visible, .send-success:visible, "
                + SENDING_IN_THREAD).count() != 0) return false;
        return PlatformFeedback.bossGreetingSent(page, flag) && popups.isEmpty() && entryUrl.equals(page.url());
    }

    /** 只有本次入口确实是已授权的「继续沟通」，才允许把已有本人消息视为历史。 */
    boolean pauseForOutgoing(Page page, boolean repeat) {
        if (repeat) return false;
        boolean signaled = contactSignalDetected();
        if (!signaled && !outgoingOrUnclear(page) && (page == origin || !outgoingOrUnclear(origin)))
            return false;
        tripForFirstContactReview();
        return true;
    }

    private void tripForFirstContactReview() {
        if (guard == null) return;
        String reason = observationLost ? "首聊页面切换或观察中断，无法确认是否已发送"
                : "首聊出现本人消息、发送迹象或无法确认的反馈";
        guard.tripForHumanTakeover("boss", reason + "，未补发，额度已保留，请核实聊天记录", null);
    }

    private boolean contactSignalDetected() {
        if (observationLost || firstContactSignals.isEmpty()) return true;
        for (JSHandle flag : new ArrayList<>(firstContactSignals.values())) {
            try {
                Object state = flag.evaluate("s => !s || !s.root || document.documentElement !== s.root || !s.root.isConnected"
                        + " ? 'lost' : (s.seen ? 'seen' : 'clear')");
                if (!"clear".equals(state)) {
                    observationLost = "lost".equals(state);
                    return true;
                }
            } catch (PlaywrightException error) {
                observationLost = true;
                log.warn("首聊页面观察证据丢失，暂停当前岗位：{}", error.getClass().getSimpleName());
                return true;
            }
        }
        return false;
    }

    private boolean outgoingOrUnclear(Page page) {
        // 不带固定样式的双按钮提示也可能在输入过程中才出现，包括在聊天弹窗背后的原页。
        if (page.isClosed() || findConfirmation(page) != null || page.locator(OUTGOING).count() != 0) return true;
        if (selected != null) return false;
        var signal = PlatformFeedback.inspect(page, "boss");
        if (signal == PlatformFeedback.Signal.CLEAR) return false;
        if (guard != null) guard.tripForHumanTakeover("boss", signal.pauseMessage() + "，沟通入口已尝试，额度已保留", null);
        return true;
    }

    boolean readyForSelectedEntry(Locator button, boolean repeat) {
        return popups.isEmpty() && !origin.isClosed() && DeliverySelection.matchesTarget(selected, origin.url())
                && button.count() == 1 && button.isVisible() && !button.isDisabled()
                && (repeat ? "继续沟通" : "立即沟通").equals(button.innerText().strip())
                && origin.locator(EXISTING_CHAT).count() == 0 && findConfirmation(origin) == null
                && PlatformFeedback.inspect(origin, "boss") == PlatformFeedback.Signal.CLEAR;
    }

    /** 仅信任本岗新打开的唯一会话；跳转聊天页时还须有指回本岗的当前职位链接。 */
    boolean boundToSelection(Page page) {
        if (page.isClosed() || !ResumeMatchService.isAllowedPlatformJobUrl("boss", page.url())
                || page.locator(INPUT).count() != 1) return false;
        if (page == origin) {
            if (!popups.isEmpty()) return false;
        } else if (popups.size() != 1 || popups.getFirst() != page || origin.isClosed()
                || !DeliverySelection.matchesTarget(selected, origin.url()) || origin.locator(EXISTING_CHAT).count() != 0
                || PlatformFeedback.inspect(origin, "boss") != PlatformFeedback.Signal.CLEAR) {
            return false;
        }
        var link = page.locator(CURRENT_JOB);
        boolean detail = DeliverySelection.matchesTarget(selected, page.url());
        if (!detail && !"/web/geek/chat".equals(java.net.URI.create(page.url()).getPath())) return false;
        if (link.count() == 0) return detail && page == origin;
        return link.count() == 1 && link.evaluate("el => el.href") instanceof String href
                && DeliverySelection.matchesTarget(selected, href);
    }

    private Locator findConfirmation(Page page) {
        Locator greetConfirm = page.locator(GREET_CONFIRM);
        if (greetConfirm.count() == 1 && greetConfirm.isVisible()
                && "继续沟通".equals(greetConfirm.textContent().trim())) return greetConfirm;
        Locator stays = page.locator(STAY);
        for (int i = 0; i < stays.count(); i++) {
            Locator container = stays.nth(i).locator(CONFIRM_CONTAINER);
            Locator confirm = container.getByText("继续沟通", new Locator.GetByTextOptions().setExact(true));
            if (confirm.count() == 1 && confirm.isVisible()) return confirm;
        }
        return null;
    }

    @Override
    public void close() {
        origin.offPopup(popupListener);
        for (JSHandle signal : new ArrayList<>(firstContactSignals.values())) {
            if (signal == null) continue;
            try {
                signal.dispose();
            } catch (PlaywrightException error) {
                log.debug("释放首聊观察器失败：{}", error.getMessage());
            }
        }
        // 只清理由当前岗位点击产生的新窗口，不影响其他招聘平台标签页。
        for (Page popup : popups) closePage(popup);
        closePage(origin);
    }

    private void closePage(Page page) {
        try {
            if (!page.isClosed()) page.close();
        } catch (PlaywrightException error) {
            log.debug("关闭本轮聊天页失败：{}", error.getMessage());
        }
    }
}
