package com.getjobs.worker.boss;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.DeliverySelection;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.application.service.SelectedDeliveryQueue.Reason;
import com.getjobs.worker.common.DeliveryAttempt;
import com.getjobs.worker.common.DeliverySafetyGuard;
import com.getjobs.worker.common.PlatformFeedback;
import com.microsoft.playwright.Frame;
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
    private static final String OWN_MESSAGE = ".message-item.item-myself, .message-send, .send-success";
    private static final String SENT_MARKS = OWN_MESSAGE + ", .greet-boss-dialog";
    private static final String THREAD = ":is(.chat-record, .chat-message .im-list)";
    private static final String SEND_STATE = ":is(.item-myself, .sending, .send-progress, .send-fail, .send-error)";
    private static final String SENDING_IN_THREAD = THREAD + " " + SEND_STATE;
    private static final String OUTGOING = ":is(" + SENT_MARKS + "):visible, " + SENDING_IN_THREAD;
    // evaluateHandle 中使用标准 CSS，不混入 Playwright 的 :visible 扩展。
    private static final String CONTACT_SIGNAL_ELEMENTS = SENT_MARKS + ", " + SENDING_IN_THREAD;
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
    private final Map<Page, JSHandle> observations = new IdentityHashMap<>();
    private final Consumer<Page> popupListener = this::trackPopup;
    private final Consumer<Frame> navigationListener = this::observeNavigation;
    private boolean observing;
    private boolean observationLost;
    private boolean observationRisk;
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

    private String prepareEntry(Locator button, boolean repeat, boolean allowRepeat, Supplier<Boolean> stop, long timeoutMs) {
        if (timeoutMs <= 0 || (repeat && !allowRepeat) || stopped(stop)) return null;
        if (selected != null && !readyForSelectedEntry(button, repeat)) return null;
        String entryUrl = origin.url();
        // 首聊必须在点击入口前开始观察；否则入口同步发出的消息会在监听器安装前丢失。
        observing = !repeat || selected != null;
        if (observing) watchConversation(origin);
        if (!repeat && contactSignalDetected()) {
            if (guard != null) guard.tripForHumanTakeover("boss", observationLost
                    ? "沟通前会话观察中断，未点击，请本人核实" : "沟通前已见发出迹象，未点击，请本人核实", null);
            return null;
        }
        if (selected != null && !feedbackIntact(origin, true)) return null;
        if (!repeat) {
            // 观察窗口从入口点击前开始，但只有真正点击此按钮之后的新反馈才可能是本次回执。
            button.evaluate("""
                    (button, flag) => window.addEventListener('click', event => {
                      flag.clicked = event.isTrusted && event.composedPath().includes(button)
                        && button.innerText.trim() === '立即沟通' && !flag.seen;
                    }, {capture: true, once: true})
                    """, observations.get(origin));
        }
        return stopped(stop) ? null : entryUrl;
    }

    Chat open(Locator button, boolean repeat, boolean allowRepeat, Supplier<Boolean> stop, long timeoutMs) {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        boolean batch = selectedBatch();
        String entryUrl;
        try {
            entryUrl = prepareEntry(button, repeat, allowRepeat, stop, timeoutMs);
        } catch (RuntimeException failure) {
            if (batch) throw new DeliveryAttempt.BeforeClick(failure);
            throw failure;
        }
        if (entryUrl == null) {
            if (batch) throw new DeliveryAttempt.BeforeClick(null);
            return null;
        }
        try {
            button.click(new Locator.ClickOptions().setTimeout(Math.min(timeoutMs, 5_000)));
        } catch (PlaywrightException navigationError) {
            log.warn("沟通入口点击结果不明，暂停后续操作：{}", navigationError.getClass().getSimpleName());
            if (canDeferCurrentReview(origin)) throw new DeliveryAttempt.ForReview(Reason.ENTRY_UNVERIFIED);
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
                    if (selected != null && !feedbackIntact(candidate, false)) return null;
                    if (selected != null && !currentJobLinkMatches(candidate, true)) {
                        guard.tripForHumanTakeover("boss", "沟通页面已切换岗位或职位链接不唯一，额度已保留，请在原平台核实", null);
                        return null;
                    }
                    Locator confirmation = repeat && !confirmed && System.nanoTime() < confirmationDeadline
                            ? findConfirmation(candidate) : null;
                    // 平台已代发时绝不输入文字。是否能按设置补图，交给独立的会话核对。
                    if (!repeat && newlySentGreeting(candidate, entryUrl)) {
                        origin.waitForTimeout(350);
                        if (!stopped(stop) && newlySentGreeting(candidate, entryUrl))
                            return new Chat(candidate, null, false, true);
                        tripForFirstContactReview();
                        return null;
                    }
                    // 读取确认框期间本人也可能接管；此时不再查询页面或点击下一步。
                    if (stopped(stop)) return null;
                    // 本人消息可能早于输入框或岗位链接。仅等待可核实的绑定，期间绝不输入或点击。
                    if (!repeat && selectedBatch() && candidate == origin && !observationLost && popups.isEmpty()
                            && cleanObservation(candidate, true) && candidate.locator(CURRENT_JOB).count() == 0
                            && (entryUrl.equals(candidate.url()) && candidate.locator(INPUT).count() == 0
                                || waitingForJobLink(candidate) && candidate.locator(INPUT).count() <= 1)
                            && PlatformFeedback.inspect(candidate, "boss") == PlatformFeedback.Signal.CLEAR
                            && findConfirmation(candidate) == null) continue;
                    if (pauseForOutgoing(candidate, repeat)) return null;
                    if (selected != null) {
                        var signal = PlatformFeedback.inspect(candidate, "boss");
                        // “已沟通过”是历史确认；“已向 BOSS 发送消息”是本次代发，两者不可混用。
                        boolean knownRepeat = confirmation != null && repeat && allowRepeat && candidate == origin
                                && entryUrl.equals(origin.url()) && authorizedRepeatDialog(confirmation, signal);
                        if (!knownRepeat && (signal != PlatformFeedback.Signal.CLEAR || confirmation != null)) {
                            // 仅入口阶段、原详情页、无弹出窗口、无会话、无已发迹象的明确拒绝才可跳过。
                            if (signal.explicitRefusal() && confirmation == null && !confirmed && !repeat && candidate == origin
                                    && entryUrl.equals(origin.url()) && popups.isEmpty()
                                    && PlatformFeedback.unchangedEntry(origin, button, "立即沟通")) {
                                origin.waitForTimeout(350);
                                if (!stopped(stop) && !pauseForOutgoing(origin, repeat)
                                        && signal == PlatformFeedback.inspect(origin, "boss")
                                        && PlatformFeedback.unchangedEntry(origin, button, "立即沟通")
                                        && entryUrl.equals(origin.url()) && DeliverySelection.matchesTarget(selected, origin.url())
                                        && feedbackIntact(origin, false) && popups.isEmpty())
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
                            if (remainingMs <= 0 || stopped(stop)
                                    || selected != null && !acceptKnownDialog(candidate, confirmation)) return null;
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
                        if (selected != null) {
                            // 先等缺失的链接，再做最终绑定。反过来查会把两次读取间刚出现的正确链接误判成错岗。
                            if (waitingForJobLink(candidate)) continue;
                            if (!boundToSelection(candidate)) return null;
                        }
                        if (!repeat) watchConversation(candidate);
                        return new Chat(candidate, input, repeat);
                    }
                } catch (PlaywrightException navigationError) {
                    if (!repeat) {
                        observationLost = true;
                        log.warn("首聊页面无法继续核实：{}", navigationError.getClass().getSimpleName());
                        if (canDeferCurrentReview(candidate)) throw new DeliveryAttempt.ForReview(Reason.ENTRY_UNVERIFIED);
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
        if (selectedBatch() && !stopped(stop) && !observationLost && entryUrl.equals(origin.url())
                && readyForSelectedEntry(button, repeat) && (repeat || cleanObservation(origin, false)) && feedbackIntact(origin, true))
            throw new DeliveryAttempt.ForReview(Reason.ENTRY_UNVERIFIED);
        if (!stopped(stop) && canDeferCurrentReview(origin))
            throw new DeliveryAttempt.ForReview(Reason.ENTRY_UNVERIFIED);
        log.warn("等待聊天页超时，未点击文字发送；请核实平台是否已打招呼");
        return null;
    }

    /**
     * 首聊点击前即监听原页和本次会话。短暂的代发提示消失后也不能再发送。
     * 首个信号的节点引用只在当前文档内用于核对反馈层；后续冲突使回执失效，不收集聊天内容。
     */
    private void trackPopup(Page popup) {
        popups.add(popup);
        if (observing) watchConversation(popup);
    }

    // 同文档跳转也可能进入验证页后立即返回。只读事件中的主框架地址，不在回调中操作网页。
    private void observeNavigation(Frame frame) {
        if (frame.parentFrame() == null && DeliverySafetyGuard.detectPageRiskAnomaly("boss", frame.url(), null, null) != null) {
            observationLost = true;
            observationRisk = true;
        }
    }

    private void watchConversation(Page page) {
        if (!observing || observations.containsKey(page)) return;
        if (page == null || page.isClosed()) {
            observationLost = true;
            return;
        }
        try {
            JSHandle signal = page.evaluateHandle("""
                ({selector, ownMessage, thread, sendState, feedback, prompts, selectedBatch}) => {
                  const readPrompt = %s;
                  const root = document.documentElement;
                  const explicitGreeting = text => /^已向\\s*BOSS\\s*发送消息$/i.test(text.trim());
                  const notice = text => explicitGreeting(text) || /^(留在此页|发送成功|已发送)$/.test(text.trim());
                  const visible = node => {
                    if (!node || !node.isConnected || node.nodeType !== Node.ELEMENT_NODE) return false;
                    const style = getComputedStyle(node);
                    return style.display !== 'none' && style.visibility !== 'hidden' && node.getClientRects().length > 0;
                  };
                  // 弹层与即时检查的 :visible 对齐：空白状态栏没有面积，display:contents 要看实际子内容。
                  // 本人消息占位仍按上面的宽口径观察，不能因图片还没尺寸就漏掉。
                  const hasArea = rect => rect.width > 0 && rect.height > 0;
                  const visibleLayer = node => {
                    if (node.nodeType === Node.TEXT_NODE) {
                      const range = document.createRange();
                      range.selectNodeContents(node);
                      return getComputedStyle(node.parentElement).visibility === 'visible' && hasArea(range.getBoundingClientRect());
                    }
                    if (node.nodeType !== Node.ELEMENT_NODE) return false;
                    const style = getComputedStyle(node);
                    if (style.display === 'contents') return [...node.childNodes].some(visibleLayer);
                    return style.visibility === 'visible' && hasArea(node.getBoundingClientRect());
                  };
                  const ignored = node => node.closest(
                    'textarea,input,[contenteditable=true],.message-content,.job-sec-text,.job-detail');
                  const noticeText = (text, previous) => {
                    const parent = text && text.parentElement;
                    return !!parent && !ignored(parent) && (!parent.isConnected || visible(parent))
                      && !!parent.closest('strong,b,p,span,h3,[role=alert],[role=status],.toast,.el-message,.ant-message-notice')
                      && (notice(text.data) || !!previous && notice(previous));
                  };
                  const directNotice = node => {
                    if (!visible(node) || ignored(node)) return false;
                    return [...node.childNodes].filter(child => child.nodeType === Node.TEXT_NODE)
                      .some(text => noticeText(text));
                  };
                  const greetingReceipt = node => {
                    if (node?.nodeType === Node.TEXT_NODE) return greetingReceipt(node.parentElement);
                    if (!node || node.nodeType !== Node.ELEMENT_NODE) return null;
                    const elements = [node, ...node.querySelectorAll(
                      '.greet-boss-dialog, [role=alert], [role=status], .toast, .el-message, .ant-message-notice')];
                    for (const element of elements) {
                      if (!visible(element) || ignored(element) || element.closest('.message-item,' + thread)) continue;
                      if (element.matches('.greet-boss-dialog')) {
                        const headings = [...element.querySelectorAll('.greet-boss-header h3')];
                        if (headings.length === 1 && visible(headings[0]) && explicitGreeting(headings[0].innerText)) return element;
                      } else if (element.matches('[role=alert],[role=status],.toast,.el-message,.ant-message-notice')
                          && explicitGreeting(element.innerText)) return element;
                    }
                    return null;
                  };
                  const existingNotice = () => [...document.querySelectorAll(
                    'strong,b,p,span,h3,[role=alert],[role=status],.toast,.el-message,.ant-message-notice')].some(directNotice);
                  const hasSignal = () => [...document.querySelectorAll(selector)].some(visible) || existingNotice();
                  const flag = { seen: hasSignal(), clicked: false, own: false, selectedBatch,
                    platformGreeting: false, greetingOpened: false, prompt: null,
                    greetingNode: null, feedbackChanges: 0, root, interrupted: false, layer: null, accepted: null,
                    titles: new Set() };
                  // 同一次脚本执行中挂载又移除的提示，在回调执行时已不在文档中。
                  const vanished = change => {
                    if (change.type === 'characterData') return change.oldValue && readPrompt(prompts, {
                      node: change.target, parent: change.target.parentElement, previous: change.oldValue, feedback
                    });
                    let fallback;
                    for (const node of change.addedNodes) {
                      if (node.isConnected) continue;
                      const marker = readPrompt(prompts, {node, parent: change.target, feedback});
                      if (prompts.includes(marker)) return marker;
                      if (marker) fallback = marker;
                    }
                    return fallback;
                  };
                  // 只合并同一面板的纯布局外壳。独立提示、额外正文、语义角色和并列子层仍是冲突。
                  const dialogParts = ['dialog-wrap', 'dialog-container', 'dialog-content'];
                  const singlePanel = layers => layers.every((node, i) => {
                    const parent = layers[i - 1];
                    return node.tagName === 'DIV' && !node.hasAttribute('role') && dialogParts.includes(node.className)
                      && (!parent || (dialogParts.indexOf(parent.className) < dialogParts.indexOf(node.className)
                        && parent.childElementCount === 1 && node.parentElement === parent
                        && parent.innerText.trim() === node.innerText.trim()));
                  });
                  // 页面上的当前弹层仍交给 PlatformFeedback 逐层分类。未经核实就消失、被替换或改写的弹层不能当作无反馈。
                  const inspectChanges = changes => {
                    if (!prompts.length || flag.interrupted) return;
                    // 只在本次观察期间保留标题变化，交给原有 Java 规则区分验证页和正常职位标题。
                    if (document.title) flag.titles.add(document.title);
                    for (const c of changes) {
                      if (c.target.matches?.('head > title'))
                        for (const old of c.removedNodes) flag.titles.add(old.textContent);
                      if (c.type === 'characterData' && c.target.parentElement?.matches('head > title') && c.oldValue)
                        flag.titles.add(c.oldValue);
                    }
                    const layers = [...document.querySelectorAll(feedback)].filter(visibleLayer);
                    const previous = flag.layer;
                    let prompt = readPrompt(prompts);
                    for (const change of changes) {
                      if (prompts.includes(prompt)) break;
                      prompt = vanished(change) || prompt;
                    }
                    // readPrompt 只返回固定提示词。绝不保存页面正文。
                    if (prompts.includes(prompt)) flag.prompt = prompt;
                    const retainedGreeting = flag.selectedBatch && flag.platformGreeting && previous === flag.greetingNode
                      && !!previous && explicitGreeting(previous.matches('.greet-boss-dialog')
                        ? previous.querySelector('.greet-boss-header h3')?.innerText ?? '' : previous.innerText);
                    if (prompt || layers.length > 1 && !singlePanel(layers)
                        || (previous && previous !== layers[0] && previous !== flag.accepted && !retainedGreeting)
                        || (previous && !retainedGreeting
                          && changes.some(c => previous.contains(c.target) && c.type !== 'attributes'))) {
                      flag.interrupted = true;
                    }
                    flag.layer = layers[0] ?? null;
                    if (flag.accepted !== flag.layer) flag.accepted = null;
                  };
                  const hasFeedback = node => node.nodeType === Node.ELEMENT_NODE
                    && (node.matches(feedback) || node.querySelector(feedback));
                  const introduced = (node, parent) => {
                    if (node.nodeType === Node.TEXT_NODE) return notice(node.data);
                    if (node.nodeType !== Node.ELEMENT_NODE) return false;
                    // 同一轮渲染内出现又撤掉，本人消息已无布局；只防重发，不能作为成功回执。
                    if (!node.isConnected && (node.matches(selector) || node.querySelector(selector)
                        || parent?.closest(thread) && (node.matches(sendState) || node.querySelector(sendState))
                        || notice(node.textContent))) return true;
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
                  // MutationRecord 的 target 只有最终 class；同一轮出现又撤回的发送标记需按旧值判断。
                  const prior = document.createElement('span');
                  const messageSelector = ownMessage + ', ' + thread + ' ' + sendState;
                  const wasInThread = (node, changes) => node.closest(thread) || changes.some(c =>
                    c.removedNodes.length && c.target.closest?.(thread) && [...c.removedNodes].some(n => n.contains(node)));
                  const messageChanged = (change, changes) => {
                    const node = change.target;
                    if (change.type === 'attributes') {
                      prior.className = change.attributeName === 'class' ? change.oldValue ?? '' : '';
                      return prior.matches(ownMessage) || node.matches(ownMessage)
                        || (prior.matches(sendState) || node.matches(sendState)) && wasInThread(node, changes);
                    }
                    return [...change.addedNodes].some(n => n.nodeType === Node.ELEMENT_NODE
                      && (n.matches(messageSelector) || n.querySelector(messageSelector)
                        || (n.matches(sendState) || n.querySelector(sendState)) && wasInThread(node, changes)));
                  };
                  const observer = new MutationObserver(changes => {
                    inspectChanges(changes);
                    for (const change of changes) {
                      // 两次核对之间闪现的冲突弹层，或回执被替换后恢复，也不能当作稳定回执。
                      const target = change.target.nodeType === Node.ELEMENT_NODE ? change.target : change.target.parentElement;
                      if (target?.closest(feedback) || [...change.addedNodes, ...change.removedNodes].some(hasFeedback))
                        flag.feedbackChanges++;
                      if (!flag.seen && flag.clicked && !flag.platformGreeting) {
                        const receipt = change.type === 'characterData'
                          ? greetingReceipt(change.target.parentElement)
                          : [...change.addedNodes].map(greetingReceipt).find(Boolean);
                        if (receipt) {
                          flag.platformGreeting = true;
                          flag.greetingNode = receipt;
                        }
                      }
                      const message = messageChanged(change, changes);
                      // 尚未从回执进入会话时，另一条正在发送或失败的消息与代发成功不能同时采信。
                      if (message && flag.platformGreeting && !flag.greetingOpened) flag.interrupted = true;
                      if (message || (change.type === 'childList' ? [...change.addedNodes].some(node => introduced(node, target))
                          : change.type === 'characterData' ? noticeText(change.target, change.oldValue)
                          : change.target.nodeType === Node.ELEMENT_NODE && change.target.matches(selector))) {
                        flag.additions = !flag.seen && flag.clicked && change.type === 'childList'
                          ? [...change.addedNodes] : null;
                        flag.seen = true;
                        // 消息可能只闪现一帧。记录其类别但继续观察冲突反馈，不记录正文。
                        const own = '.item-myself,.message-send,.send-success';
                        if (target?.matches(own) || [...change.addedNodes].some(n =>
                            n.nodeType === Node.ELEMENT_NODE && (n.matches(own) || n.querySelector(own)))) flag.own = true;
                      }
                    }
                  });
                  observer.observe(document.documentElement, {subtree: true, childList: true, characterData: true,
                      characterDataOldValue: true, attributeOldValue: true,
                      attributes: true, attributeFilter: ['class', 'style', 'hidden', 'aria-hidden', 'role', 'open']});
                  inspectChanges([]);
                  return flag;
                }
                """.formatted(PlatformFeedback.BOSS_PROMPT_READER), Map.of("selector", CONTACT_SIGNAL_ELEMENTS,
                        "ownMessage", OWN_MESSAGE, "thread", THREAD, "sendState", SEND_STATE,
                        "feedback", PlatformFeedback.BOSS_FEEDBACK_ELEMENTS,
                        "prompts", selected == null ? List.of() : PlatformFeedback.BOSS_PAGE_PROMPTS,
                        "selectedBatch", selectedBatch()));
            if (signal == null) {
                observationLost = true;
                log.warn("会话观察器返回空句柄，暂停当前岗位");
                return;
            }
            observations.put(page, signal);
            if (selected != null) page.onFrameNavigated(navigationListener);
        } catch (PlaywrightException error) {
            observationLost = true;
            log.warn("会话观察器无法安装，暂停当前岗位：{}", error.getClass().getSimpleName());
        }
    }

    /** 只有刚刚核实的历史沟通、代发回执或拒收图片提示允许正常关闭，不能清除此前的冲突。 */
    private boolean acceptKnownDialog(Page page, Locator element) {
        return feedbackIntact(page, false) && Boolean.TRUE.equals(element.evaluate("""
                (el, s) => {
                  if (s.interrupted || s.root !== document.documentElement || !s.layer?.contains(el)) return false;
                  s.accepted = s.layer;
                  if (s.accepted === s.greetingNode) s.greetingOpened = true;
                  return true;
                }
                """, observations.get(page), new Locator.EvaluateOptions().setTimeout(500)));
    }

    /** 分类时允许查看当前弹层；即将发送或按无异常结转时，原页和本次会话均须没有弹层。 */
    boolean feedbackIntact(Page page, boolean requireClear) {
        // 读取原页期间 Playwright 可能刚好派发新窗口事件。核对实际新窗口，而不是把窗口新增当作观察中断。
        if (observedWithoutConflict(origin, requireClear)) {
            if (popups.isEmpty() && page == origin) return true;
            if (popups.size() == 1 && (page == popups.getFirst() || !requireClear && page == origin)
                    && observedWithoutConflict(popups.getFirst(), requireClear) && popups.size() == 1) return true;
        }
        if (guard.isTripped()) return false;
        PlatformFeedback.Signal signal = page.isClosed() ? PlatformFeedback.Signal.UNKNOWN
                : PlatformFeedback.inspect(page, "boss");
        String reason = switch (signal) {
            case LIMIT, RESTRICTED -> signal.pauseMessage();
            default -> observationRisk ? PlatformFeedback.Signal.RESTRICTED.pauseMessage()
                    : observationLost ? "会话观察中断，无法确认是否已发送，请在原平台核实"
                    : "页面弹层或会话反馈发生冲突，请先核实原平台提示和聊天记录";
        };
        guard.tripForHumanTakeover("boss", reason, null);
        return false;
    }

    private boolean observedWithoutConflict(Page page, boolean requireClear) {
        var signal = observations.get(page);
        if (observationLost || signal == null) return false;
        Object observed;
        try {
            observed = signal.evaluate("""
                (s, clear) => {
                  if (s.prompt) return s.prompt;
                  if (s.root !== document.documentElement || !s.root.isConnected) return 'document-replaced';
                  if (s.interrupted || (clear && s.layer)) return null;
                  const titles = [...s.titles];
                  s.titles.clear();
                  return titles;
                }
                """, requireClear);
        } catch (PlaywrightException lost) {
            observationLost = true;
            log.debug("本岗会话观察已中断：{}", lost.getClass().getSimpleName());
            return false;
        }
        if (observed instanceof String marker) {
            if (PlatformFeedback.BOSS_PAGE_PROMPTS.contains(marker)) {
                observationRisk = true;
                guard.tripForHumanTakeover("boss", PlatformFeedback.bossPromptRisk(marker).pauseMessage(), null);
            } else {
                guard.tripForHumanTakeover("boss", "会话观察中断，无法确认是否已发送，请在原平台核实", null);
            }
            return false;
        }
        if (observationLost || !(observed instanceof List<?> titles)) return false;
        for (Object title : titles) {
            if (!(title instanceof String text)) return false;
            if (DeliverySafetyGuard.detectPageRiskAnomaly("boss", null, text, null) != null) {
                observationRisk = true;
                return false;
            }
        }
        return true;
    }

    private boolean accountGateObserved(Page page) {
        if (!feedbackIntact(page, false) || page.isClosed()) return true;
        var signal = PlatformFeedback.inspect(page, "boss");
        return signal == PlatformFeedback.Signal.LIMIT || signal == PlatformFeedback.Signal.RESTRICTED
                || signal == PlatformFeedback.Signal.UNKNOWN;
    }

    boolean canDeferCurrentReview(Page page) {
        return selectedBatch() && !accountGateObserved(page);
    }

    boolean canDeferCurrentReview() {
        return canDeferCurrentReview(origin);
    }

    private boolean newlySentGreeting(Page page, String entryUrl) {
        // 回执可以没有输入框。仅允许原岗位、同一文档、没有任何弹出页或冲突会话的情况。
        if (page != origin || page.isClosed() || !entryUrl.equals(page.url()) || observationLost || !popups.isEmpty()
                || observations.size() != 1 || Boss.extractEncryptId(entryUrl) == null) return false;
        var flag = observations.get(origin);
        if (flag == null || !Boolean.TRUE.equals(flag.evaluate(
                "s => (s.selectedBatch ? s.platformGreeting : !!s.additions) && !s.interrupted"
                        + " && s.root === document.documentElement && s.root.isConnected"))) return false;
        if (selected != null && !DeliverySelection.matchesTarget(selected, entryUrl)
                || page.locator(INPUT).count() > 1 || page.locator(CURRENT_JOB).count() != 0
                || page.locator(".message-item.item-myself:visible, .message-send:visible, .send-success:visible, "
                + SENDING_IN_THREAD).count() != 0) return false;
        return PlatformFeedback.bossGreetingSent(page, flag) && (selected == null || feedbackIntact(page, false))
                && popups.isEmpty() && entryUrl.equals(page.url());
    }

    /** 只有本次入口确实是已授权的「继续沟通」，才允许把已有本人消息视为历史。 */
    boolean pauseForOutgoing(Page page, boolean repeat) {
        if (repeat) return false;
        boolean signaled = contactSignalDetected();
        if (!signaled && !outgoingOrUnclear(page) && (page == origin || !outgoingOrUnclear(origin)))
            return false;
        if (signaled && selectedBatch() && !observationLost && boundToSelection(page)
                && cleanObservation(page, true) && PlatformFeedback.inspect(page, "boss") == PlatformFeedback.Signal.CLEAR
                && findConfirmation(page) == null && feedbackIntact(page, true))
            throw new DeliveryAttempt.ForReview(Reason.ENTRY_UNVERIFIED);
        tripForFirstContactReview();
        return true;
    }

    private boolean selectedBatch() {
        return selected != null && selected.getSelectedBatchId() != null && !guard.isTripped();
    }

    private boolean cleanObservation(Page page, boolean own) {
        var original = observations.get(origin);
        var current = observations.get(page);
        return original != null && current != null
                && Boolean.TRUE.equals(original.evaluate("s => s.clicked && !s.interrupted && s.root === document.documentElement && !s.feedbackChanges"))
                && Boolean.TRUE.equals(current.evaluate("""
                    (s, own) => !s.interrupted && s.root === document.documentElement && !s.feedbackChanges && (own ? s.own : !s.seen)
                    """, own));
    }

    record ImageConversation(Page page, Locator input, String greeting, boolean declined) {}

    /** 只从已核实的本次代发回执查看会话，不再点岗位入口，也不返回可发送文字的 Chat。 */
    ImageConversation platformImageConversation(String entryUrl, Supplier<Boolean> stop) {
        if (!selectedBatch() || stopped(stop) || !newlySentGreeting(origin, entryUrl)) return null;
        var dialog = origin.locator(".greet-boss-dialog:visible .greet-boss-container");
        var view = dialog.locator(".greet-boss-footer a.default-btn.sure-btn:visible");
        var body = dialog.locator(".greet-boss-body .greet-con:visible");
        if (dialog.count() != 1 || view.count() != 1 || body.count() != 1
                || dialog.locator(".greet-boss-footer a.cancel-btn:visible").count() != 1) {
            if (stopped(stop) || !newlySentGreeting(origin, entryUrl)) return null;
            throw new DeliveryAttempt.ForReview(Reason.PLATFORM_NO_IMAGE);
        }
        String greeting = body.innerText().strip();
        if (greeting.isEmpty() || !"继续沟通".equals(view.innerText().strip())
                || !newlySentGreeting(origin, entryUrl) || stopped(stop) || !acceptKnownDialog(origin, view)) return null;
        view.click(new Locator.ClickOptions().setTimeout(2_000));
        boolean declined = false;
        for (int i = 0; i < 40 && !stopped(stop); i++) {
            if (popups.size() > 1 || origin.isClosed()) return null;
            Page page = popups.isEmpty() ? origin : popups.getFirst();
            if (page.isClosed() || !feedbackIntact(page, false)) return null;
            if (page == origin && entryUrl.equals(page.url()) && newlySentGreeting(origin, entryUrl)) {
                page.waitForTimeout(100);
                continue;
            }
            var signal = PlatformFeedback.inspect(page, "boss");
            if (signal == PlatformFeedback.Signal.ATTACHMENT_DECLINED) {
                var layer = page.locator(":is(" + PlatformFeedback.BOSS_FEEDBACK_ELEMENTS + "):visible");
                if (layer.count() != 1 || !acceptKnownDialog(page, layer)) return null;
                declined = true;
            } else if (signal != PlatformFeedback.Signal.CLEAR) return null;
            if (page.locator(INPUT).count() > 1 || !currentJobLinkMatches(page, true)) return null;
            var input = page.locator(INPUT);
            if (input.count() == 1 && page.locator(CURRENT_JOB).count() == 1) {
                if (!boundToSelection(page, true) || !Boolean.TRUE.equals(input.evaluate(
                        "el => !(el.value ?? el.innerText ?? '').trim()"))) return null;
                int own = page.locator(".item-myself").count();
                if (own > 1) return null;
                if (own == 1) return new ImageConversation(page, input, greeting, declined);
            }
            page.waitForTimeout(100);
        }
        if (!stopped(stop) && newlySentGreeting(origin, entryUrl))
            throw new DeliveryAttempt.ForReview(Reason.PLATFORM_NO_IMAGE);
        return null;
    }

    private void tripForFirstContactReview() {
        if (selectedBatch() && !accountGateObserved(origin)) throw new DeliveryAttempt.ForReview(Reason.ENTRY_UNVERIFIED);
        if (guard == null) return;
        String reason = observationLost ? "首聊页面切换或观察中断，无法确认是否已发送"
                : "首聊出现本人消息、发送迹象或无法确认的反馈";
        guard.tripForHumanTakeover("boss", reason + "，未补发，额度已保留，请核实聊天记录", null);
    }

    private boolean contactSignalDetected() {
        if (observationLost || observations.isEmpty()) return true;
        for (JSHandle flag : new ArrayList<>(observations.values())) {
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

    boolean entryIdentityIntact() {
        return popups.isEmpty() && !origin.isClosed() && DeliverySelection.matchesTarget(selected, origin.url())
                && currentJobLinkMatches(origin, true);
    }

    boolean entryControlsReady(Locator button, boolean repeat) {
        return button.count() == 1 && button.isVisible() && !button.isDisabled()
                && (repeat ? "继续沟通" : "立即沟通").equals(button.innerText().strip())
                && origin.locator(EXISTING_CHAT).count() == 0 && findConfirmation(origin) == null;
    }

    boolean readyForSelectedEntry(Locator button, boolean repeat) {
        boolean ready = entryIdentityIntact() && entryControlsReady(button, repeat);
        var signal = PlatformFeedback.inspect(origin, "boss");
        if (signal == PlatformFeedback.Signal.LIMIT || signal == PlatformFeedback.Signal.RESTRICTED
                || signal == PlatformFeedback.Signal.UNKNOWN)
            guard.tripForHumanTakeover("boss", signal.pauseMessage(), null);
        return ready && signal == PlatformFeedback.Signal.CLEAR;
    }

    private boolean authorizedRepeatDialog(Locator confirmation, PlatformFeedback.Signal signal) {
        if (signal != PlatformFeedback.Signal.UNKNOWN || !popups.isEmpty()
                || !DeliverySelection.matchesTarget(selected, origin.url()) || origin.locator(INPUT).count() != 0
                || origin.locator(".item-myself:visible, .message-send:visible, .send-success:visible").count() != 0)
            return false;
        var layer = origin.locator(":is(" + PlatformFeedback.BOSS_FEEDBACK_ELEMENTS + "):visible");
        return layer.count() == 1 && confirmation.count() == 1 && confirmation.isVisible()
                && Boolean.TRUE.equals(confirmation.evaluate("""
                    (button, selector) => {
                      const dialog = button.closest('[role=dialog], .greet-boss-dialog');
                      return !!dialog && dialog.matches(selector)
                        && /^(?:(?:您|你)已与该BOSS沟通过|已沟通过)留在此页继续沟通$/i.test(dialog.innerText.replace(/\\s/g, ''))
                        && dialog.querySelectorAll('button, a, [role=button]').length === 2;
                    }
                    """, PlatformFeedback.BOSS_FEEDBACK_ELEMENTS));
    }

    private boolean waitingForJobLink(Page page) {
        return ResumeMatchService.isAllowedPlatformJobUrl("boss", page.url())
                && "/web/geek/chat".equals(java.net.URI.create(page.url()).getPath())
                && page.locator(CURRENT_JOB).count() == 0;
    }

    /** 仅信任本岗新打开的唯一会话；跳转聊天页时还须有指回本岗的当前职位链接。 */
    boolean boundToSelection(Page page) {
        return boundToSelection(page, false);
    }

    boolean boundToSelection(Page page, boolean requireLink) {
        if (page.isClosed() || !ResumeMatchService.isAllowedPlatformJobUrl("boss", page.url())
                || page.locator(INPUT).count() != 1) return false;
        if (page == origin) {
            if (!popups.isEmpty()) return false;
        } else if (popups.size() != 1 || popups.getFirst() != page || origin.isClosed()
                || !DeliverySelection.matchesTarget(selected, origin.url()) || origin.locator(EXISTING_CHAT).count() != 0
                || PlatformFeedback.inspect(origin, "boss") != PlatformFeedback.Signal.CLEAR) {
            return false;
        }
        boolean detail = DeliverySelection.matchesTarget(selected, page.url());
        if (!detail && !"/web/geek/chat".equals(java.net.URI.create(page.url()).getPath())) return false;
        return currentJobLinkMatches(page, !requireLink && detail && page == origin);
    }

    /** 输入框可以先到或后到；当前页面或会话链接已指向其他岗位时，不等待其恢复。 */
    private boolean currentJobLinkMatches(Page page, boolean allowMissing) {
        String url = page.url();
        if (Boss.extractEncryptId(url) != null && !DeliverySelection.matchesTarget(selected, url)) return false;
        Object snapshot = page.locator(CURRENT_JOB).evaluateAll("links => links.map(link => link.href)");
        if (!(snapshot instanceof List<?> links)) return false;
        if (links.isEmpty()) return allowMissing;
        return links.size() == 1 && links.getFirst() instanceof String href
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
        if (selected != null) observations.keySet().forEach(page -> page.offFrameNavigated(navigationListener));
        for (JSHandle signal : new ArrayList<>(observations.values())) {
            if (signal == null) continue;
            try {
                signal.dispose();
            } catch (PlaywrightException error) {
                log.debug("释放会话观察器失败：{}", error.getMessage());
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
            if (selectedBatch()) guard.tripForHumanTakeover("boss", "本岗页面未安全关闭，已暂停后续操作", null);
        }
    }
}
