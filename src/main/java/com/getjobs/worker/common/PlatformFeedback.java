package com.getjobs.worker.common;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.DeliverySelection;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.application.service.SelectedDeliveryQueue.Reason;
import com.microsoft.playwright.JSHandle;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;

import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** 只读取当前页面的可见反馈层，绝不在 JD、聊天历史或推荐岗位正文上用关键词猜结果。 */
public final class PlatformFeedback {
    private PlatformFeedback() {}

    private static final String FEEDBACK = "[role=alert], [role=alertdialog], [role=dialog], .dialog-wrap, "
            + ".dialog-content, .toast, .message-error, .el-message, .ant-message-notice, .greet-boss-dialog, "
            + ".dialog-container, .toast-content";
    public static final String BOSS_FEEDBACK_ELEMENTS = FEEDBACK + ", [role=status]";
    // 只查可见控件和发出迹象是否存在，不取聊天正文。不能只检查第一个（可能是隐藏模板）。
    private static final String COUNTER_EVIDENCE = "textarea.input-area:visible, .chat-input:visible, "
            + "[contenteditable=true]:visible, .message-item.item-myself:visible, .chat-window:visible, "
            + ".message-send:visible, .send-success:visible, .apply-success:visible, "
            + ":text-is('继续沟通'):visible, :text-is('已沟通'):visible, :text-is('已投递'):visible, "
            + ":text-is('已申请'):visible, :text-is('已发送'):visible, :text-is('申请成功'):visible, "
            + ":text-is('投递成功'):visible, :text-is('发送成功'):visible";
    private static final Pattern DENIED = Pattern.compile(
            "(?:很抱歉|抱歉)?(?:您|你)?(?:的)?(工作经历|工作经验|工作年限|经验|学历|任职资格|专业资质|资质|资格)"
            + "(?:与|和|未满足|不满足|未达到|不符合)(?:该|当前|本|此)?(?:职位|岗位)(?:的)?(?:招聘)?(?:要求|条件)?"
            + "(?:不符合|不匹配|不符|不一致)?(?:暂时|暂)?(?:无法|不能|不允许|不可)"
            + "(?:向|与|和)?(?:该|本|此)?(?:职位|岗位|boss|招聘者)?(?:发起|进行|立即)?"
            + "(沟通|打招呼|投递(?:简历)?|申请(?:职位)?|发送(?:简历|消息))");
    private static final Pattern MISMATCH = Pattern.compile("不符|不匹配|不一致|未满足|不满足|未达到");
    private static final Pattern STOP = Pattern.compile("登录|验证|安全|风险|异常|频繁|受限|冻结|封禁|超时|网络|系统繁忙|稍后再试|操作限制");
    private static final Pattern QUOTA = Pattern.compile("上限|次数|额度|限额|用完|已达限制|明天再来");
    // 普通页面不能套用弹层的宽关键词：例如“查看沟通次数上限”不代表额度耗尽。
    public static final List<String> BOSS_PAGE_PROMPTS = Stream.concat(DeliverySafetyGuard.BODY_RISK_PROMPTS.stream(),
            Stream.of("请重新登录", "请先登录", "登录已失效", "登录已过期", "登录状态失效", "登录状态已失效",
                    "登录状态已过期", "次数已用完", "次数已达上限", "次数已达到上限", "额度已用完", "额度已耗尽",
                    "沟通已达上限", "沟通人数已达上限", "沟通名额已用完", "已达今日沟通上限")).toList();

    public enum Signal {
        CLEAR(null), UNKNOWN(null), RESTRICTED(null), LIMIT(null), GREET_NOTICE(null), GREET_SENT(null), CONTACT(null),
        EXPERIENCE(Reason.EXPERIENCE), EDUCATION(Reason.EDUCATION), QUALIFICATION(Reason.QUALIFICATION),
        CLOSED(Reason.CLOSED), ALREADY(Reason.ALREADY), APPLICATION(Reason.APPLICATION),
        ATTACHMENT_DECLINED(Reason.ATTACHMENT_DECLINED);

        private final Reason reason;
        Signal(Reason reason) { this.reason = reason; }

        public boolean explicitRefusal() { return reason != null && reason.refusal(); }
        public boolean canSkipBeforeClick() { return explicitRefusal() || this == CLOSED || this == ALREADY; }

        public String pauseMessage() {
            return switch (this) {
                case LIMIT -> "平台提示额度或次数限制，请在原平台核实后再操作";
                case RESTRICTED -> "平台登录、验证或访问状态异常，请本人到原平台处理";
                default -> "平台反馈或页面身份无法确认，请到原平台核实，勿重复操作";
            };
        }
    }

    static Signal classify(String raw, String platform) {
        if (raw == null || raw.length() > 300) return Signal.UNKNOWN;
        String text = raw.strip().replaceFirst("\\R\\s*关闭$", "").toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[\\s\\p{Z}，,。：:！!；;、.]+", "")
                .replaceFirst("(?:我知道了|知道了|确定|好的)$", "");
        if (STOP.matcher(text).find()) return Signal.RESTRICTED;
        if (QUOTA.matcher(text).find()) return Signal.LIMIT;
        var denial = DENIED.matcher(text);
        if (denial.matches() && MISMATCH.matcher(text).find()) {
            // “不能投简历”不等于“没有发起沟通”，反方向也一样。
            boolean contact = switch (denial.group(2)) {
                case "沟通", "打招呼", "发送消息" -> true;
                default -> false;
            };
            if (contact ? !("boss".equals(platform) || "liepin".equals(platform))
                    : !("51job".equals(platform) || "zhilian".equals(platform))) return Signal.UNKNOWN;
            return switch (denial.group(1)) {
                case "学历" -> Signal.EDUCATION;
                case "工作经历", "工作经验", "工作年限", "经验" -> Signal.EXPERIENCE;
                default -> Signal.QUALIFICATION;
            };
        }
        return switch (text) {
            case "已向boss发送消息" -> "boss".equals(platform) ? Signal.GREET_SENT : Signal.UNKNOWN;
            case "已向boss发送消息留在此页继续沟通", "已向boss发送消息继续沟通" -> Signal.GREET_NOTICE;
            case "已发起沟通", "已成功发起沟通", "沟通已发起" -> "liepin".equals(platform) ? Signal.CONTACT : Signal.UNKNOWN;
            case "职位已关闭", "岗位已关闭", "该职位已关闭", "该岗位已关闭", "职位已下线", "该职位已下线",
                    "该岗位已停止招聘", "该职位已停止招聘" -> Signal.CLOSED;
            case "已投递该职位", "您已投递该职位", "该职位已申请", "您已申请该职位", "您已与该boss沟通过" -> Signal.ALREADY;
            case "投递成功", "简历投递成功", "申请成功", "职位申请成功" ->
                    "51job".equals(platform) || "zhilian".equals(platform) ? Signal.APPLICATION : Signal.UNKNOWN;
            case "对方拒收图片简历", "对方拒绝接收图片简历", "对方不接收图片简历" -> Signal.ATTACHMENT_DECLINED;
            default -> Signal.UNKNOWN;
        };
    }

    /** 同一识别规则供即时核对与会话观察共用。只返回命中的固定提示，排除岗位、输入与聊天内容。 */
    public static final String BOSS_PROMPT_READER = """
                (markers, removed) => {
                  const body = removed ? removed.node : document.body;
                  if (!body) return null;
                  const ignore = 'script,style,textarea,input,[contenteditable],.chat-input,.message-item,.message-content,'
                    + '.chat-record,.chat-message .im-list,.greet-con,.job-sec-text,.job-detail,.job-desc,.job-recommend';
                  const excluded = (el, node) => {
                    if (!el || el.closest(ignore)) return true;
                    if (!removed) {
                      const style = getComputedStyle(el);
                      if (style.visibility !== 'visible') return true;
                      if (style.display !== 'contents') return !el.getClientRects().length;
                      const range = document.createRange();
                      range.selectNodeContents(node);
                      return !range.getClientRects().length;
                    }
                    // 同一次 DOM 更新中插入又撤下的节点已没有布局信息，仍排除其隐藏模板及原容器。
                    for (let p = el; p; p = p.parentElement) {
                      if (p.hidden || p.matches('dialog:not([open])') || p.getAttribute('aria-hidden') === 'true' || p.style?.display === 'none'
                          || p.style?.visibility === 'hidden') return true;
                    }
                    return false;
                  };
                  const inLayer = removed?.parent?.closest(removed.feedback);
                  let unknownLayer = false;
                  if (removed) {
                    if (excluded(removed.parent)) return null;
                    if (body.nodeType === Node.TEXT_NODE) {
                      const text = (removed.previous ?? body.data).replace(/\\s/g, '');
                      return markers.find(m => text.includes(m)) ?? (inLayer && text ? '未核实弹层' : null);
                    }
                    if (body.nodeType !== Node.ELEMENT_NODE || excluded(body)) return null;
                    unknownLayer = body.matches(removed.feedback)
                      || [...body.querySelectorAll(removed.feedback)].some(el => !excluded(el));
                  }
                  const visible = (removed ? body.textContent : body.innerText).replace(/\\s/g, '');
                  if (!inLayer && !markers.some(m => visible.includes(m))) return unknownLayer ? '未核实弹层' : null;
                  const walker = document.createTreeWalker(body, NodeFilter.SHOW_TEXT);
                  let tail = '';
                  while (walker.nextNode()) {
                    const node = walker.currentNode, el = node.parentElement;
                    if (excluded(el, node)) continue;
                    const text = tail + node.data.replace(/\\s/g, '');
                    if (inLayer && text) unknownLayer = true;
                    const found = markers.find(m => text.includes(m));
                    if (found) return found;
                    tail = text.slice(-24);
                  }
                  return unknownLayer ? '未核实弹层' : null;
                }
                """;

    public static Signal bossPageRisk(Page page) {
        if (DeliverySafetyGuard.detectPageRiskAnomaly("boss", page.url(), page.title(), null) != null)
            return Signal.RESTRICTED;
        Object prompt = page.evaluate(BOSS_PROMPT_READER, BOSS_PAGE_PROMPTS);
        return prompt instanceof String text ? bossPromptRisk(text) : Signal.CLEAR;
    }

    public static Signal bossPromptRisk(String marker) {
        return QUOTA.matcher(marker).find() ? Signal.LIMIT : Signal.RESTRICTED;
    }

    public static Signal inspect(Page page, String platform) {
        if (page.isClosed()) return Signal.UNKNOWN;
        if ("boss".equals(platform)) {
            Signal risk = bossPageRisk(page);
            if (risk != Signal.CLEAR) return risk;
        } else if (DeliverySafetyGuard.detectPageRiskAnomaly(platform, page.url(), page.title(), null) != null)
            return Signal.RESTRICTED;
        String elements = "boss".equals(platform) ? BOSS_FEEDBACK_ELEMENTS : FEEDBACK;
        List<String> texts = page.locator(":is(" + elements + "):visible").allInnerTexts();
        Signal result = Signal.CLEAR;
        for (String text : texts) result = merge(result, classify(text, platform));
        return result;
    }

    /** 只认本次点击后插入的唯一反馈层。标准弹窗只核对标题和按钮，不把代发的聊天正文当作回执。 */
    public static boolean bossGreetingSent(Page page, JSHandle observation) {
        if (page.isClosed() || bossPageRisk(page) != Signal.CLEAR)
            return false;
        var layers = page.locator(":is(" + BOSS_FEEDBACK_ELEMENTS + "):visible");
        // 同一次 DOM 快照核对归属和冲突，不回传代发正文，也不等已经消失的层再次出现。
        String conflict = STOP.pattern() + "|" + QUOTA.pattern() + "|" + MISMATCH.pattern() + "|失败|未发送";
        Object title = layers.evaluateAll("""
                (layers, {flag, conflict}) => {
                  if (!flag.clicked || flag.root !== document.documentElement || !flag.root.isConnected) return null;
                  // BOSS may populate a pre-existing status node in several mutations, or remove its
                  // explicit success toast before sampling. Trust only the exact post-click receipt.
                  if (flag.selectedBatch && flag.platformGreeting && layers.length === 0
                      && !flag.interrupted && !flag.greetingNode.isConnected && !flag.greetingNode.matches('.greet-boss-dialog')
                      && /^已向\\s*BOSS\\s*发送消息$/i.test(flag.greetingNode.textContent.trim())) return '已向BOSS发送消息';
                  if (layers.length !== 1 || flag.selectedBatch && !flag.platformGreeting
                      || !flag.selectedBatch && (flag.feedbackChanges !== 1 || !flag.additions)) return null;
                  const layer = layers[0];
                  if (flag.selectedBatch && flag.greetingNode !== layer || !flag.selectedBatch
                      && !flag.additions.some(node => node.contains(layer)) || layer.closest(
                    'textarea,input,[contenteditable=true],.message-item,.message-content,.chat-record,.chat-message .im-list,.job-sec-text,.job-detail'))
                    return null;
                  if (new RegExp(conflict).test(layer.innerText.replace(/\\s/g, ''))) return null;
                  if (layer.matches('.greet-boss-dialog')) {
                    const headings = layer.querySelectorAll('.greet-boss-header h3');
                    const footer = layer.querySelector('.greet-boss-footer');
                    if (headings.length !== 1 || !headings[0].getClientRects().length
                        || footer?.innerText.replace(/\\s/g, '') !== '留在此页继续沟通') return null;
                    const body = layer.querySelector('.greet-con');
                    const expected = [headings[0], body, footer].filter(Boolean).map(el => el.innerText).join('');
                    if (layer.innerText.replace(/\\s/g, '') !== expected.replace(/\\s/g, '')) return null;
                    return headings[0].innerText;
                  }
                  return layer.matches('[role=alert],[role=status],.toast,.el-message,.ant-message-notice')
                    ? layer.innerText : null;
                }
                """, java.util.Map.of("flag", observation, "conflict", conflict));
        return title instanceof String text && classify(text, "boss") == Signal.GREET_SENT;
    }

    public static boolean unchangedEntry(Page page, Locator button, String expected) {
        return !page.isClosed() && button.count() == 1 && button.isVisible() && !button.isDisabled()
                && expected.equals(button.innerText().strip()) && page.locator(COUNTER_EVIDENCE).all().isEmpty();
    }

    // 同时出现成功、拒绝或其它对话框时，任一弱证据都不能放行。
    static Signal merge(Signal first, Signal second) {
        if (first == Signal.RESTRICTED || second == Signal.RESTRICTED) return Signal.RESTRICTED;
        if (first == Signal.LIMIT || second == Signal.LIMIT) return Signal.LIMIT;
        if (first == Signal.CLEAR || first == second) return second;
        return second == Signal.CLEAR ? first : Signal.UNKNOWN;
    }

    public static boolean before(Page page, JobMatchCandidateEntity row, ResumeMatchService pool,
                                 DeliverySafetyGuard guard) {
        if (row.getSelectedBatchId() == null) return false;
        Signal signal = inspect(page, row.getPlatform());
        if (!DeliverySelection.matchesTarget(row, page.url())
                || signal.explicitRefusal() && !page.locator(COUNTER_EVIDENCE).all().isEmpty()) signal = Signal.UNKNOWN;
        if (signal == Signal.CLEAR) return false;
        if (signal.canSkipBeforeClick()) pool.skipSelected(row, signal.reason);
        else guard.tripForHumanTakeover(row.getPlatform(), signal.pauseMessage(), null);
        return true;
    }

    /** 只能从绑定的入口点击阶段抛出。正文已点或存在任何发送迹象时不能走这条分支。 */
    public static final class Refused extends RuntimeException {
        final Reason reason;
        public Refused(Signal signal) {
            if (!signal.explicitRefusal()) throw new IllegalArgumentException("非明确单岗拒绝");
            this.reason = signal.reason;
        }
    }
}
