package com.getjobs.worker.boss;

import com.getjobs.application.entity.AiEntity;
import com.getjobs.application.entity.BossJobDataEntity;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.AiService;
import com.getjobs.application.service.BossResumeImageService;
import com.getjobs.application.service.BossService;
import com.getjobs.application.service.DeliverySelection;
import com.getjobs.worker.common.DeliveryAttempt;
import com.getjobs.worker.common.PlatformFeedback;
import com.getjobs.application.service.SelectedDeliveryQueue.Reason;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.worker.utils.Job;
import com.getjobs.worker.utils.JobUtils;
import com.getjobs.worker.utils.PlaywrightUtil;
import com.microsoft.playwright.ElementHandle;
import com.microsoft.playwright.JSHandle;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.FilePayload;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONObject;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

import static com.getjobs.worker.boss.Locators.*;


/**
 * @author loks666
 * 项目链接: <a href=
 * "https://github.com/loks666/get_jobs">https://github.com/loks666/get_jobs</a>
 * Boss直聘自动投递
 */
@Slf4j
@Component
@Scope("prototype")
@RequiredArgsConstructor
public class Boss {

    @Setter
    private Page page;
    @Setter
    private BossConfig config;
    private final BossService bossService;
    private final AiService aiService;
    private final BossResumeImageService bossResumeImageService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.getjobs.application.service.NotificationService notificationService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.getjobs.application.service.ResumeMatchService resumeMatchService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.getjobs.application.service.AccountRiskService accountRiskService;
    @Setter
    private boolean scanOnlyMode = false;
    @Setter
    private Integer scanMaxJobsPerKeyword;
    @Setter
    private Integer maxPerRunOverride;
    private int scanMatchedCount = 0;
    private boolean limitReached = false;
    private Set<String> blackCompanies;
    private Set<String> blackRecruiters;
    private Set<String> blackJobs;
    private Set<String> blackCompanyRoles;
    private com.getjobs.worker.common.DeliverySafetyGuard safetyGuard = new com.getjobs.worker.common.DeliverySafetyGuard();
    // 记录 encryptId -> encryptUserId 的映射，用于后续更新投递状态
    private final ConcurrentMap<String, String> encryptIdToUserId = new ConcurrentHashMap<>();
    @Setter
    private ProgressCallback progressCallback;
    @Setter
    private Supplier<Boolean> shouldStopCallback;

    private final List<Job> resultList = new ArrayList<>();
    private final Set<String> seenPostings = new HashSet<>();
    private final Map<String, Integer> reasons = new LinkedHashMap<>();
    private int inspected, details, filtered, eligible, imageConfirmed;
    private String stopReason;

    public record RunReport(String mode, long finishedAt, int inspected, int details, int filtered, int eligible,
                            int initiated, int imageConfirmed, Map<String, Integer> reasons, String stopReason,
                            String unscoredPreview) {
        public RunReport(String mode, long finishedAt, int inspected, int details, int filtered, int eligible,
                         int initiated, int imageConfirmed, Map<String, Integer> reasons, String stopReason) {
            this(mode, finishedAt, inspected, details, filtered, eligible, initiated, imageConfirmed, reasons, stopReason, null);
        }

        public RunReport withPreview(String preview) {
            return new RunReport(mode, finishedAt, inspected, details, filtered, eligible, initiated, imageConfirmed,
                    reasons, stopReason, preview);
        }

        private String label() {
            return switch (mode) {
                case "scan" -> "仅预览，不发送";
                case "selected" -> "勾选投递";
                default -> "自动投递";
            };
        }

        public String brief() {
            String outcome = "scan".equals(mode) ? (unscoredPreview != null ? unscoredPreview : "AI 达标 " + eligible)
                    : "发起沟通 " + initiated;
            String reason = stopReason != null ? stopReason : reasons.entrySet().stream()
                    .max(Map.Entry.comparingByValue()).map(e -> e.getKey() + " " + e.getValue()).orElse("");
            return label() + " · 详情 " + details + " · " + outcome + (reason.isBlank() ? "" : " · " + reason);
        }

        public String summary() {
            String counts = String.format("%s · 检查 %d · 尝试查看详情 %d · 过滤 %d · ", label(), inspected, details, filtered)
                    + ("scan".equals(mode) ? (unscoredPreview != null ? unscoredPreview : "AI 达标 " + eligible)
                    : String.format("可处理 %d · 发起沟通 %d · 图片确认 %d", eligible, initiated, imageConfirmed));
            StringJoiner notes = new StringJoiner("；");
            if (stopReason != null) notes.add(stopReason);
            reasons.forEach((name, n) -> notes.add(name + " " + n));
            if (initiated > 0) notes.add("发起不等于送达，请在平台核实");
            return counts + (notes.length() > 0 ? "。" + notes : "");
        }
    }

    public RunReport report(String mode, String interrupted) {
        String stop = interrupted != null ? interrupted : isStopRequested() ? "用户已停止"
                : safetyGuard.isTripped() ? safetyGuard.getTrippedReason() : stopReason;
        return new RunReport(mode, System.currentTimeMillis(), inspected, details, filtered, eligible,
                resultList.size(), imageConfirmed, new LinkedHashMap<>(reasons), stop);
    }

    private boolean note(String reason) {
        reasons.merge(reason, 1, Integer::sum);
        return false;
    }

    private void filter(String reason) {
        filtered++;
        note(reason);
    }

    private void stopRun(String reason) {
        stopReason = reason;
        limitReached = true;
        emitStatus(reason);
    }

    private boolean deliveryBlocked() {
        String reason = resumeMatchService == null ? null : resumeMatchService.bossDeliveryBlock();
        if (reason == null) return false;
        stopRun(reason);
        return true;
    }

    private boolean recordDetailAttempt() {
        if (isStopRequested() || safetyGuard.isTripped() || limitReached) return false;
        try {
            String block = resumeMatchService == null ? null : resumeMatchService.bossStartBlock(scanOnlyMode);
            if (block != null) {
                stopRun(block);
                return false;
            }
            // 列表滚动或材料核对可能耗时。详情点击前先持久化，避免等待响应或进程退出导致漏记。
            if (isStopRequested() || safetyGuard.isTripped()) return false;
            safetyGuard.recordCardClick();
            if (isStopRequested() || safetyGuard.isTripped()) return false;
            details++;
            return true;
        } catch (RuntimeException failure) {
            log.warn("本机详情额度写入失败：{}", failure.getClass().getSimpleName());
            stopRun("未能记录详情额度，已停止本轮。请检查本机存储");
            return false;
        }
    }

    /** Boss 首页，UI 搜索的入口 */
    private static final String BOSS_HOME_URL = "https://www.zhipin.com";
    /**
     * true=先回首页、在搜索框里做一次真实 UI 搜索再进列表页；false=直接拼 URL 跳转。
     * <p>
     * 默认关掉。实测 Boss 首页在受控标签页里会一直转圈加载不完，navigate 要 60 秒才返回，
     * 期间 evaluate / locator 全部无限期阻塞（这两个 API 没有默认超时）—— 启动慢、投递卡死、
     * 管理页面按钮没反应都出在这。而岗位列表页在同一个浏览器里是秒开的。
     * 想重新试 UI 搜索路径时再打开。
     */
    private static final boolean USE_UI_SEARCH = false;
    /** 等待页面加载状态的超时（毫秒），绝不能不设 —— 见 waitForPageSettled 的说明 */
    private static final double LOAD_STATE_TIMEOUT = 10_000;
    /** 图片选择完成后，等待聊天区出现本人图片消息的最长时间 */
    private static final int IMAGE_SEND_CONFIRM_TIMEOUT_SECONDS = 45;

    /**
     * 进度回调接口
     */
    @FunctionalInterface
    public interface ProgressCallback {
        void accept(String message, Integer current, Integer total);
    }

    // 通过 Lombok @RequiredArgsConstructor 使用构造器注入 bossService 与 aiService

    public void prepare() {
        // 调整 boss_data 表结构：将 encrypt_id、encrypt_user_id 前置
        bossService.ensureBossDataColumnOrder();
        // 从数据库加载黑名单
        this.blackCompanies = bossService.getBlackCompanies();
        this.blackRecruiters = bossService.getBlackRecruiters();
        this.blackJobs = bossService.getBlackJobs();
        this.blackCompanyRoles = bossService.getBlackCompanyRoles();
        this.scanMatchedCount = 0;
        inspected = details = filtered = eligible = imageConfirmed = 0;
        stopReason = null;
        seenPostings.clear();
        reasons.clear();
        resultList.clear();
        this.limitReached = false;
        this.safetyGuard = resumeMatchService != null
                ? resumeMatchService.createSafetyGuard(maxPerRunOverride)
                : com.getjobs.worker.common.DeliverySafetyGuard.fromPreset("balanced", maxPerRunOverride);

        log.info("黑名单加载完成: 公司({}) 招聘者({}) 职位({}) 同司同类拒投({})",
                blackCompanies != null ? blackCompanies.size() : 0,
                blackRecruiters != null ? blackRecruiters.size() : 0,
                blackJobs != null ? blackJobs.size() : 0,
                blackCompanyRoles != null ? blackCompanyRoles.size() : 0);
        // 不在页面初始化阶段入库，仅用于后续点击卡片时按需入库
    }

    /**
     * 执行投递
     */
    public int execute() {
        List<String> cities = config != null ? config.getCityCode() : null;
        if (cities == null || cities.isEmpty()) {
            stopReason = "未设置目标城市";
            log.warn("Boss 投递配置缺少城市列表，跳过本次执行");
            if (progressCallback != null) {
                progressCallback.accept("配置缺少目标城市，请先在 Boss 配置页保存城市与关键词", 0, 0);
            }
            return 0;
        }
        for (String cityCode : cities) {
            if (isStopRequested() || safetyGuard.isTripped() || limitReached) {
                if (progressCallback != null && isStopRequested()) {
                    progressCallback.accept("用户取消投递", 0, 0);
                }
                break;
            }
            postJobByCity(cityCode);
            if (isStopRequested() || safetyGuard.isTripped() || limitReached) {
                if (progressCallback != null && isStopRequested()) {
                    progressCallback.accept("用户取消投递", 0, 0);
                }
                break;
            }
        }
        return scanOnlyMode ? scanMatchedCount : resultList.size();
    }

    /**
     * 对本人已核对的 BOSS 岗位发起沟通，含 AI 达标和明确选择的无 AI 批次。
     */
    public int deliverCandidates(java.util.List<com.getjobs.application.entity.JobMatchCandidateEntity> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return 0;
        }
        int delivered = 0;
        int total = candidates.size();
        for (int i = 0; i < total; i++) {
            if (isStopRequested()) {
                if (progressCallback != null) progressCallback.accept("用户取消投递", i, total);
                break;
            }
            com.getjobs.application.entity.JobMatchCandidateEntity item = candidates.get(i);
            inspected++;
            String id = item == null ? null : extractEncryptId(item.getJobUrl());
            if (id == null || !"boss".equals(item.getPlatform())
                    || (isValidString(item.getEncryptId()) && !id.equals(item.getEncryptId()))) {
                filter("链接无效或岗位编号不一致");
                if (item != null && item.getSelectedBatchId() != null) {
                    stopRun("岗位编号已变化，请重新核对本批");
                    break;
                }
                log.warn("候选岗位缺少有效的 Boss 详情链接，跳过: id={}", item != null ? item.getId() : null);
                continue;
            }
            if (Boolean.TRUE.equals(config.getDebugger())) {
                stopRun("调试模式不发送，请关闭调试后再投递");
                break;
            }
            var card = safetyGuard.checkBeforeCardClick();
            if (card.shouldStopRun()) {
                stopRun(card.reason());
                break;
            }
            if (deliveryBlocked()) break;
            if (!seenPostings.add(id)) {
                filter("本轮已检查");
                if (item.getSelectedBatchId() != null) resumeMatchService.skipSelected(item, Reason.ALREADY);
                continue;
            }
            if (resumeMatchService != null && resumeMatchService.findDeliveredPlatformCrossPlatform(
                    "boss", item.getCompanyName(), item.getJobName()) != null) {
                filter("已跨平台操作");
                stopRun("同类岗位已操作，请重新核对本批");
                break;
            }
            if (item.getDeliveryReview() == null || !DeliverySelection.readyForItem(resumeMatchService, candidates, i, "boss")) {
                stopRun("岗位、门槛或材料已变化，请重新核对本批");
                break;
            }
            bossService.attachBossFacts(List.of(item));
            if (bossService.isPostingClosed(id) || (item.getBossFacts() != null && item.getBossFacts().closed())) {
                filter("岗位已关闭");
                resumeMatchService.skipSelected(item, Reason.CLOSED);
                continue;
            }
            boolean manualReview = resumeMatchService != null && resumeMatchService.isManualReviewCandidate(item);
            if (!("MATCH".equals(item.getDecision()) || manualReview) || !Integer.valueOf(0).equals(item.getDelivered())
                    || (item.getBossFacts() != null && item.getBossFacts().blocked())) {
                filter("已操作或命中过滤规则");
                resumeMatchService.skipSelected(item, Reason.FILTERED);
                continue;
            }
            com.getjobs.worker.common.DeliverySafetyGuard.CheckResult guard =
                    safetyGuard.checkBeforeDelivery(item.getCompanyName(), item.getJobName(), blackCompanyRoles);
            if (guard.decision() == com.getjobs.worker.common.DeliverySafetyGuard.Decision.SKIP_COMPANY_ROLE_REJECTED) {
                filter("同公司同类拒投");
                resumeMatchService.skipSelected(item, Reason.FILTERED);
                log.info("被过滤：{}", guard.reason());
                continue;
            }
            if (guard.shouldStopRun()) {
                log.warn("[Boss] {}", guard.reason());
                stopRun(guard.reason());
                break;
            }
            Job job = new Job();
            job.setCompanyName(item.getCompanyName() != null ? item.getCompanyName() : "");
            job.setJobName(item.getJobName() != null ? item.getJobName() : "");
            job.setSalary(item.getSalary() != null ? item.getSalary() : "");
            job.setJobArea(item.getLocation() != null ? item.getLocation() : "");
            job.setJobInfo(item.getJdSummary() != null ? item.getJdSummary() : "");
            if (progressCallback != null) {
                progressCallback.accept("核对已选沟通岗位：" + job.getJobName(), i + 1, total);
            }
            String preferredMsg = item.getDeliveryReview().message();
            resumeMatchService.checkSelectedItem(item);
            if (!recordDetailAttempt()) break;
            if (deliverOnDetailPage(item.getKeyword() != null ? item.getKeyword() : "", job, item.getJobUrl(), preferredMsg, null, item)) {
                delivered++;
                if (!limitReached) safetyGuard.humanPacedWaitAndMaybeBreak(this::isStopRequested, this::emitStatus);
            } else if (item.getSelectedBatchId() != null && !limitReached && !safetyGuard.isTripped()
                    && !isStopRequested()) {
                if (!resumeMatchService.selectionSettled(List.of(item))) {
                    if (resumeMatchService.deferBeforeAttempt(item)
                            && resumeMatchService.selectionSettled(List.of(item))) {
                        if (progressCallback != null) {
                            progressCallback.accept("当前岗位未进入发送步骤，已单岗待核实；继续处理其他岗位", i + 1, total);
                        }
                        safetyGuard.humanPacedWaitAndMaybeBreak(this::isStopRequested, this::emitStatus);
                    } else {
                        stopRun("当前岗位或页面结果不明确，已暂停本批，请核实");
                    }
                } else {
                    safetyGuard.humanPacedWaitAndMaybeBreak(this::isStopRequested, this::emitStatus);
                }
            }
            if (limitReached || safetyGuard.isTripped()) break;
        }
        return delivered;
    }

    private boolean isStopRequested() {
        return Thread.currentThread().isInterrupted()
                || (shouldStopCallback != null && Boolean.TRUE.equals(shouldStopCallback.get()));
    }

    private void emitStatus(String msg) {
        if (progressCallback != null && msg != null) {
            progressCallback.accept(msg, 0, 0);
        }
    }

    /**
     * 获取结果列表
     */
    public List<Job> getResultList() {
        return new ArrayList<>(resultList);
    }

    /**
     * 更新黑名单（从聊天记录中）
     */
    public Map<String, Set<String>> updateBlacklistFromChats() {
        page.navigate("https://www.zhipin.com/web/geek/chat");
        PlaywrightUtil.sleep(3);

        int newBlacklistCount = 0;
        boolean shouldBreak = false;
        while (!shouldBreak) {
            try {
                Locator bottomLocator = page.locator(FINISHED_TEXT);
                if (bottomLocator.count() > 0 && "没有更多了".equals(bottomLocator.textContent())) {
                    shouldBreak = true;
                }
            } catch (Exception ignore) {
            }

            Locator items = page.locator(CHAT_LIST_ITEM);
            int itemCount = items.count();

            for (int i = 0; i < itemCount; i++) {
                try {
                    Locator companyElements = page.locator(COMPANY_NAME_IN_CHAT);
                    Locator messageElements = page.locator(LAST_MESSAGE);

                    if (i >= companyElements.count() || i >= messageElements.count()) {
                        break;
                    }

                    String companyName = null;
                    String message = null;
                    int retryCount = 0;

                    while (true) {
                        try {
                            companyName = companyElements.nth(i).textContent();
                            message = messageElements.nth(i).textContent();
                            break;
                        } catch (Exception e) {
                            retryCount++;
                            if (retryCount >= 2) {
                                log.info("尝试获取元素文本2次失败，放弃本次获取");
                                break;
                            }
                            log.info("页面元素已变更，正在重试第{}次获取元素文本...", retryCount);
                            PlaywrightUtil.sleep(1);
                        }
                    }

                    if (companyName != null && message != null) {
                        boolean match = message.contains("不") || message.contains("感谢") || message.contains("但")
                                || message.contains("遗憾") || message.contains("需要本") || message.contains("对不");
                        boolean nomatch = message.contains("不是") || message.contains("不生");
                        if (match && !nomatch) {
                            companyName = companyName.replaceAll("\\.{3}", "").trim();
                            String chatJobTitle = null;
                            try {
                                Locator jobTitleLoc = items.nth(i).locator(".name-box .job-name, .job-name, .title-box .job-name").first();
                                if (jobTitleLoc.count() > 0) {
                                    chatJobTitle = jobTitleLoc.textContent();
                                }
                            } catch (Exception ignored) {}

                            if (companyName.matches(".*(\\p{IsHan}{2,}|[a-zA-Z]{4,}).*")) {
                                String roleKey = com.getjobs.application.service.RoleFamilyNormalizer.buildCompanyRoleKey(companyName, chatJobTitle);
                                if (!roleKey.isEmpty()) {
                                    if (blackCompanyRoles == null) blackCompanyRoles = new HashSet<>();
                                    if (blackCompanyRoles.add(roleKey)) {
                                        bossService.addCompanyRoleRejection(companyName, chatJobTitle);
                                        newBlacklistCount++;
                                        log.info("新增同司同类拒投规则：【{}】（原岗位：{}），信息：【{}】", roleKey, chatJobTitle, message);
                                    }
                                } else if (blackCompanies == null || blackCompanies.stream().noneMatch(companyName::contains)) {
                                    if (blackCompanies == null) blackCompanies = new HashSet<>();
                                    blackCompanies.add(companyName);
                                    bossService.addBlacklist("company", companyName);
                                    newBlacklistCount++;
                                    log.info("黑名单公司：【{}】（聊天项未含岗位名，降级公司级），信息：【{}】", companyName, message);
                                }
                            }
                        }
                    }
                } catch (Exception e) {
                    log.error("寻找黑名单公司异常...", e);
                }
            }

            try {
                Locator scrollElement = page.locator(SCROLL_LOAD_MORE);
                if (scrollElement.count() > 0) {
                    scrollElement.scrollIntoViewIfNeeded();
                } else {
                    page.evaluate("window.scrollTo(0, document.body.scrollHeight);");
                }
            } catch (Exception e) {
                log.error("滚动元素出错", e);
                break;
            }
        }
        log.info("黑名单公司数量：{}，本次新增：{}", (blackCompanies != null ? blackCompanies.size() : 0), newBlacklistCount);

        Map<String, Set<String>> result = new HashMap<>();
        result.put("blackCompanies", new HashSet<>(blackCompanies != null ? blackCompanies : Collections.emptySet()));
        result.put("blackRecruiters", new HashSet<>(blackRecruiters != null ? blackRecruiters : Collections.emptySet()));
        result.put("blackJobs", new HashSet<>(blackJobs != null ? blackJobs : Collections.emptySet()));
        result.put("blackCompanyRoles", new HashSet<>(blackCompanyRoles != null ? blackCompanyRoles : Collections.emptySet()));
        return result;
    }

    private void postJobByCity(String cityCode) {
        List<String> keywords = config != null ? config.getKeywords() : null;
        if (keywords == null || keywords.isEmpty()) {
            stopReason = "未设置岗位关键词";
            log.warn("Boss 投递配置缺少关键词，跳过城市 {}", cityCode);
            return;
        }
        List<String> shuffledKeywords = com.getjobs.worker.common.HumanBehaviorPacer.shuffledCopy(keywords);
        String searchUrl = getSearchUrl(cityCode);
        for (int kwIdx = 0; kwIdx < shuffledKeywords.size(); kwIdx++) {
            String keyword = shuffledKeywords.get(kwIdx);
            // 检查是否需要停止、触及额度或已触发人工接管熔断
            if (isStopRequested() || safetyGuard.isTripped() || limitReached) {
                if (progressCallback != null && isStopRequested()) {
                    progressCallback.accept("用户取消投递", 0, 0);
                }
                return;
            }

            int postCount = 0;
            // 使用 URLEncoder 对关键词进行编码
            String encodedKeyword = URLEncoder.encode(keyword, StandardCharsets.UTF_8);

            String url = searchUrl + (searchUrl.contains("?") ? "&" : "?") + "query=" + encodedKeyword;
            // 单个关键词失败不该让整个投递任务中止，下面整段都包在 try 里
            try {
            // 进列表页 + 等列表渲染，整段带重试
            openJobListWithRetry(keyword, url, cityCode);

            // 1. 分段按需浏览 + 点击前 DOM 预过滤（彻底取消“一口气滚完 300 条再顺序盲点 200 张卡片”的高风险行为）
            int maxDetailClicksForKeyword = scanOnlyMode
                    ? Math.min(
                            (scanMaxJobsPerKeyword != null && scanMaxJobsPerKeyword > 0 ? scanMaxJobsPerKeyword : 20),
                            safetyGuard.getMaxCardsPerKeyword())
                    : safetyGuard.getMaxCardsPerKeyword();
            int maxDomScanForKeyword = Math.min(120, Math.max(maxDetailClicksForKeyword * 2, 40));
            int detailClicksInKeyword = 0;
            int preFilteredInKeyword = 0;
            int cardIdx = 0;
            boolean swapFirstPair = false;
            int staleHits = 0;

            log.info("【{}】开始分段护号浏览（本词详情上限 {} 次，列表预检上限 {} 条，模式：{}）",
                    keyword, maxDetailClicksForKeyword, maxDomScanForKeyword, safetyGuard.getPreset().label);

            while (cardIdx < maxDomScanForKeyword && detailClicksInKeyword < maxDetailClicksForKeyword) {
                if (isStopRequested()) {
                    if (progressCallback != null) progressCallback.accept("用户取消投递", detailClicksInKeyword, maxDetailClicksForKeyword);
                    return;
                }
                if (safetyGuard.isTripped() || limitReached) {
                    return;
                }
                // 每次点击前先检查主列表页是否已被弹到验证/登录页或弹出滑块层
                if (checkMainPageRiskAndTrip(keyword)) {
                    return;
                }
                // 双维度配额：每轮/跨轮 1 小时详情点击上限 + 单次最长连续运行时长上限
                com.getjobs.worker.common.DeliverySafetyGuard.CheckResult clickGuard = safetyGuard.checkBeforeCardClick();
                if (clickGuard.shouldStopRun()) {
                    log.warn("[Boss][护号收尾] {}", clickGuard.reason());
                    stopRun(clickGuard.reason());
                    return;
                }
                if (scanOnlyMode && resumeMatchService != null) {
                    String block = resumeMatchService.bossStartBlock(true);
                    if (block != null) {
                        stopRun(block);
                        return;
                    }
                }
                if (!scanOnlyMode && deliveryBlocked()) return;

                // 若当前下标已到已加载卡片末尾，按需温和向下滚动 1–2 屏加载下一批
                int loadedCount = countJobCards();
                if (cardIdx >= loadedCount) {
                    boolean loadedMore = false;
                    int noGrowthRounds = 0;
                    for (int scrollTry = 0; scrollTry < 4; scrollTry++) {
                        if (isStopRequested() || checkMainPageRiskAndTrip(keyword)) {
                            return;
                        }
                        try {
                            Locator footer = page.locator("div#footer, #footer");
                            boolean footerVisible = footer.count() > 0 && footer.first().isVisible();
                            if (footerVisible && noGrowthRounds >= 1) {
                                break;
                            }
                            page.evaluate("() => window.scrollBy({top: Math.floor(window.innerHeight * 1.1), behavior: 'smooth'})");
                            com.getjobs.worker.common.HumanBehaviorPacer.lazyLoadScrollPause(safetyGuard.getPreset(), this::isStopRequested);
                            int nextCount = countJobCards();
                            if (nextCount > loadedCount) {
                                loadedCount = nextCount;
                                loadedMore = true;
                                break;
                            }
                            noGrowthRounds++;
                        } catch (Exception e) {
                            if (!isStaleObjectError(e)) {
                                throw e;
                            }
                            staleHits++;
                            if (staleHits > 15) {
                                break;
                            }
                            PlaywrightUtil.sleep(1);
                        }
                    }
                    if (!loadedMore && cardIdx >= countJobCards()) {
                        log.info("【{}】列表已无更多可加载岗位（共预检 {} 条，点击详情 {} 次，预过滤免点击 {} 条）",
                                keyword, cardIdx, detailClicksInKeyword, preFilteredInKeyword);
                        break;
                    }
                }

                // 首卡通常已展开。先处理第二张再回到第一张，避免为切换而额外请求一次详情。
                if (cardIdx == 0) swapFirstPair = loadedCount > 1;
                int index = cardIdx++;
                int i = swapFirstPair && index < 2 ? 1 - index : index;
                int count = Math.min(maxDomScanForKeyword, Math.max(countJobCards(), i + 1));

                // 重新获取卡片，避免元素过期
                Locator cards = page.locator("//ul[contains(@class, 'rec-job-list')]//li[contains(@class, 'job-card-box')]");
                int visibleCardCount = cards.count();
                if (i >= visibleCardCount) {
                    break;
                }
                Locator currentCard = cards.nth(i);

                // 点击前 DOM 预过滤：直接读左侧卡片标题/公司/薪资，明显外包/黑名单/超薪资/实习/已投直接跳过，不触发 detail.json！
                CardPreview preview = readCardPreview(currentCard);
                String previewId = preview == null ? null : extractEncryptId(preview.url());
                if (resumeMatchService != null && resumeMatchService.isPostingExcluded("boss", previewId,
                        preview == null ? null : preview.url())) continue;
                inspected++;
                if (previewId != null && seenPostings.contains(previewId)) {
                    filter("本轮重复岗位");
                    continue;
                }
                PreFilterDecision preDecision = evaluateCardPreFilter(preview, keyword);
                if (preDecision != null) {
                    preFilteredInKeyword++;
                    filter("列表预过滤");
                    log.info("[Boss][点击前预过滤] 免触发详情接口跳过 | {} | 公司：{} | 岗位：{} | 薪资：{}",
                            preDecision.reason(),
                            preview.companyName(),
                            preview.jobName(),
                            preview.salary());
                    saveBossCandidate(keyword, preview.companyName(), preview.jobName(), preview.salary(),
                            preview.location(), previewId == null ? null : postingUrl(previewId), previewId, "", preDecision.score(), preDecision.decision(),
                            "", preDecision.reason(), null, false);
                    com.getjobs.worker.common.HumanBehaviorPacer.preFilterGlancePause(safetyGuard.getPreset(), this::isStopRequested);
                    continue;
                }

                // 通过点击前预检，平滑移入视口并触发详情加载（显式 12 秒超时，拒绝 30 秒长挂盲等）
                if (i > 1) {
                    com.getjobs.worker.common.HumanBehaviorPacer.smoothScrollIntoView(page, currentCard, this::isStopRequested);
                }
                Response detailResp = null;
                Page.WaitForResponseOptions detailWaitOpts = new Page.WaitForResponseOptions().setTimeout(12_000);
                if (!recordDetailAttempt()) return;
                try {
                    detailResp = page.waitForResponse(r -> r.url() != null
                            && r.url().startsWith(BOSS_HOME_URL + "/wapi/zpgeek/job/detail.json")
                            && "GET".equalsIgnoreCase(r.request().method()), detailWaitOpts, currentCard::click);
                } catch (PlaywrightException clickEx) {
                    log.debug("等待岗位详情响应异常 (index={}): {}", i, clickEx.getClass().getSimpleName());
                }
                detailClicksInKeyword++;
                if (isStopRequested() || safetyGuard.isTripped()) return;
                com.getjobs.worker.common.HumanBehaviorPacer.interruptibleSleepMillis(750L, this::isStopRequested);

                // 统一从请求返回的 JSON 中获取数据并做过滤
                String jobName = null;
                String jobSalary = null;
                java.util.List<String> tags = new java.util.ArrayList<>();
                String jobDesc = null;
                String bossName = null;
                String bossActive = null;
                String bossCompany = null;
                String bossJobTitle = null;
                String jobEncryptId = null;
                String detailUrlHint = null;

                if (detailResp == null) {
                    if (resumeMatchService != null) resumeMatchService.noteUnavailableDetail(previewId);
                    note("详情未响应，待核实");
                    log.warn("点击岗位卡片未收到详情响应，先核查风控状态再决定是否熔断 (index={})", i);
                    if (checkMainPageRiskAndTrip(keyword)) {
                        return;
                    }
                    if (safetyGuard.recordErrorAndCheckBreaker("BOSS直聘", "点击卡片连续未收到详情响应（疑似风控拦截或会话失效）",
                            accountRiskService != null ? null : notificationService)) {
                        if (accountRiskService != null) {
                            accountRiskService.raiseHumanTakeoverAlert("BOSS直聘", safetyGuard.getTrippedReason());
                        }
                        emitStatus("[风控熔断] " + safetyGuard.getTrippedReason());
                        return;
                    }
                    continue;
                }
                try {
                    String body = detailResp.text();
                    // 从 JSON 构建用于投递与过滤的字段
                    org.json.JSONObject root = new org.json.JSONObject(body);
                    org.json.JSONObject zpData = root.optJSONObject("zpData");
                    org.json.JSONObject jobInfo = zpData != null ? zpData.optJSONObject("jobInfo") : null;
                    org.json.JSONObject brand = zpData != null ? zpData.optJSONObject("brandComInfo") : null;
                    org.json.JSONObject boss = zpData != null ? zpData.optJSONObject("bossInfo") : null;

                    if (!detailResp.ok() || root.optInt("code", -1) != 0 || jobInfo == null) {
                        if (resumeMatchService != null) resumeMatchService.noteUnavailableDetail(previewId);
                        note("详情不可用，待核实");
                        log.warn("岗位详情 JSON 缺少 jobInfo（code={}），核查风控状态 (index={})", root.optInt("code", -1), i);
                        if (checkMainPageRiskAndTrip(keyword)) {
                            return;
                        }
                        if (safetyGuard.recordErrorAndCheckBreaker("BOSS直聘", "详情接口返回异常响应（code=" + root.optInt("code", -1) + "）",
                                accountRiskService != null ? null : notificationService)) {
                            if (accountRiskService != null) {
                                accountRiskService.raiseHumanTakeoverAlert("BOSS直聘", safetyGuard.getTrippedReason());
                            }
                            emitStatus("[风控熔断] " + safetyGuard.getTrippedReason());
                            return;
                        }
                        continue;
                    }
                    jobEncryptId = jobInfo.optString("encryptId", "");
                    if (!jobEncryptId.matches("[\\w-]{1,128}") || (previewId != null && !previewId.equals(jobEncryptId))) {
                        if (resumeMatchService != null) resumeMatchService.noteUnavailableDetail(previewId);
                        note("详情编号不符，待核实");
                        continue;
                    }
                    // 列表缺少链接时，到这里才能核对编号；已经发生的详情访问仍照常计入额度。
                    if (previewId == null && resumeMatchService != null
                            && resumeMatchService.isPostingExcluded("boss", jobEncryptId, null)) continue;
                    boolean closed = observeDetail(zpData);
                    safetyGuard.recordCardClickSuccess();
                    if (!seenPostings.add(jobEncryptId)) {
                        filter("本轮重复岗位");
                        continue;
                    }
                    if (closed) {
                        filter("岗位已关闭");
                        continue;
                    }

                    jobName = jobInfo.optString("jobName", "");
                    jobSalary = jobInfo.optString("salaryDesc", "");
                    String city = jobInfo.optString("locationName", "");
                    String exp = jobInfo.optString("experienceName", "");
                    String deg = jobInfo.optString("degreeName", "");
                    if (!city.isEmpty()) tags.add(city);
                    if (!exp.isEmpty()) tags.add(exp);
                    if (!deg.isEmpty()) tags.add(deg);
                    jobDesc = jobInfo.optString("postDescription", "");
                    detailUrlHint = postingUrl(jobEncryptId);

                    if (boss != null) {
                        bossName = boss.optString("name", "");
                        bossActive = boss.optString("activeTimeDesc", "");
                        bossJobTitle = boss.optString("title", "");
                    }

                    if (brand != null) {
                        bossCompany = brand.optString("brandName", "");
                    }
                } catch (Throwable e) {
                    note("详情解析或保存失败");
                    log.warn("点击卡片后解析岗位详情失败：{}", e.getClass().getSimpleName());
                    if (checkMainPageRiskAndTrip(keyword)) {
                        return;
                    }
                    String errHint = e.getMessage() != null && e.getMessage().contains("navigated away")
                            ? "页面发生异常跳转（疑似触发 Boss 安全验证）"
                            : "岗位详情响应解析失败";
                    if (safetyGuard.recordErrorAndCheckBreaker("BOSS直聘", errHint,
                            accountRiskService != null ? null : notificationService)) {
                        if (accountRiskService != null) {
                            accountRiskService.raiseHumanTakeoverAlert("BOSS直聘", safetyGuard.getTrippedReason());
                        }
                        emitStatus("[风控熔断] " + safetyGuard.getTrippedReason());
                        return;
                    }
                    safetyGuard.paceCardBrowse(page, "div.job-detail-box, .job-detail-body", 0, this::isStopRequested, this::emitStatus);
                    continue;
                }

                // 每次切卡片浏览 JD 时均执行类人阅读停顿、温和滚动与阶段休整（抓岗模式与跳过时同样护号）
                safetyGuard.paceCardBrowse(page, "div.job-detail-box, .job-detail-body, .job-sec-text",
                        jobDesc != null ? jobDesc.length() : 0, this::isStopRequested, this::emitStatus);
                if (isStopRequested()) {
                    progressCallback.accept("用户取消投递", i + 1, count);
                    return;
                }

                // 过滤（全部基于 JSON 字段），并输出过滤原因 + 记入候选匹配记录供界面可视化追溯
                String locationText = String.join(", ", tags);
                String outsourcingReason = com.getjobs.worker.common.JobRelevanceFilter.findOutsourcingReason(
                        bossCompany, jobName, jobDesc);
                if (outsourcingReason != null) {
                    filter("外包或驻场");
                    log.info("被过滤：{} | 公司：{} | 岗位：{}", outsourcingReason, bossCompany != null ? bossCompany : "", jobName != null ? jobName : "");
                    saveBossCandidate(keyword, bossCompany, jobName, jobSalary, locationText, detailUrlHint, jobEncryptId, jobDesc,
                            0, "SKIP_OUTSOURCING", "", outsourcingReason, null, false);
                    continue;
                }
                String blacklistReason = com.getjobs.worker.common.JobRelevanceFilter.findBlacklistReason(
                        bossCompany, jobName, bossJobTitle, blackCompanies, blackJobs, blackRecruiters);
                if (blacklistReason != null) {
                    filter("命中黑名单");
                    log.info("被过滤：{} | 公司：{} | 岗位：{} | 招聘者：{}", blacklistReason, bossCompany != null ? bossCompany : "", jobName != null ? jobName : "", bossJobTitle != null ? bossJobTitle : "");
                    saveBossCandidate(keyword, bossCompany, jobName, jobSalary, locationText, detailUrlHint, jobEncryptId, jobDesc,
                            0, "SKIP_BLACKLIST", "", blacklistReason, null, false);
                    continue;
                }
                if (jobSalary != null && !jobSalary.isBlank() && isSalaryNotExpected(jobSalary)) {
                    filter("薪资不符");
                    log.info("被过滤：薪资不符合期望 | 公司：{} | 岗位：{} | 薪资：{} | 期望：{}", bossCompany != null ? bossCompany : "", jobName != null ? jobName : "", jobSalary, config.getExpectedSalary());
                    saveBossCandidate(keyword, bossCompany, jobName, jobSalary, locationText, detailUrlHint, jobEncryptId, jobDesc,
                            10, "SKIP_SALARY", "", "薪资(" + jobSalary + ")不在期望范围" + config.getExpectedSalary(), null, false);
                    continue;
                }
                // HR活跃状态过滤：遵循配置的 deadStatus 列表及包含“年”字的不活跃状态
                boolean hrInactiveByYear = bossActive != null && bossActive.contains("年");
                boolean hrInactiveByConfig = bossActive != null && config.getDeadStatus() != null
                        && !config.getDeadStatus().isEmpty()
                        && containsDeadStatus(bossActive, config.getDeadStatus());
                if (Boolean.TRUE.equals(config.getFilterDeadHR()) && (hrInactiveByYear || hrInactiveByConfig)) {
                    filter("HR 活跃度不符");
                    log.info("被过滤：HR活跃状态不符 | 公司：{} | 岗位：{} | 活跃：{}", bossCompany != null ? bossCompany : "", jobName != null ? jobName : "", bossActive);
                    saveBossCandidate(keyword, bossCompany, jobName, jobSalary, locationText, detailUrlHint, jobEncryptId, jobDesc,
                            15, "SKIP_DEAD_HR", "", "HR活跃状态不符：" + bossActive, null, false);
                    continue;
                }
                if (resumeMatchService != null) {
                    String dupPlatform = resumeMatchService.findDeliveredPlatformCrossPlatform("boss", bossCompany, jobName);
                    if (dupPlatform != null) {
                        filter("已跨平台操作");
                        String dupReason = "已在 " + dupPlatform + " 投递过同公司同类岗位，自动跨平台去重跳过";
                        log.info("[Boss] 跨平台去重跳过 | 公司：{} | 岗位：{} | 原平台：{}", bossCompany, jobName, dupPlatform);
                        saveBossCandidate(keyword, bossCompany, jobName, jobSalary, locationText, detailUrlHint, jobEncryptId, jobDesc,
                                0, "SKIP_DUPLICATE", "", dupReason, null, false, null, null);
                        continue;
                    }
                }
                com.getjobs.worker.common.DeliverySafetyGuard.CheckResult guard =
                        safetyGuard.checkBeforeDelivery(bossCompany, jobName, blackCompanyRoles);
                if (guard.decision() == com.getjobs.worker.common.DeliverySafetyGuard.Decision.SKIP_COMPANY_ROLE_REJECTED) {
                    filter("同公司同类拒投");
                    log.info("被过滤：{}", guard.reason());
                    continue;
                }
                if (!scanOnlyMode && guard.shouldStopRun()) {
                    log.warn("[Boss] {}", guard.reason());
                    stopRun(guard.reason());
                    return;
                }

                // 创建Job对象（全部基于 JSON 字段）
                Job job = new Job();
                job.setHref(detailUrlHint);
                job.setJobName(jobName != null ? jobName : "");
                job.setSalary(jobSalary != null ? jobSalary : "");
                job.setJobArea(locationText);
                job.setCompanyName(bossCompany != null ? bossCompany : "");
                job.setRecruiter(bossName != null ? bossName : "");
                job.setJobInfo(jobDesc != null ? jobDesc : "");

                // 开启 AI（或抓岗打分预览模式）时，先在打开详情页和点击“立即沟通”之前做多简历自动路由 + 0-100 证据流打分
                String preGeneratedAiMessage = null;
                int minScore = resumeMatchService != null ? resumeMatchService.getMinScore() : com.getjobs.worker.common.JobRelevanceFilter.DEFAULT_MIN_SCORE;
                boolean scoring = scanOnlyMode || Boolean.TRUE.equals(config.getEnableAI());
                int candidateScore = 0;
                String matchedEvidence = "";
                String riskReason = "";
                String routedVersionId = null;
                String routedResumeLabel = null;
                if (resumeMatchService != null) {
                    com.getjobs.application.service.ResumeMatchService.SelectedResume sel =
                            resumeMatchService.selectBestResumeForJob(job.getJobName(), jobDesc, keyword);
                    routedVersionId = sel.versionId();
                    routedResumeLabel = sel.label();
                    if (scoring) {
                        com.getjobs.worker.common.JobRelevanceFilter.ScoreResult scoreRes =
                                com.getjobs.worker.common.JobRelevanceFilter.scoreJobWithAi(
                                        aiService, sel.text(), job.getCompanyName(), job.getJobName(),
                                        job.getSalary(), jobDesc, keyword, config.getSayHi(), minScore, true);
                        candidateScore = scoreRes.score();
                        matchedEvidence = scoreRes.matchedEvidence();
                        riskReason = scoreRes.riskReason();
                        if (!scoreRes.matched()) {
                            var saved = saveBossCandidate(keyword, bossCompany, jobName, jobSalary, locationText,
                                    detailUrlHint, jobEncryptId, jobDesc, candidateScore, scoreRes.decision(),
                                    matchedEvidence, riskReason, null, false, routedVersionId, routedResumeLabel);
                            if ("NO_AI".equals(scoreRes.decision())) {
                                if (saved != null) {
                                    note("未使用 AI 评分");
                                    if (progressCallback != null) progressCallback.accept(
                                            "已记录未评分岗位，请到「无 AI · 本人核对」查看：" + job.getJobName(), i + 1, count);
                                }
                                continue;
                            }
                            filter("SKIP_AI".equals(scoreRes.decision()) ? "评分未达标" : "评分待核实");
                            log.info("AI未达标或未判定（{}，门槛{}），跳过投递（未打开聊天） | 简历：{} | 公司：{} | 岗位：{} | 薪资：{} | 原因：{}",
                                    scoreRes.decision(), minScore, routedResumeLabel, job.getCompanyName(), job.getJobName(), job.getSalary(), riskReason);
                            if (progressCallback != null) {
                                progressCallback.accept("岗位未达标或需核实，已跳过：" + job.getJobName(), i + 1, count);
                            }
                            continue;
                        }
                        preGeneratedAiMessage = scoreRes.greeting();
                    }
                } else if (scoring) {
                    com.getjobs.worker.common.JobRelevanceFilter.ScoreResult scoreRes =
                            com.getjobs.worker.common.JobRelevanceFilter.scoreJobWithAi(
                                    aiService, null, job.getCompanyName(), job.getJobName(),
                                    job.getSalary(), jobDesc, keyword, config.getSayHi(), minScore, true);
                    candidateScore = scoreRes.score();
                    matchedEvidence = scoreRes.matchedEvidence();
                    riskReason = scoreRes.riskReason();
                    if (!scoreRes.matched()) {
                        filter("评分未达标或待核实");
                        continue;
                    }
                    preGeneratedAiMessage = scoreRes.greeting();
                }

                var candidate = saveBossCandidate(keyword, bossCompany, jobName, jobSalary, locationText, detailUrlHint, jobEncryptId, jobDesc,
                        candidateScore, scoring ? "MATCH" : "NO_AI", matchedEvidence, riskReason,
                        isValidString(preGeneratedAiMessage) ? preGeneratedAiMessage : config.getSayHi(), false,
                        routedVersionId, routedResumeLabel);
                if (candidate == null && resumeMatchService != null) continue;

                if (scanOnlyMode) {
                    eligible++;
                    scanMatchedCount++;
                    log.info("抓岗打分达标（仅预览不投递） | 分数：{} | 公司：{} | 岗位：{} | 亮点：{}",
                            candidateScore, job.getCompanyName(), job.getJobName(), matchedEvidence);
                    if (progressCallback != null) {
                        progressCallback.accept("已评分(" + candidateScore + "分) " + job.getCompanyName() + " · " + job.getJobName(), i + 1, count);
                    }
                    continue;
                }

                // 输出
                progressCallback.accept((scoring ? "正在申请(" + candidateScore + "分)：" : "未启用 AI 评分：" ) + jobName, i + 1, count);
                if (resumeSubmission(keyword, job, preGeneratedAiMessage, candidate)) {
                    postCount++;
                    if (limitReached) return;
                    safetyGuard.humanPacedWaitAndMaybeBreak(this::isStopRequested, this::emitStatus);
                }

                // 为避免点击下面的卡片触发页面刷新：在点击5个卡片之后，每次点击后适度下滑
                try {
                    if (i >= 5) {
                        page.evaluate("window.scrollBy(0, 140);");
                        PlaywrightUtil.sleep(1);
                    }
                } catch (Throwable ignore) {}

                // 按 wait_time 降速，别把风控刷出来
                pauseBetweenJobs();

                // 停顿期间可能已经被弹到安全验证页，发现后立即熔断并提醒人工处理
                if (checkMainPageRiskAndTrip(keyword)) {
                    return;
                }
            }
            log.info("【{}】本关键词分段处理结束 | 已投递：{} | 点击详情：{} 次 | 点击前预过滤免请求：{} 条",
                    keyword, postCount, detailClicksInKeyword, preFilteredInKeyword);
            } catch (Exception e) {
                note("关键词处理异常");
                log.error("关键词处理失败：{}", e.getClass().getSimpleName());
                if (progressCallback != null) {
                    progressCallback.accept("当前关键词处理失败，请检查平台页面和本机配置", 0, 0);
                }
            }
            if (kwIdx < shuffledKeywords.size() - 1 && !isStopRequested() && !safetyGuard.isTripped()) {
                safetyGuard.keywordSwitchCooldown(this::isStopRequested);
            }
        }
    }

    /**
     * 解析岗位详情 JSON 并进行入库与黑名单处理（只在点击卡片时调用）。
     */
    private boolean observeDetail(JSONObject zpData) {
        try {
            JSONObject jobInfo = zpData.getJSONObject("jobInfo");
            JSONObject brand = zpData.optJSONObject("brandComInfo");
            JSONObject bossInfo = zpData.optJSONObject("bossInfo");

            String encryptId = jobInfo.optString("encryptId", null);
            String encryptUserId = jobInfo.optString("encryptUserId", null);
            if (encryptUserId == null && bossInfo != null) {
                // 兼容部分页面字段落在 bossInfo 内
                encryptUserId = bossInfo.optString("encryptUserId", null);
                if (encryptUserId == null) {
                    // 进一步兼容可能的字段命名
                    encryptUserId = bossInfo.optString("encryptBossId", null);
                }
            }
            if (encryptId != null && encryptUserId != null) {
                encryptIdToUserId.put(encryptId, encryptUserId);
            }

            com.getjobs.application.entity.BossJobDataEntity entity = new com.getjobs.application.entity.BossJobDataEntity();
            entity.setJobName(jobInfo.optString("jobName", null));
            entity.setSalary(jobInfo.optString("salaryDesc", null));
            entity.setLocation(jobInfo.optString("locationName", null));
            entity.setExperience(jobInfo.optString("experienceName", null));
            entity.setDegree(jobInfo.optString("degreeName", null));
            entity.setJobDescription(jobInfo.optString("postDescription", null));
            entity.setRecruitmentStatus(jobInfo.optString("jobStatusDesc", null));
            entity.setCompanyAddress(jobInfo.optString("address", null));
            entity.setEncryptId(encryptId);
            entity.setEncryptUserId(encryptUserId);

            entity.setCompanyName(brand != null ? brand.optString("brandName", null) : null);
            entity.setIndustry(brand != null ? brand.optString("industryName", null) : null);
            entity.setIntroduce(brand != null ? brand.optString("introduce", null) : null);
            entity.setFinancingStage(brand != null ? brand.optString("stageName", null) : null);
            entity.setCompanyScale(brand != null ? brand.optString("scaleName", null) : null);

            entity.setHrName(bossInfo != null ? bossInfo.optString("name", null) : null);
            entity.setHrPosition(bossInfo != null ? bossInfo.optString("title", null) : null);
            entity.setHrActiveStatus(bossInfo != null ? bossInfo.optString("activeTimeDesc", null) : null);

            if (encryptId != null && !encryptId.isEmpty()) {
                entity.setJobUrl("https://www.zhipin.com/job_detail/" + encryptId + ".html");
            }

            // 黑名单处理
            String companyName = entity.getCompanyName() != null ? entity.getCompanyName() : "";
            String positionName = entity.getJobName() != null ? entity.getJobName() : "";
            String hrPosition = entity.getHrPosition() != null ? entity.getHrPosition() : "";
            boolean filtered = com.getjobs.worker.common.JobRelevanceFilter.findBlacklistReason(
                    companyName, positionName, hrPosition, blackCompanies, blackJobs, blackRecruiters) != null
                    || com.getjobs.application.service.RoleFamilyNormalizer.matchesAny(blackCompanyRoles, companyName, positionName);

            // HR活跃状态过滤：开启过滤且活跃描述包含“年”，则标记为已过滤，但仍入库
            if (!filtered && Boolean.TRUE.equals(config.getFilterDeadHR())) {
                String hrActive = entity.getHrActiveStatus();
                if (hrActive != null && hrActive.contains("年")) {
                    filtered = true;
                }
            }

            entity.setDeliveryStatus(filtered ? "已过滤" : "未投递");

            return bossService.observeBossJob(entity);
        } catch (RuntimeException e) {
            log.warn("岗位状态未能刷新：{}", e.getClass().getSimpleName());
            throw e;
        }
    }

    public String decodeSalary(String text) {
        Map<Character, Character> fontMap = new HashMap<>();
        fontMap.put('\uE8F0', '0');
        fontMap.put('\uE8F1', '1');
        fontMap.put('\uE8F2', '2');
        fontMap.put('\uE8F3', '3');
        fontMap.put('\uE8F4', '4');
        fontMap.put('\uE8F5', '5');
        fontMap.put('\uE8F6', '6');
        fontMap.put('\uE8F7', '7');
        fontMap.put('\uE8F8', '8');
        fontMap.put('\uE8F9', '9');
        StringBuilder result = new StringBuilder();
        for (char c : text.toCharArray()) {
            result.append(fontMap.getOrDefault(c, c));
        }
        return result.toString();
    }

    // 安全获取单个文本内容
    public String safeText(Locator root, String selector) {
        Locator node = root.locator(selector);
        try {
            if (node.count() > 0 && node.innerText() != null) {
                return node.innerText().trim();
            }
        } catch (Exception e) {
            // ignore
        }
        return "";
    }

    // 安全获取多个文本内容
    public List<String> safeAllText(Locator root, String selector) {
        try {
            return root.locator(selector).allInnerTexts();
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    // Boss姓名+活跃状态拆分
    public String[] splitBossName(String raw) {
        String[] bossParts = raw.trim().split("\\s+");
        String bossName = bossParts[0];
        String bossActive = bossParts.length > 1 ? String.join(" ", Arrays.copyOfRange(bossParts, 1, bossParts.length)) : "";
        return new String[]{bossName, bossActive};
    }

    // Boss公司+职位拆分
    public String[] splitBossTitle(String raw) {
        String[] parts = raw.trim().split(" · ");
        String company = parts[0];
        String job = parts.length > 1 ? parts[1] : "";
        return new String[]{company, job};
    }

    // 匹配命中词条（用于日志输出过滤原因）
    private String findMatchedTerm(java.util.Collection<String> patterns, String text) {
        if (patterns == null || text == null) return null;
        try {
            for (String p : patterns) {
                if (p != null && !p.isEmpty() && text.contains(p)) {
                    return p;
                }
            }
        } catch (Exception ignore) {
        }
        return null;
    }

    public static String buildSearchUrl(BossConfig config, String cityCode) {
        String baseUrl = "https://www.zhipin.com/web/geek/jobs";
        if (config == null) {
            return baseUrl;
        }
        List<String> params = new ArrayList<>();
        addParam(params, JobUtils.appendParam("city", cityCode));
        addParam(params, JobUtils.appendParam("jobType", config.getJobType()));
        addParam(params, JobUtils.appendListParam("salary", config.getSalary()));
        addParam(params, JobUtils.appendListParam("experience", config.getExperience()));
        addParam(params, JobUtils.appendListParam("degree", config.getDegree()));
        addParam(params, JobUtils.appendListParam("scale", config.getScale()));
        addParam(params, JobUtils.appendListParam("industry", config.getIndustry()));
        addParam(params, JobUtils.appendListParam("stage", config.getStage()));
        if (params.isEmpty()) {
            return baseUrl;
        }
        return baseUrl + "?" + String.join("&", params);
    }

    private static void addParam(List<String> params, String param) {
        if (param == null || param.isEmpty()) {
            return;
        }
        params.add(param.startsWith("&") ? param.substring(1) : param);
    }

    private String getSearchUrl(String cityCode) {
        return buildSearchUrl(config, cityCode);
    }

    /**
     * 进入岗位列表页。
     * <p>
     * 优先模拟真人路径：回首页 -> 在搜索框里逐字输入关键词 -> 点搜索按钮，
     * 而不是冷启动直接把拼好的列表页 URL 丢给浏览器。
     * <p>
     * UI 搜索只能带上关键词和首页当前城市，config 里的城市/薪资/经验等筛选项仍然只能靠 URL，
     * 所以落地之后如果条件对不上，会再做一次同标签页跳转 —— 此时已经是热会话 + 同源 referer，
     * 和冷启动直闯不是一回事。UI 搜索任何一步失败都会退回原来的直接跳转，不影响主流程。
     */
    private void openJobList(String keyword, String targetUrl, String cityCode) {
        boolean uiSearchDone = USE_UI_SEARCH && searchFromHomePage(keyword);
        if (!uiSearchDone) {
            navigateToJobList(targetUrl);
        } else if (needsUrlFilters(targetUrl, cityCode)) {
            log.info("【{}】UI搜索已落地，补充筛选条件跳转：{}", keyword, targetUrl);
            navigateToJobList(targetUrl);
        }
        warnIfSecurityCheck(keyword);
    }

    /**
     * 在 Boss 首页搜索框里做一次真实的 UI 搜索。
     *
     * @return 是否成功落到岗位列表页
     */
    private boolean searchFromHomePage(String keyword) {
        try {
            String current = page.url();
            if (current == null || !current.startsWith(BOSS_HOME_URL) || current.contains("/web/geek/")) {
                navigateTo(BOSS_HOME_URL);
            }
            // 首页落地后还会自己跳一次（/shanghai/?seoRefer=index 之类），
            // 不等它跳完就找搜索框，会卡在 "waiting for navigation to finish" 直到超时
            waitForPageSettled();

            Locator input = page.locator(HOME_SEARCH_INPUT).first();
            input.waitFor(new Locator.WaitForOptions().setTimeout(10_000));
            input.click();
            input.fill("");
            // 逐字输入，模拟真人打字节奏；一次性 fill 在输入行为层面太干净了
            input.pressSequentially(keyword, new Locator.PressSequentiallyOptions().setDelay(140));
            PlaywrightUtil.sleep(1);

            Locator searchBtn = page.locator(HOME_SEARCH_BUTTON).first();
            if (searchBtn.count() > 0) {
                searchBtn.click();
            } else {
                input.press("Enter");
            }
            // 表单提交是当前标签页跳转；若 Boss 改成新开标签页，这里会超时并退回直接跳转
            page.waitForURL("**/web/geek/jobs**", new Page.WaitForURLOptions().setTimeout(15_000));
            log.info("【{}】已通过首页搜索框进入岗位列表：{}", keyword, page.url());
            return true;
        } catch (Exception e) {
            log.warn("【{}】首页UI搜索失败，退回直接跳转：{}", keyword, e.getMessage());
            return false;
        }
    }

    /**
     * UI 搜索落地后，判断还需不需要用 URL 把筛选条件补上。
     */
    private boolean needsUrlFilters(String targetUrl, String cityCode) {
        String landed = page.url();
        if (landed == null) {
            return true;
        }
        // 首页搜索用的是首页当前城市，不一定等于配置里的城市
        if (cityCode != null && !cityCode.isEmpty() && !landed.contains("city=" + cityCode)) {
            return true;
        }
        // 除 city/query 外还有别的筛选项（薪资、经验、学历……），UI 搜索带不上
        int queryStart = targetUrl.indexOf('?');
        if (queryStart < 0) {
            return false;
        }
        for (String param : targetUrl.substring(queryStart + 1).split("&")) {
            int eq = param.indexOf('=');
            String name = eq < 0 ? param : param.substring(0, eq);
            String value = eq < 0 ? "" : param.substring(eq + 1);
            if (value.isEmpty() || "city".equals(name) || "query".equals(name)) {
                continue;
            }
            return true;
        }
        return false;
    }

    private void navigateToJobList(String url) {
        navigateTo(url);
    }

    /**
     * 导航并重试一次。
     * <p>
     * Boss 页面自己会做客户端跳转，撞上时 Playwright 报 net::ERR_ABORTED；
     * 这类失败重试一次基本就过了，不该让整个投递任务因此中止。
     */
    private void navigateTo(String url) {
        // Boss 的 SPA 在网络不佳或被限流时，15 秒常常不够，之前实测连着两次都超时
        Page.NavigateOptions options = new Page.NavigateOptions()
                .setWaitUntil(com.microsoft.playwright.options.WaitUntilState.DOMCONTENTLOADED)
                .setTimeout(45_000);
        try {
            page.navigate(url, options);
        } catch (Exception first) {
            // 导航期间页面自己又跳了一次时，Playwright 会抛 "Object doesn't exist: request@/frame@"，
            // 但页面其实已经到位了。先看落地 URL，别白白重试一遍。
            if (landedOn(url)) {
                log.debug("导航报了失效对象异常但页面已到位，忽略：{}", first.getMessage());
                settleAfterNavigation();
                return;
            }
            log.warn("导航失败，1秒后重试一次：{} | {}", url, first.getMessage());
            PlaywrightUtil.sleep(1);
            try {
                page.navigate(url, options);
            } catch (Exception second) {
                if (!landedOn(url)) {
                    throw second;
                }
                log.debug("重试同样报失效对象异常但页面已到位，忽略：{}", second.getMessage());
            }
        }
        settleAfterNavigation();
    }

    /**
     * 判断页面是否已经落在目标地址上（只比较路径，查询参数会被 Boss 改写）。
     */
    private boolean landedOn(String targetUrl) {
        try {
            String current = page.url();
            if (current == null) {
                return false;
            }
            String targetPath = targetUrl.split("\\?")[0];
            return current.startsWith(targetPath);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 等页面真正稳定下来再继续。
     * <p>
     * DOMCONTENTLOADED 返回之后 Boss 还会自己做客户端跳转，此时 frame 被替换，
     * 后续任何 locator 调用都会报 "Object doesn't exist: frame@..."。
     */
    private void settleAfterNavigation() {
        waitForPageSettled();
    }

    /**
     * 等页面进入 domcontentloaded，最多等 {@value #LOAD_STATE_TIMEOUT} 毫秒。
     * <p>
     * 两个坑都踩过了：
     * 一是不能等 LOAD/NETWORKIDLE —— Boss 是 SPA + WebSocket 长连接，这两个状态可能永远不到；
     * 二是必须显式给超时 —— 不给超时就是无限期挂起，而"卡住"不是异常，
     * 外面包 try/catch 完全没用（实测把线程挂了两分钟以上还在等）。
     */
    private void waitForPageSettled() {
        try {
            page.waitForLoadState(com.microsoft.playwright.options.LoadState.DOMCONTENTLOADED,
                    new Page.WaitForLoadStateOptions().setTimeout(LOAD_STATE_TIMEOUT));
        } catch (Exception ignore) {
            // 等不到就算了，后面的 locator 调用自己有超时
        }
        PlaywrightUtil.sleep(2);
    }

    /**
     * 判断是不是 Playwright 的"对象已失效"异常。
     * <p>
     * 页面频繁增删 frame 时，Playwright Java 在派发事件时会引用到已经销毁的对象，
     * 抛 "Object doesn't exist: frame@..."。这个异常和当时在飞的那个调用没有因果关系，
     * 连接本身仍然可用，重试即可。
     */
    private static boolean isStaleObjectError(Throwable e) {
        String message = e.getMessage();
        if (message == null) {
            return false;
        }
        // 两类都是"页面在动"导致的瞬时异常，跟调用本身没有因果关系，重试就好：
        // - Object doesn't exist: frame@/request@  事件派发时引用到已销毁的对象
        // - Execution context was destroyed         求值期间页面发生了导航
        return message.contains("Object doesn't exist")
                || message.contains("Execution context was destroyed");
    }

    /**
     * 进入岗位列表并等列表渲染出来，整段带重试。
     * Boss 首页/列表页在登录态下会连着跳好几次，一次失败很正常。
     */
    private void openJobListWithRetry(String keyword, String targetUrl, String cityCode) {
        // 只重试一次：每次都要走导航(最长45秒×2) + 等列表(15秒×3)，
        // 试三轮的话一个关键词失败要耗掉好几分钟，界面上看着就是"卡住不动"
        RuntimeException last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                openJobList(keyword, targetUrl, cityCode);
                waitForJobList();
                return;
            } catch (RuntimeException e) {
                last = e;
                log.warn("【{}】进入岗位列表失败（第{}/2次）：{}", keyword, attempt,
                        e.getMessage() == null ? e.toString() : e.getMessage().split("\n")[0]);
                if (attempt < 2) {
                    PlaywrightUtil.sleep(3);
                }
            }
        }
        throw last;
    }

    /**
     * 统计当前列表里的岗位卡片数量，对失效对象异常做重试。
     */
    private int countJobCards() {
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                return page.locator(JOB_LIST_SELECTOR).count();
            } catch (Exception e) {
                if (!isStaleObjectError(e) || attempt == 3) {
                    if (isStaleObjectError(e)) {
                        log.warn("统计岗位数量始终失败，按 0 处理：{}", e.getMessage());
                        return 0;
                    }
                    throw e;
                }
                PlaywrightUtil.sleep(1);
            }
        }
        return 0;
    }

    /**
     * 等待岗位列表容器出现，带重试。
     * 页面在这期间可能还在跳转，一次失败不代表真的没有列表。
     */
    private void waitForJobList() {
        // Boss 改版频繁，推荐页和搜索结果页的容器类名不一样。
        // 用逗号把候选选择器拼成一个，让 Playwright 一次性等"任意一个先出现"，
        // 不要逐个 8 秒串行试 —— 那样一轮就要 48 秒，页面正常时也慢得像卡死。
        String containers = String.join(", ",
                "ul.rec-job-list",
                "ul.job-list-box",
                ".job-list-box",
                ".search-job-result",
                "li.job-card-box",
                "li.job-card-wrapper");

        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                page.waitForSelector(containers,
                        new Page.WaitForSelectorOptions().setTimeout(15_000));
                log.info("岗位列表容器已出现（第{}次尝试）", attempt);
                return;
            } catch (Exception e) {
                log.warn("等待岗位列表失败（第{}/3次），当前页面: {}", attempt, safeUrl());
                settleAfterNavigation();
            }
        }
        dumpListPageStructure();
        throw new IllegalStateException("岗位列表始终未出现，当前页面: " + safeUrl());
    }

    private String safeUrl() {
        try {
            return page.url();
        } catch (Exception e) {
            return "(取不到URL)";
        }
    }

    /**
     * 列表容器一个都没命中时，把页面上的候选列表结构打出来，方便修选择器。
     */
    private void dumpListPageStructure() {
        try {
            Object info = page.evaluate("""
                    () => {
                      const uls = Array.from(document.querySelectorAll('ul,div'))
                        .filter(el => el.className && typeof el.className === 'string'
                                   && /job|list|rec/i.test(el.className))
                        .slice(0, 15)
                        .map(el => el.tagName.toLowerCase() + '.' + el.className.trim().replace(/\\s+/g, '.')
                                 + ' (children=' + el.childElementCount + ')');
                      return { title: document.title, url: location.href, candidates: uls };
                    }""");
            log.warn("列表页结构快照: {}", info);
        } catch (Exception e) {
            log.warn("抓取列表页结构失败: {}", e.getMessage());
        }
    }

    /**
     * 落地后检查是否被弹到风控/验证页，日志里能直接看出是哪一步触发的。
     */
    private void warnIfSecurityCheck(String keyword) {
        String url = page.url();
        if (url == null) {
            return;
        }
        if (isSecurityVerifyUrl(url)) {
            log.warn("【{}】进入岗位列表时被跳转到验证页：{}", keyword, url);
            if (progressCallback != null) {
                progressCallback.accept("触发Boss安全校验，请手动完成验证", 0, 0);
            }
            waitForSliderVerify(page);
        }
    }

    /**
     * 备注：目前Boss无法通过新标签页打开立即沟通按钮，所以只能点击更多详情，然后从更多详情里打开聊天按钮
     */
    @SneakyThrows
    private boolean resumeSubmission(String keyword, Job job, String preGeneratedAiMessage, JobMatchCandidateEntity candidate) {
        // 若收到停止指令，直接短路返回
        if (isStopRequested()) {
            log.info("停止指令已触发，跳过投递 | 公司：{} | 岗位：{}", job.getCompanyName(), job.getJobName());
            return false;
        }
        // 调试模式：仅遍历不投递
        if (Boolean.TRUE.equals(config.getDebugger())) {
            return note("调试模式不发送");
        }

        // 1. 查找"查看更多信息"按钮，优先通过真实点击打开详情标签页（保留正常 Referer 与用户交互链路）
        Locator moreInfoBtn = page.locator("a.more-job-btn");
        if (moreInfoBtn.count() == 0) {
            return note("缺少详情入口，待核实");
        }
        Locator more = moreInfoBtn.first();
        String href = more.getAttribute("href");
        String detailUrl = href != null && href.startsWith("/") ? BOSS_HOME_URL + href : href;
        String id = extractEncryptId(detailUrl);
        if (id == null || (job.getHref() != null && !id.equals(extractEncryptId(job.getHref())))) {
            return note("详情链接与评分岗位不一致");
        }
        if (chatBlocked()) return false;
        Page naturalPopup = null;
        try {
            naturalPopup = page.waitForPopup(
                    new Page.WaitForPopupOptions().setTimeout(8_000),
                    () -> {
                        if (!chatBlocked()) more.click(new Locator.ClickOptions().setTimeout(5_000));
                    }
            );
        } catch (PlaywrightException popupEx) {
            log.debug("未取得详情弹窗：{}", popupEx.getClass().getSimpleName());
        }
        return deliverOnDetailPage(keyword, job, detailUrl, preGeneratedAiMessage, naturalPopup, candidate);
    }

    private void saveBossCandidate(
            String keyword, String company, String jobName, String salary, String location,
            String jobUrl, String encryptId, String jobDesc, int score, String decision,
            String matchedEvidence, String riskReason, String greetingDraft, boolean delivered
    ) {
        saveBossCandidate(keyword, company, jobName, salary, location, jobUrl, encryptId, jobDesc,
                score, decision, matchedEvidence, riskReason, greetingDraft, delivered, null, null);
    }

    private com.getjobs.application.entity.JobMatchCandidateEntity saveBossCandidate(
            String keyword, String company, String jobName, String salary, String location,
            String jobUrl, String encryptId, String jobDesc, int score, String decision,
            String matchedEvidence, String riskReason, String greetingDraft, boolean delivered,
            String resumeVersionId, String resumeLabel
    ) {
        if (resumeMatchService == null) return null;
        com.getjobs.application.entity.JobMatchCandidateEntity c = new com.getjobs.application.entity.JobMatchCandidateEntity();
        c.setPlatform("boss");
        c.setKeyword(keyword);
        c.setCompanyName(company != null ? company : "");
        c.setJobName(jobName != null ? jobName : "");
        c.setSalary(salary != null ? salary : "");
        c.setLocation(location != null ? location : "");
        c.setJobUrl(jobUrl);
        c.setEncryptId(encryptId);
        c.setJdSummary(jobDesc);
        c.setScore(score);
        c.setDecision(decision);
        c.setMatchedEvidence(matchedEvidence);
        c.setRiskReason(riskReason);
        c.setGreetingDraft(greetingDraft);
        c.setResumeVersionId(resumeVersionId);
        c.setResumeLabel(resumeLabel);
        c.setDelivered(delivered ? 1 : 0);
        return resumeMatchService.recordCandidate(c);
    }

    @SneakyThrows
    private boolean deliverOnDetailPage(String keyword, Job job, String detailUrl, String preGeneratedAiMessage,
                                        Page existingPopup, JobMatchCandidateEntity candidate) {
        boolean initiated = false;
        boolean selected = candidate != null && candidate.getSelectedBatchId() != null;
        var review = candidate == null ? null : candidate.getDeliveryReview();
        boolean allowRepeat = review == null ? Boolean.TRUE.equals(config.getAllowRepeatChat())
                : review.repeatMessage() != null && Boolean.TRUE.equals(config.getAllowRepeatChat());
        // 2. 优先使用真实点击弹出的详情标签页；仅在定向投递或未弹出时新建标签页访问
        if (existingPopup == null && chatBlocked()) return false;
        Page detailPage = existingPopup != null ? existingPopup : page.context().newPage();
        try (BossChatNavigator navigator = new BossChatNavigator(detailPage)) {
            navigator.monitorSelection(selected ? candidate : null, safetyGuard);
            // 已产生的弹窗仍归本轮清理；停止或接管后不再发起导航，也不等待页面加载。
            if (chatBlocked()) return false;
            if (existingPopup == null) {
                Response response = detailPage.navigate(detailUrl, new Page.NavigateOptions()
                        .setTimeout(20_000)
                        // 职位正文可以先进入 DOM；不把无关的图片/统计资源加载当作投递前置条件。
                        // 登录、验证、岗位编号和风险提示仍在下方逐项核对。
                        .setWaitUntil(com.microsoft.playwright.options.WaitUntilState.DOMCONTENTLOADED));
                if (response != null && !response.ok()) {
                    // 拒绝访问页可能没有正文，不能作为普通的单岗入口缺失继续请求。
                    String block = switch (response.status()) {
                        case 401 -> "BOSS 返回 401，请先核实登录状态";
                        case 403 -> "BOSS 返回 403，访问受限，请在原平台核实";
                        case 429 -> "BOSS 返回 429，请求频率受限，请暂停操作";
                        default -> null;
                    };
                    if (block != null) triggerBossTakeoverAlert("岗位详情", block);
                    // 错误页也可能携带验证弹层；检查本身失败时不能当作普通的单岗 404。
                    else if (!checkDetailPageRiskAndTrip(detailPage, selected) && selected && response.status() >= 500)
                        stopRun("BOSS 服务暂不可用（HTTP " + response.status() + "），未点击，请稍后核实");
                    return note("详情访问失败，待核实");
                }
            } else {
                try {
                    detailPage.waitForLoadState(
                            com.microsoft.playwright.options.LoadState.DOMCONTENTLOADED,
                            new Page.WaitForLoadStateOptions().setTimeout(LOAD_STATE_TIMEOUT));
                } catch (com.microsoft.playwright.PlaywrightException error) {
                    return note("详情加载超时，待核实");
                }
            }
            if (checkDetailPageRiskAndTrip(detailPage)) {
                return false;
            }
            String id = extractEncryptId(detailUrl);
            if (id == null || !id.equals(extractEncryptId(detailPage.url()))) return note("详情跳转不符，待核实");
            if (selected && PlatformFeedback.before(detailPage, candidate, resumeMatchService, safetyGuard)) return false;
            if (blockClosedPage(detailPage, id)) {
                if (selected) resumeMatchService.skipSelected(candidate, Reason.CLOSED);
                return false;
            }
            // 进入详情页后先自然停顿阅读并温和下滑，避免秒点「立即沟通」
            com.getjobs.worker.common.HumanBehaviorPacer.dwellOnJobCard(
                    detailPage, "div.job-sec-text, .job-detail-section",
                    job.getJobInfo() != null ? job.getJobInfo().length() : 200,
                    safetyGuard.getPreset(), this::isStopRequested);

            // 3. 根据开关选择是否允许对已沟通过的Boss再次发送消息
            Locator chatBtn = detailPage.locator("a.btn-startchat:visible, a.op-btn-chat:visible");
            boolean foundChatBtn = false;
            boolean repeatChat = false;
            String repeatMessage = null;
            for (int i = 0; i < 5; i++) {
                if (isStopRequested()) {
                    return false;
                }
                if (checkDetailPageRiskAndTrip(detailPage) || !id.equals(extractEncryptId(detailPage.url()))) {
                    return note("详情状态变化，待核实");
                }
                if (selected && PlatformFeedback.before(detailPage, candidate, resumeMatchService, safetyGuard)) return false;
                if (blockClosedPage(detailPage, id)) {
                    if (selected) resumeMatchService.skipSelected(candidate, Reason.CLOSED);
                    return false;
                }
                if (chatBtn.count() > 1) return note("存在多个沟通入口，未点击，请核对原岗位");
                if (chatBtn.count() == 1 && chatBtn.isVisible() && !chatBtn.isDisabled()) {
                    String buttonText = selected ? chatBtn.innerText().strip() : chatBtn.textContent();
                    boolean followUp = selected ? "继续沟通".equals(buttonText)
                            : buttonText != null && buttonText.contains("继续沟通");
                    boolean firstContact = selected ? "立即沟通".equals(buttonText)
                            : buttonText != null && buttonText.contains("立即沟通");
                    if (followUp && !allowRepeat) {
                        if (selected) resumeMatchService.skipSelected(candidate, Reason.ALREADY);
                        return note("已沟通，未开启重复沟通");
                    }
                    if (firstContact || followUp) {
                        foundChatBtn = true;
                        repeatChat = followUp;
                        break;
                    }
                }
                PlaywrightUtil.sleep(1);
            }
            if (!foundChatBtn) {
                return note("沟通入口不可用，待核实");
            }
            if (repeatChat) {
                repeatMessage = review == null ? config.randomRepeatChatMessage() : review.repeatMessage();
                if (repeatMessage == null) {
                    return note("缺少重复沟通话术");
                }
            }
            if (deliveryBlocked() || isStopRequested()) return false;
            if (candidate == null || candidate.getId() == null || !DeliverySelection.matchesTarget(candidate, detailPage.url())) {
                stopRun("未能核实本机岗位记录，未发起沟通");
                return false;
            }
            if (!selected && resumeMatchService.protectedFromAutomaticDelivery(candidate.getId())) {
                filter("该岗位受投递防重保护，未自动重试");
                return false;
            }
            if (candidate.isArchivedForDelivery()) {
                filter("岗位已手动归档");
                if (selected) resumeMatchService.skipSelected(candidate, Reason.FILTERED);
                return false;
            }
            if (bossService.isPostingClosed(id)) {
                filter("岗位已关闭");
                if (selected) resumeMatchService.skipSelected(candidate, Reason.CLOSED);
                return false;
            }
            if (review != null && (!resumeMatchService.isSelectionCurrent(candidate)
                    || !DeliverySelection.matchesTarget(candidate, detailPage.url()) || isStopRequested())) {
                stopRun("沟通前岗位或材料已变化，请重新核对");
                return false;
            }
            // 先完成匹配与文案决策，避免点开“立即沟通”后才决定跳过。
            String aiMessage = null;
            if (review == null && !repeatChat && (isValidString(preGeneratedAiMessage) || Boolean.TRUE.equals(config.getEnableAI()))) {
                if (isValidString(preGeneratedAiMessage)) {
                    aiMessage = preGeneratedAiMessage;
                } else {
                    String jd = job.getJobInfo();
                    if (jd != null && !jd.isEmpty()) {
                        AiMessageDecision decision = generateAiMessage(keyword, job.getCompanyName(), job.getJobName(), job.getSalary(), jd);
                        if (decision.skipCurrentJob()) {
                            log.info("AI返回false，跳过当前岗位投递 | 公司：{} | 岗位：{}",
                                    job.getCompanyName(), job.getJobName());
                            if (progressCallback != null) {
                                progressCallback.accept("AI判断不匹配，跳过当前岗位：" + job.getJobName(), 0, 0);
                            }
                            return false;
                        }
                        aiMessage = decision.message();
                    }
                }
            }
            String message = repeatChat ? repeatMessage : review != null ? review.message()
                    : (isValidString(aiMessage) ? aiMessage : config.getSayHi());
            if (message == null || message.isBlank()) return note("缺少开场白，未发送");

            // 预留前只分类一次平台反馈；短暂的验证/限额提示不能被下一次空读降级为单岗问题。
            if (selected) {
                if (!navigator.entryIdentityIntact()) {
                    stopRun("沟通前岗位或会话身份已变化，请重新核对本批");
                    return false;
                }
                boolean ready = navigator.entryControlsReady(chatBtn, repeatChat);
                if (PlatformFeedback.before(detailPage, candidate, resumeMatchService, safetyGuard)) return false;
                if (!ready) return note("沟通入口或原有会话未就绪，未点击");
            }
            eligible++;
            boolean repeat = repeatChat;
            initiated = DeliveryAttempt.perform(resumeMatchService, safetyGuard, "boss", List.of(candidate),
                    this::isStopRequested, () -> DeliverySelection.matchesTarget(candidate, detailPage.url())
                            && !chatBtn.isDisabled() && !bossService.isPostingClosed(id)
                            && (!selected || navigator.readyForSelectedEntry(chatBtn, repeat))
                            && (review == null || resumeMatchService.isSelectionCurrent(candidate)),
                    () -> sendGreeting(navigator, chatBtn, repeat, allowRepeat, candidate, id, message),
                    repeat && allowRepeat, target -> {
                        String hrId = encryptIdToUserId.get(id);
                        if (hrId != null) bossService.updateDeliveryStatus(id, hrId, "已投递");
                        if (selected || !target.platformGreetingSent()) sendAttachmentIfRequested(target, candidate);
                    });
            if (initiated) {
                resultList.add(job);
                PlaywrightUtil.sleep(1);
            }
            if (safetyGuard.isTripped()) stopRun(safetyGuard.getTrippedReason());
            return initiated;
        } catch (com.microsoft.playwright.PlaywrightException failure) {
            log.warn("详情或沟通页面不可用：{}", failure.getClass().getSimpleName());
            if (selected && !initiated && !limitReached && !safetyGuard.isTripped()) {
                stopRun("页面状态无法核实，已暂停，请检查登录及页面状态");
                return false;
            }
            note("页面操作中断，需核实");
            return initiated;
        }
    }

    private record ChatTarget(Page page, String url, JSHandle thread, BossChatNavigator selectedNavigator,
                              boolean platformGreetingSent, boolean declined) {}

    private boolean wantsAttachment(JobMatchCandidateEntity candidate) {
        var review = candidate.getDeliveryReview();
        return review == null ? Boolean.TRUE.equals(config.getSendImgResume()) : review.imageDigest() != null;
    }

    private boolean chatBlocked() {
        return isStopRequested() || safetyGuard.isTripped()
                || resumeMatchService == null || resumeMatchService.takeoverBlock() != null;
    }

    private ChatTarget sendGreeting(BossChatNavigator navigator, Locator button, boolean repeat, boolean allowRepeat,
                                    JobMatchCandidateEntity candidate, String id, String message) {
        var chat = navigator.open(button, repeat, allowRepeat, this::chatBlocked, 20_000);
        if (chat == null || chat.repeat() != repeat) {
            if (!chatBlocked() && candidate.getSelectedBatchId() != null && navigator.canDeferCurrentReview())
                throw new DeliveryAttempt.ForReview(Reason.ENTRY_UNVERIFIED);
            return null;
        }
        if (chatBlocked()) return null;
        Page target = chat.page();
        String chatUrl = target.url();
        if (!ResumeMatchService.isAllowedPlatformJobUrl("boss", chatUrl)
                || (chatUrl.contains("/job_detail/") && !DeliverySelection.matchesTarget(candidate, chatUrl))) {
            if (candidate.getSelectedBatchId() != null && navigator.canDeferCurrentReview(target))
                throw new DeliveryAttempt.ForReview(Reason.ENTRY_UNVERIFIED);
            return null;
        }
        if (chat.platformGreetingSent()) {
            if (!DeliverySelection.matchesTarget(candidate, chatUrl)) {
                if (candidate.getSelectedBatchId() != null && navigator.canDeferCurrentReview(target))
                    throw new DeliveryAttempt.ForReview(Reason.ENTRY_UNVERIFIED);
                return null;
            }
            // 本地草稿并未发出，不把它写成本次实际发送的内容。
            candidate.setGreetingDraft(null);
            if (candidate.getSelectedBatchId() != null) resumeMatchService.noteSelectedSignal(candidate, Reason.PLATFORM_TEXT);
            note("平台已代发招呼，未重复发送文字");
            return new ChatTarget(target, chatUrl, null, candidate.getSelectedBatchId() != null ? navigator : null, true, false);
        }
        Locator input = chat.input();
        boolean selected = candidate.getSelectedBatchId() != null;
        if (selected && !waitForThread(navigator, chat)) {
            if (navigator.canDeferCurrentReview(target)) throw new DeliveryAttempt.ForReview(Reason.ENTRY_UNVERIFIED);
            return null;
        }
        // 输入前固定同一文档、输入框与消息列表，不能把一份旧草稿或切换后的聊天当成本岗。
        JSHandle thread = selected || wantsAttachment(candidate) && !safetyGuard.shouldSuppressFirstImgResume()
                ? captureChatThread(input, message) : null;
        var current = new ChatTarget(target, chatUrl, thread, selected ? navigator : null, false, false);
        if (selected && (!chatStillActive(current) || !sameComposer(chat, current)
                || PlatformFeedback.inspect(target, "boss") != PlatformFeedback.Signal.CLEAR
                || !Boolean.TRUE.equals(input.evaluate("el => !(el.value ?? el.innerText ?? '').trim()")))) {
            if (navigator.canDeferCurrentReview(target)) throw new DeliveryAttempt.ForReview(Reason.ENTRY_UNVERIFIED);
            return null;
        }
        if (navigator.pauseForOutgoing(target, repeat)) return null;
        com.getjobs.worker.common.HumanBehaviorPacer.typeGreetingNaturally(target, input, message, this::isStopRequested);
        if (isStopRequested()) return null;
        Locator send = target.locator("div.send-message, button[type='send'].btn-send, button.btn-send");
        if (selected) {
            // 和输入框一样只认当前可见控件；不能让隐藏的旧模板挡住唯一的发送按钮。
            send = send.filter(new Locator.FilterOptions().setVisible(true));
            for (int i = 0; i < 30; i++) {
                int count = send.count();
                if (count > 1) {
                    if (navigator.canDeferCurrentReview(target)) throw new DeliveryAttempt.ForReview(Reason.ENTRY_UNVERIFIED);
                    return null;
                }
                if (count == 1 && send.isVisible() && !send.isDisabled()) break;
                if (!chatStillActive(current) || !sameComposer(chat, current)
                        || PlatformFeedback.inspect(target, "boss") != PlatformFeedback.Signal.CLEAR
                        || navigator.pauseForOutgoing(target, repeat)) return null;
                target.waitForTimeout(100);
            }
        }
        // 非定向沿用原有的 Playwright 可操作性等待；批次须在当前会话核对窗口内就绪。
        if (send.count() != 1 || send.isDisabled() || selected && !send.isVisible()) {
            if (selected && navigator.canDeferCurrentReview(target)) throw new DeliveryAttempt.ForReview(Reason.ENTRY_UNVERIFIED);
            return null;
        }
        // 固定此时唯一的发送控件，避免复核材料期间定位器改指另一会话。
        var buttons = selected ? send.elementHandles() : List.<ElementHandle>of();
        Object actual = input.evaluate("el => typeof el.value === 'string' ? el.value : el.innerText");
        if (!(actual instanceof String text) || !message.replace("\r\n", "\n").equals(text.replace("\r\n", "\n"))
                || (candidate.getDeliveryReview() != null && !resumeMatchService.isSelectionCurrent(candidate))
                || bossService.isPostingClosed(id) || !chatStillActive(current)
                || selected && (PlatformFeedback.inspect(target, "boss") != PlatformFeedback.Signal.CLEAR
                        || !sameComposer(chat, current))) {
            note("发送前岗位、输入内容或材料已变化，未点击文字发送");
            return null;
        }
        if (selected && (buttons.size() != 1 || !Boolean.TRUE.equals(send.evaluateAll("""
                (visible, args) => visible.length === 1 && visible[0] === args.button && args.chat.owns(args.button)
                """, Map.of("button", buttons.getFirst(), "chat", thread))))) {
            safetyGuard.tripForHumanTakeover("boss", "发送按钮已变化或不属于当前会话，未点击文字发送，请核实", null);
            return null;
        }
        if (navigator.pauseForOutgoing(target, repeat) || selected && !navigator.feedbackIntact(target, true)) return null;
        if (selected) buttons.getFirst().click();
        else send.click();
        if (candidate.getSelectedBatchId() != null) resumeMatchService.noteSelectedSignal(candidate, Reason.TEXT);
        if (!Integer.valueOf(1).equals(candidate.getDelivered())) candidate.setGreetingDraft(message);
        return current;
    }

    /** 输入框可以比消息列表先挂载。只等缺件，期间不能换框、换岗或忽略平台反馈。 */
    private boolean waitForThread(BossChatNavigator navigator, BossChatNavigator.Chat chat) {
        var page = chat.page();
        var original = chat.input().elementHandle();
        for (int i = 0; i < 30; i++) {
            if (chatBlocked() || !navigator.boundToSelection(page) || navigator.pauseForOutgoing(page, chat.repeat())
                    || PlatformFeedback.inspect(page, "boss") != PlatformFeedback.Signal.CLEAR
                    || !Boolean.TRUE.equals(chat.input().evaluate("(el, original) => el === original", original)))
                return false;
            int count = page.locator(".chat-message .im-list").count();
            if (count == 0) count = page.locator(".chat-record").count();
            if (count != 0) return count == 1;
            page.waitForTimeout(100);
        }
        return false;
    }

    private static boolean sameComposer(BossChatNavigator.Chat chat, ChatTarget target) {
        if (target.thread() == null) return false;
        Object state = chat.input().evaluate("""
                (el, chat) => {
                  if (!chat || chat.input !== el || chat.record() !== chat.root
                      || !chat.owns(el) || !chat.owns(chat.root)) return 'switched';
                  const mine = chat.mine();
                  return mine.length === chat.previous.size && mine.every(node => chat.previous.has(node))
                    ? 'same' : 'changed';
                }
                """, target.thread());
        // 同一列表出现本人消息交给入口观察器判定；输入框或消息列表被替换绝不按单岗结转。
        if ("changed".equals(state)) target.selectedNavigator().pauseForOutgoing(chat.page(), chat.repeat());
        return "same".equals(state);
    }

    private void sendAttachmentIfRequested(ChatTarget target, JobMatchCandidateEntity candidate) {
        boolean selected = candidate.getSelectedBatchId() != null;
        if (selected && !target.selectedNavigator().feedbackIntact(target.page(), false)) return;
        boolean requested = wantsAttachment(candidate);
        boolean suppressed = requested && safetyGuard.shouldSuppressFirstImgResume();
        if (!requested || suppressed) {
            if (suppressed) note("当前节奏暂不发图片简历");
            if (selected && !target.platformGreetingSent() && !observedOwnText(target)) {
                safetyGuard.tripForHumanTakeover("boss", "文字已点击，聊天记录未获确认，额度已保留，请在原平台核实", null);
            }
            return;
        }
        if (target.platformGreetingSent()) {
            target = platformAttachmentTarget(target, candidate);
            if (target == null) {
                safetyGuard.tripForHumanTakeover("boss", "平台已代发，岗位、会话或材料无法复核，未补发图片", null);
                return;
            }
        }
        if (selected) {
            target.page().waitForTimeout(450);
            if (blockedAfterText(target, candidate)) return;
        }
        com.getjobs.worker.common.HumanBehaviorPacer.preImageUploadPause(safetyGuard.getPreset(), this::isStopRequested);
        if (selected && blockedAfterText(target, candidate)) return;
        ImageSendOutcome outcome = sendImageResume(target, candidate);
        if (outcome != ImageSendOutcome.CONFIRMED) {
            note(outcome.note);
            safetyGuard.tripForHumanTakeover("boss", outcome.takeoverMessage, null);
            return;
        }
        if (selected) resumeMatchService.noteSelectedSignal(candidate, target.platformGreetingSent() ? Reason.PLATFORM_IMAGE : Reason.IMAGE);
        imageConfirmed++;
    }

    /** 代发回执不是上传许可。核对唯一会话、当前岗位、同一条平台问候和材料，绝不输入文字。 */
    private ChatTarget platformAttachmentTarget(ChatTarget receipt, JobMatchCandidateEntity candidate) {
        var navigator = receipt.selectedNavigator();
        if (navigator == null || chatBlocked() || !resumeMatchService.isAttachmentCurrent(candidate)) return null;
        var conversation = navigator.platformImageConversation(receipt.url(), this::chatBlocked);
        if (conversation == null) return null;
        JSHandle thread = captureChatThread(conversation.input(), conversation.greeting());
        if (!Boolean.TRUE.equals(thread.evaluate("""
                chat => {
                  if (!chat || chat.previous.size !== 1) return false;
                  chat.greeting = chat.previous.values().next().value;
                  chat.previous.clear();
                  return true;
                }
                """))) return null;
        var target = new ChatTarget(conversation.page(), conversation.page().url(), thread, navigator, true, conversation.declined());
        // 平台问候可能先挂载发送占位，再补正文。等待期间只核对最初那条本人消息，不重新进入聊天。
        for (int i = 0; i <= 20; i++) {
            if (!chatStillActive(target, !conversation.declined())) return null;
            String state = attachmentState(target);
            if ("ready".equals(state)) return target;
            if (!"sending".equals(state)) return null;
            if (i < 20) target.page().waitForTimeout(100);
        }
        if (chatStillActive(target) && PlatformFeedback.inspect(target.page(), "boss") == PlatformFeedback.Signal.CLEAR)
            throw new DeliveryAttempt.ForReview(Reason.PLATFORM_NO_IMAGE);
        return null;
    }

    /** 无图也需确认同一会话内本次文字已稳定出现；这不是对方已收件的证明。 */
    private boolean observedOwnText(ChatTarget target) {
        if (target.thread() == null) return false;
        boolean seen = false;
        for (int i = 0; i < 5; i++) {
            if (!chatStillActive(target)) return false;
            target.page().waitForTimeout(i == 0 ? 450 : 350);
            if (!chatStillActive(target) || PlatformFeedback.inspect(target.page(), "boss") != PlatformFeedback.Signal.CLEAR)
                return false;
            String state = attachmentState(target);
            if ("failed".equals(state) || "empty-reset".equals(state)) {
                if (chatStillActive(target) && target.selectedNavigator().canDeferCurrentReview(target.page()))
                    throw new DeliveryAttempt.ForReview(Reason.TEXT_UNVERIFIED);
                return false;
            }
            if ("lost".equals(state) || "image".equals(state)) return false;
            if (seen && "ready".equals(state)) return chatStillActive(target);
            seen = "ready".equals(state);
        }
        // 末次才看到本人文字仍不足以确认成功。与无回显一样保留额度，不重发，也不阻塞其余岗位。
        if (List.of("waiting", "sending", "ready").contains(attachmentState(target))
                && PlatformFeedback.inspect(target.page(), "boss") == PlatformFeedback.Signal.CLEAR && chatStillActive(target))
            throw new DeliveryAttempt.ForReview(Reason.TEXT_UNVERIFIED);
        return false;
    }

    private boolean blockedAfterText(ChatTarget target, JobMatchCandidateEntity candidate) {
        var signal = chatStillActive(target, false) ? PlatformFeedback.inspect(target.page(), "boss") : PlatformFeedback.Signal.UNKNOWN;
        if (signal == PlatformFeedback.Signal.CLEAR && !target.declined()) return false;
        if ((signal == PlatformFeedback.Signal.ATTACHMENT_DECLINED || signal == PlatformFeedback.Signal.CLEAR && target.declined())
                && target.thread() != null
                && "ready".equals(attachmentState(target)) && chatStillActive(target, signal == PlatformFeedback.Signal.CLEAR)) {
            resumeMatchService.noteSelectedSignal(candidate, Reason.ATTACHMENT_DECLINED);
            note("文字已出现，对方明确不接收图片简历");
            return true;
        }
        safetyGuard.tripForHumanTakeover("boss", "文字已点击，平台反馈未确认，额度已保留，请在原平台核实", null);
        return true;
    }

    static String closedStatus(Page detail) {
        Locator states = detail.locator(".job-banner .job-status:visible, .job-banner .job-status-desc:visible, "
                + ".job-detail-box .job-status:visible, .job-status-box:visible, .job-closed:visible, "
                + "a.btn-startchat:visible, a.op-btn-chat:visible");
        for (String raw : states.allTextContents()) {
            if (BossJobDataEntity.isClosedStatus(raw)) return raw.strip();
        }
        return null;
    }

    private boolean blockClosedPage(Page detail, String id) {
        String status = closedStatus(detail);
        if (status == null) return false;
        var observation = new BossJobDataEntity();
        observation.setEncryptId(id);
        observation.setRecruitmentStatus(status);
        observation.setJobUrl(postingUrl(id));
        bossService.observeBossJob(observation);
        filter("岗位已关闭");
        return true;
    }

    /**
     * 注册页面响应监听：拦截 /wapi/zpgeek/job/detail.json 请求并解析写库
     */
    private void attachJobDetailResponseListener() {
        if (page == null) return;
        page.onResponse(resp -> {
            try {
                String url = resp.url();
                if (url == null) return;
                // 仅处理 Boss 岗位详情接口（GET）
                if (url.contains("/wapi/zpgeek/job/detail.json") &&
                        "GET".equalsIgnoreCase(resp.request().method())) {
                    String body = null;
                    try {
                        body = resp.text();
                    } catch (Throwable ignore) {
                        // 某些情况下可能拿不到文本，忽略
                    }
                    if (body == null || body.isEmpty()) return;

                    // 仅记录映射与原始 JSON；入库逻辑已移动到点击卡片时
                    JSONObject root = new JSONObject(body);
                    JSONObject zpData = root.optJSONObject("zpData");
                    if (zpData == null) return;
                    JSONObject jobInfo = zpData.optJSONObject("jobInfo");
                    if (jobInfo == null) return;
                    String encryptId = jobInfo.optString("encryptId", null);
                    if (resumeMatchService != null && resumeMatchService.isPostingExcluded("boss", encryptId, null)) return;
                    appendRawJson(body);
                    String encryptUserId = jobInfo.optString("encryptUserId", null);
                    if (encryptId != null && encryptUserId != null) {
                        encryptIdToUserId.put(encryptId, encryptUserId);
                    }
                }
            } catch (Throwable e) {
                log.debug("监听岗位详情响应处理异常：{}", e.getMessage());
            }
        });
    }


    /**
     * 追加保存原始 JSON 到 target/job.txt
     */
    private void appendRawJson(String body) {
        try {
            java.io.File dir = new java.io.File("target");
            if (!dir.exists()) dir.mkdirs();
            java.io.File file = new java.io.File(dir, "job.txt");
            try (java.io.FileWriter fw = new java.io.FileWriter(file, true)) {
                fw.write(body);
                fw.write(System.lineSeparator());
                fw.write("\n");
            }
        } catch (Exception e) {
            log.debug("写入 target/job.txt 失败：{}", e.getMessage());
        }
    }

    /**
     * 从详情页 URL 中提取 encrypt_id
     */
    private static final java.util.regex.Pattern POSTING = java.util.regex.Pattern.compile(
            "^https://www\\.zhipin\\.com/job_detail/([\\w-]{1,128})\\.html(?:[?#][^\\s]*)?$");

    static String extractEncryptId(String detailUrl) {
        if (detailUrl == null) return null;
        var match = POSTING.matcher(detailUrl);
        return match.matches() ? match.group(1) : null;
    }

    private static String postingUrl(String id) {
        return BOSS_HOME_URL + "/job_detail/" + id + ".html";
    }

    public boolean isValidString(String str) {
        return str != null && !str.isEmpty();
    }

    /** 只观察发送文字的同一文档。旧消息、重新加载的同名列表都不是本次回执。 */
    private static JSHandle captureChatThread(Locator input, String message) {
        return input.evaluateHandle("""
                (input, message) => {
                  const record = () => {
                    const lists = document.querySelectorAll('.chat-message .im-list');
                    const roots = lists.length ? lists : document.querySelectorAll('.chat-record');
                    return roots.length === 1 ? roots[0] : null;
                  };
                  const root = record();
                  if (!root) return null;
                  const panel = input.closest('.chat-window');
                  const owns = node => node?.isConnected && node.closest('.chat-window') === panel;
                  const mine = () => Array.from(root.querySelectorAll('li.message-item.item-myself'));
                  return { input, message, record, root, owns, mine, previous: new Set(mine()) };
                }
                """, message);
    }

    /** 先看见本次发出的文字，再确认紧随其后的本人图片；不能按历史图片总数的变化猜测。 */
    private static String attachmentState(ChatTarget target) {
        return (String) target.page().locator(BossChatNavigator.INPUT).evaluateAll("""
                (inputs, chat) => {
                  if (!chat || inputs.length !== 1 || inputs[0] !== chat.input) return 'lost';
                  const record = chat.record();
                  if (!chat.owns(chat.input) || !chat.owns(record)) return 'lost';
                  // 同一输入框下空列表重绘没有回执。只允许纯文字任务单岗核实，绝不凭它补图。
                  if (record !== chat.root) return record && !chat.greeting && !chat.previous.size
                    && !chat.root.hasChildNodes() && !record.hasChildNodes() ? 'empty-reset' : 'lost';
                  const messages = chat.mine();
                  // 不能只认最后一条：若同时出现两条新本人消息，就不能把其中任意一条当作本次问候。
                  const offset = chat.previous.size;
                  if (messages.length < offset || messages.slice(0, offset).some(el => !chat.previous.has(el))
                      || messages.length > offset + 2) return 'lost';
                  if (messages.length === offset) return chat.greeting ? 'lost' : 'waiting';
                  if (!chat.greeting && messages.length !== offset + 1) return 'lost';
                  if (!chat.greeting) chat.greeting = messages[offset];
                  const greeting = chat.greeting;
                  if (messages[offset] !== greeting) return 'lost';
                  const failed = el => el.matches('[class*="fail"], [class*="error"]')
                    || el.querySelector('[class*="upload-fail"], [class*="upload-error"], [class*="send-fail"], [class*="send-error"], [class*="message-fail"]')
                    || /上传失败|发送失败|重新发送|点击重试/.test(el.textContent);
                  const sending = el => /uploading|sending|upload-progress|send-progress/i.test(
                    [el, ...el.querySelectorAll('*')].map(node => node.className).join(' '))
                    || /上传中|发送中/.test(el.textContent);
                  const last = messages.at(-1);
                  const content = greeting.querySelector('.message-content');
                  if (content?.querySelector('img, video, [class*="image"], [class*="picture"]')) return 'lost';
                  const text = content?.innerText.trim();
                  const expected = chat.message.replaceAll('\\r\\n', '\\n').trim();
                  if (failed(greeting)) return last === greeting && text === expected ? 'failed' : 'lost';
                  if (last === greeting && !chat.picture && sending(greeting) && (!text || text === expected)) return 'sending';
                  if (text !== expected || sending(greeting)) return 'lost';
                  if (last === greeting) return chat.picture ? 'lost' : 'ready';
                  if (failed(last) || (chat.picture && chat.picture !== last)) return 'lost';
                  chat.picture = last;
                  const picture = last.querySelector('.message-content');
                  const media = picture?.querySelector('img, [class*="image-content"], [class*="message-image"], [class*="message-img"], [class*="picture"], [style*="background-image"]');
                  if (sending(last) && (media || !picture?.innerText.trim())) return 'sending';
                  return media ? 'image' : 'lost';
                }
                """, target.thread());
    }

    private boolean chatStillActive(ChatTarget target) {
        return chatStillActive(target, true);
    }

    private boolean chatStillActive(ChatTarget target, boolean requireClear) {
        return !target.page().isClosed() && target.url().equals(target.page().url()) && !chatBlocked()
                && (target.selectedNavigator() == null
                || target.selectedNavigator().boundToSelection(target.page(), target.platformGreetingSent())
                && target.selectedNavigator().feedbackIntact(target.page(), requireClear));
    }

    private enum ImageSendOutcome {
        CONFIRMED("", ""),
        PRECHECK_BLOCKED("图片上传前校验未通过，未上传", "图片尚未上传，岗位、会话、材料或控件无法核实，请在原平台确认"),
        UPLOAD_UNCONFIRMED("图片上传已尝试，但未确认回执", "图片上传已尝试，结果未确认，额度已保留，请在原平台核实"),
        UPLOAD_ERROR("图片上传调用异常，未确认结果", "图片上传调用发生异常，额度已保留，请在原平台核实");

        private final String note;
        private final String takeoverMessage;

        ImageSendOutcome(String note, String takeoverMessage) {
            this.note = note;
            this.takeoverMessage = takeoverMessage;
        }
    }

    private ImageSendOutcome sendImageResume(ChatTarget target, JobMatchCandidateEntity candidate) {
        boolean uploadAttempted = false;
        try {
            if (target.thread() == null || !chatStillActive(target)) return ImageSendOutcome.PRECHECK_BLOCKED;
            var inputs = target.page().locator(IMAGE_UPLOAD);
            for (int second = 0; second < 2; second++) {
                String state = attachmentState(target);
                if (!List.of("waiting", "sending", "ready").contains(state) || inputs.count() > 1)
                    return ImageSendOutcome.PRECHECK_BLOCKED;
                if ("ready".equals(state) && inputs.count() == 1) break;
                PlaywrightUtil.sleep(1);
                if (!chatStillActive(target)) return ImageSendOutcome.PRECHECK_BLOCKED;
            }
            // 固定唯一的实际控件，避免 Locator 在等待或文件读取后自动命中新会话。
            var controls = inputs.elementHandles();
            if (target.selectedNavigator() != null && controls.size() <= 1 && resumeMatchService.isAttachmentCurrent(candidate)) {
                String state = attachmentState(target);
                if (PlatformFeedback.inspect(target.page(), "boss") != PlatformFeedback.Signal.CLEAR || !chatStillActive(target))
                    return ImageSendOutcome.PRECHECK_BLOCKED;
                if (!target.platformGreetingSent() && ("waiting".equals(state) || "sending".equals(state)))
                    throw new DeliveryAttempt.ForReview(Reason.TEXT_UNVERIFIED);
                if (controls.isEmpty() && "ready".equals(state))
                    throw new DeliveryAttempt.ForReview(target.platformGreetingSent() ? Reason.PLATFORM_NO_IMAGE : Reason.IMAGE_UNVERIFIED);
            }
            if (controls.size() != 1 || !"ready".equals(attachmentState(target)))
                return ImageSendOutcome.PRECHECK_BLOCKED;
            var upload = controls.getFirst();
            var image = bossResumeImageService.snapshot().orElse(null);
            var review = candidate.getDeliveryReview();
            if (image == null || (review != null && (!image.digest().equals(review.imageDigest())
                    || !image.name().equals(review.imageName()) || !resumeMatchService.isAttachmentCurrent(candidate)))) {
                return ImageSendOutcome.PRECHECK_BLOCKED;
            }
            String id = extractEncryptId(candidate.getJobUrl());
            if (id == null || bossService.isPostingClosed(id) || closedStatus(target.page()) != null
                    || checkDetailPageRiskAndTrip(target.page()) || inputs.count() != 1
                    || candidate.getSelectedBatchId() != null && PlatformFeedback.inspect(target.page(), "boss") != PlatformFeedback.Signal.CLEAR
                    // JSHandle 参数必须从所属会话句柄发起 evaluate。使用 ElementHandle.evaluate
                    // 在打包驱动下会把两个同页句柄判成不同上下文，上传尚未开始就抛异常。
                    || !Boolean.TRUE.equals(target.thread().evaluate("(chat, el) => chat.owns(el) && !el.disabled", upload))
                    || !"ready".equals(attachmentState(target)) || !chatStillActive(target))
                return ImageSendOutcome.PRECHECK_BLOCKED;
            uploadAttempted = true;
            // 从调用 setInputFiles 起就视为已尝试；驱动可能在返回前已触发 change/上传。
            upload.setInputFiles(new FilePayload(image.name(), image.contentType(), image.bytes()));
            return waitForImageMessageSent(target, candidate.getSelectedBatchId() != null)
                    ? ImageSendOutcome.CONFIRMED : ImageSendOutcome.UPLOAD_UNCONFIRMED;
        } catch (DeliveryAttempt.ForReview isolated) {
            throw isolated;
        } catch (java.io.IOException | RuntimeException error) {
            log.warn("图片简历{}未获确认：{}", uploadAttempted ? "上传后" : "上传前", error.getClass().getSimpleName());
            return uploadAttempted ? ImageSendOutcome.UPLOAD_ERROR : ImageSendOutcome.PRECHECK_BLOCKED;
        }
    }

    private boolean waitForImageMessageSent(ChatTarget target, boolean selected) {
        int stableSeconds = 0;
        for (int second = 0; second < IMAGE_SEND_CONFIRM_TIMEOUT_SECONDS; second++) {
            if (!chatStillActive(target)) return false;
            if (selected && PlatformFeedback.inspect(target.page(), "boss") != PlatformFeedback.Signal.CLEAR) return false;
            String state = attachmentState(target);
            if ("lost".equals(state) || "failed".equals(state)) return false;
            // 连续三次读到同一会话的新图片，避免把刚插入的临时消息当成完成。
            stableSeconds = "image".equals(state) ? stableSeconds + 1 : 0;
            if (stableSeconds >= 3) return chatStillActive(target);
            PlaywrightUtil.sleep(1);
        }
        if (selected && List.of("ready", "sending", "image").contains(attachmentState(target))
                && PlatformFeedback.inspect(target.page(), "boss") == PlatformFeedback.Signal.CLEAR && chatStillActive(target))
            throw new DeliveryAttempt.ForReview(target.platformGreetingSent() ? Reason.PLATFORM_IMAGE_UNVERIFIED : Reason.IMAGE_UNVERIFIED);
        return false;
    }

    /**
     * 检查岗位薪资是否符合预期
     *
     * @return boolean
     * true 不符合预期
     * false 符合预期
     * 期望的最低薪资如果比岗位最高薪资还小，则不符合（薪资给的太少）
     * 期望的最高薪资如果比岗位最低薪资还小，则不符合(要求太高满足不了)
     */
    private boolean isSalaryNotExpected(String salary) {
        try {
            // 1. 如果没有期望薪资范围，直接返回 false，表示"薪资并非不符合预期"
            List<Integer> expectedSalary = config.getExpectedSalary();
            if (!hasExpectedSalary(expectedSalary)) {
                return false;
            }

            // 2. 清理薪资文本（比如去掉 "·15薪"）
            salary = removeYearBonusText(salary);

            // 3. 如果薪资格式不符合预期（如缺少 "K" / "k"），直接返回 true，表示"薪资不符合预期"
            if (!isSalaryInExpectedFormat(salary)) {
                return true;
            }

            // 4. 进一步清理薪资文本，比如去除 "K"、"k"、"·" 等
            salary = cleanSalaryText(salary);

            // 5. 判断是 "月薪" 还是 "日薪"
            String jobType = detectJobType(salary);
            salary = removeDayUnitIfNeeded(salary); // 如果是按天，则去除 "元/天"

            // 6. 解析薪资范围并检查是否超出预期
            Integer[] jobSalaryRange = parseSalaryRange(salary);
            return isSalaryOutOfRange(jobSalaryRange,
                    getMinimumSalary(expectedSalary),
                    getMaximumSalary(expectedSalary),
                    jobType);

        } catch (Exception e) {
            log.error("岗位薪资获取异常！薪资文本【{}】,异常信息【{}】", salary, e.getMessage(), e);
            // 出错时，您可根据业务需求决定返回 true 或 false
            // 这里假设出错时无法判断，视为不满足预期 => 返回 true
            return true;
        }
    }

    /**
     * 是否存在有效的期望薪资范围
     */
    private boolean hasExpectedSalary(List<Integer> expectedSalary) {
        return expectedSalary != null && !expectedSalary.isEmpty();
    }

    /**
     * 去掉年终奖信息，如 "·15薪"、"·13薪"。
     */
    private String removeYearBonusText(String salary) {
        if (salary.contains("薪")) {
            // 使用正则去除 "·任意数字薪"
            return salary.replaceAll("·\\d+薪", "");
        }
        return salary;
    }

    /**
     * 判断是否是按天计薪，如发现 "元/天" 则认为是日薪
     */
    private String detectJobType(String salary) {
        if (salary.contains("元/天")) {
            return "day";
        }
        return "mouth";
    }

    /**
     * 如果是日薪，则去除 "元/天"
     */
    private String removeDayUnitIfNeeded(String salary) {
        if (salary.contains("元/天")) {
            return salary.replaceAll("元/天", "");
        }
        return salary;
    }

    private Integer getMinimumSalary(List<Integer> expectedSalary) {
        return expectedSalary != null && !expectedSalary.isEmpty() ? expectedSalary.get(0) : null;
    }

    private Integer getMaximumSalary(List<Integer> expectedSalary) {
        return expectedSalary != null && expectedSalary.size() > 1 ? expectedSalary.get(1) : null;
    }

    private boolean isSalaryInExpectedFormat(String salaryText) {
        return salaryText.contains("K") || salaryText.contains("k") || salaryText.contains("元/天");
    }

    private String cleanSalaryText(String salaryText) {
        salaryText = salaryText.replace("K", "").replace("k", "");
        int dotIndex = salaryText.indexOf('·');
        if (dotIndex != -1) {
            salaryText = salaryText.substring(0, dotIndex);
        }
        return salaryText;
    }

    private boolean isSalaryOutOfRange(Integer[] jobSalary, Integer miniSalary, Integer maxSalary,
                                       String jobType) {
        if (jobSalary == null || jobSalary.length == 0) {
            return true;
        }
        if (miniSalary == null) {
            return false;
        }
        if (Objects.equals("day", jobType)) {
            // 期望薪资转为平均每日的工资
            if (maxSalary != null) {
                maxSalary = BigDecimal.valueOf(maxSalary).multiply(BigDecimal.valueOf(1000))
                        .divide(BigDecimal.valueOf(21.75), 0, RoundingMode.HALF_UP).intValue();
            }
            miniSalary = BigDecimal.valueOf(miniSalary).multiply(BigDecimal.valueOf(1000))
                    .divide(BigDecimal.valueOf(21.75), 0, RoundingMode.HALF_UP).intValue();
        }
        int jobMin = jobSalary[0];
        int jobMax = jobSalary.length > 1 ? jobSalary[1] : jobSalary[0];
        // 如果职位最高薪资低于期望的最低薪资，返回不符合
        if (jobMax < miniSalary) {
            return true;
        }
        // 如果职位最低薪资高于期望的最高薪资，返回不符合
        return maxSalary != null && maxSalary > 0 && jobMin > maxSalary;
    }

    public boolean containsDeadStatus(String activeTimeText, List<String> deadStatus) {
        for (String status : deadStatus) {
            if (activeTimeText.contains(status)) {
                return true;// 一旦找到包含的值，立即返回 true
            }
        }
        return false;// 如果没有找到，返回 false
    }

    /** AI 生成结果：skipCurrentJob=true 表示只跳过当前岗位，不影响同企业的其他岗位。 */
    private record AiMessageDecision(boolean skipCurrentJob, String message) {}

    private AiMessageDecision generateAiMessage(String keyword, String company, String jobName, String salary, String jd) {
        AiEntity aiConfig = aiService.getAiConfig();
        String introduce = (aiConfig != null && aiConfig.getIntroduce() != null) ? aiConfig.getIntroduce() : "";
        String prompt = (aiConfig != null) ? aiConfig.getPrompt() : null;
        StringBuilder jdContext = new StringBuilder();
        if (company != null && !company.isBlank()) {
            jdContext.append("公司名称：").append(company).append("；");
        }
        if (salary != null && !salary.isBlank()) {
            jdContext.append("岗位薪资：").append(salary).append("；");
        }
        if (jdContext.length() > 0) {
            jdContext.append("\n");
        }
        jdContext.append(jd != null ? jd : "");
        String enrichedJd = jdContext.toString();

        try {
            String requestMessage;
            if (prompt != null && !prompt.isBlank()) {
                try {
                    requestMessage = String.format(prompt, introduce, keyword, jobName, enrichedJd, config.getSayHi());
                } catch (Exception formatEx) {
                    log.warn("自定义 AI 提示词格式无效（如未转义 %），回退默认模板: {}", formatEx.getMessage());
                    requestMessage = buildDefaultPrompt(introduce, keyword, jobName, enrichedJd);
                }
            } else {
                requestMessage = buildDefaultPrompt(introduce, keyword, jobName, enrichedJd);
            }
            String result = aiService.sendRequest(requestMessage);
            if (result == null) {
                return new AiMessageDecision(false, config.getSayHi());
            }
            if (isAiRejectResponse(result)) {
                return new AiMessageDecision(true, null);
            }
            return new AiMessageDecision(false, result);
        } catch (Exception e) {
            log.warn("AI请求失败，使用原有打招呼语: {}", e.getMessage());
            return new AiMessageDecision(false, config.getSayHi());
        }
    }

    /**
     * 识别 AI 明确的拒绝响应（独立的 false 或 false: 原因），
     * 避免正常招呼语中偶然出现 false 字样时误跳过企业。
     */
    private boolean isAiRejectResponse(String result) {
        return result != null
                && (result.trim().matches("(?i)^[*`'\"\\s]*false[*`'\"。.!！\\s]*$")
                || result.trim().matches("(?is)^[*`'\"\\s]*false[*`'\"\\s]*[:：].*$"));
    }

    private String buildDefaultPrompt(String introduce, String keyword, String jobName, String jd) {
        return "请基于以下信息生成简洁友好的中文打招呼语，不超过60字：\n" +
                "个人介绍：" + introduce + "\n" +
                "关键词：" + keyword + "\n" +
                "职位名称：" + jobName + "\n" +
                "职位描述：" + jd + "\n" +
                "参考语：" + config.getSayHi();
    }

    private Integer[] parseSalaryRange(String salaryText) {
        try {
            return Arrays.stream(salaryText.split("-")).map(s -> s.replaceAll("[^0-9]", "")) // 去除非数字字符
                    .map(Integer::parseInt) // 转换为Integer
                    .toArray(Integer[]::new); // 转换为Integer数组
        } catch (Exception e) {
            log.error("薪资解析异常！{}", e.getMessage(), e);
        }
        return null;
    }

    /** wait_time 没配或配得不合法时用的秒数 */
    private static final int DEFAULT_WAIT_TIME_SECONDS = 10;

    /**
     * 取配置里的 wait_time（秒），非法值一律退回默认值。
     */
    private int resolveWaitTimeSeconds() {
        try {
            String raw = config == null ? null : config.getWaitTime();
            if (raw != null && !raw.isBlank()) {
                int parsed = Integer.parseInt(raw.trim());
                if (parsed > 0) {
                    return parsed;
                }
            }
        } catch (NumberFormatException ignored) {
            // 配置里塞了非数字，用默认值
        }
        return DEFAULT_WAIT_TIME_SECONDS;
    }

    /**
     * 每处理完一个岗位后的停顿。
     * <p>
     * 上一轮实测 7 分钟连刷 297 个岗位详情，直接把 Boss 风控触发了，
     * 后续关键词全部被弹到安全验证页。这里按 wait_time 降速：
     * 正常模式在 [wait_time/2, wait_time] 之间随机，避免固定节奏本身成为特征；
     * 调试模式固定用最大值 wait_time，方便观察。
     */
    private void pauseBetweenJobs() {
        int waitTime = resolveWaitTimeSeconds();
        int seconds;
        if (Boolean.TRUE.equals(config.getDebugger())) {
            seconds = waitTime;
        } else {
            int min = Math.max(1, waitTime / 2);
            seconds = min >= waitTime ? waitTime
                    : ThreadLocalRandom.current().nextInt(min, waitTime + 1);
        }
        log.debug("岗位间停顿 {} 秒（wait_time={}，debugger={}）", seconds, waitTime, config.getDebugger());
        com.getjobs.worker.common.HumanBehaviorPacer.interruptibleSleepMillis(seconds * 1000L, this::isStopRequested);
    }

    /** 左侧列表卡片 DOM 轻量摘要（点击前预过滤使用，零 detail.json 请求）。 */
    public record CardPreview(String jobName, String companyName, String salary, String location, String url) {
        public CardPreview(String jobName, String companyName, String salary, String location) {
            this(jobName, companyName, salary, location, null);
        }
    }

    /** 点击前预过滤拦截结论（返回 null 表示通过预检，可以点击详情）。 */
    public record PreFilterDecision(String decision, String reason, int score) {}

    private CardPreview readCardPreview(Locator card) {
        if (card == null) return null;
        try {
            Object raw = card.evaluate(
                    """
                    el => {
                      const pick = (sels) => {
                        for (const s of sels) {
                          const n = el.querySelector(s);
                          if (n && n.innerText && n.innerText.trim()) return n.innerText.trim();
                        }
                        return '';
                      };
                      return JSON.stringify({
                        jobName: pick(['a.job-name', '.job-name', '.job-title']),
                        url: el.querySelector('a[href*="/job_detail/"]')?.href || '',
                        companyName: pick(['span.boss-name', '.boss-name', 'a.company-name', '.company-name', 'h3.company-name']),
                        salary: pick(['span.job-salary', '.job-salary', 'span.salary', '.salary']),
                        location: pick(['span.company-location', '.company-location', '.job-area'])
                      });
                    }
                    """,
                    null,
                    new Locator.EvaluateOptions().setTimeout(1500)
            );
            if (raw == null) return null;
            JSONObject obj = new JSONObject(String.valueOf(raw));
            String jobName = obj.optString("jobName", "").trim();
            String companyName = obj.optString("companyName", "").trim();
            String rawSalary = obj.optString("salary", "").trim();
            String decodedSalary = rawSalary.isEmpty() ? "" : decodeSalary(rawSalary);
            String location = obj.optString("location", "").trim();
            return new CardPreview(jobName, companyName, decodedSalary, location, obj.optString("url", ""));
        } catch (Throwable e) {
            log.debug("读取左侧卡片 DOM 摘要失败，回退为常规点击：{}", e.getMessage());
            return null;
        }
    }

    private PreFilterDecision evaluateCardPreFilter(CardPreview preview, String keyword) {
        if (preview == null) return null;
        boolean allowIntern = (keyword != null && keyword.contains("实习"))
                || (config != null && config.getKeywords() != null
                && config.getKeywords().stream().anyMatch(k -> k != null && k.contains("实习")));
        String dupPlatform = null;
        if (resumeMatchService != null
                && !preview.companyName().isBlank()
                && !preview.jobName().isBlank()) {
            dupPlatform = resumeMatchService.findDeliveredPlatformCrossPlatform("boss", preview.companyName(), preview.jobName());
        }
        return evaluateCardPreFilterRules(
                preview,
                allowIntern,
                blackCompanies,
                blackJobs,
                blackCompanyRoles,
                config != null ? config.getExpectedSalary() : null,
                dupPlatform
        );
    }

    /**
     * 纯逻辑点击前 DOM 预过滤（可单测）：仅当左侧卡片文本明确命中硬规则时才跳过，
     * 防止因页面局部改版或字体加密未解码导致误杀优质岗位。
     */
    public static PreFilterDecision evaluateCardPreFilterRules(
            CardPreview preview,
            boolean allowIntern,
            Collection<String> blackCompanies,
            Collection<String> blackJobs,
            Collection<String> blackCompanyRoles,
            List<Integer> expectedSalary,
            String crossPlatformDuplicate
    ) {
        if (preview == null) return null;
        String company = preview.companyName() != null ? preview.companyName().trim() : "";
        String jobName = preview.jobName() != null ? preview.jobName().trim() : "";
        String salary = preview.salary() != null ? preview.salary().trim() : "";

        String outsourcingReason = com.getjobs.worker.common.JobRelevanceFilter.findOutsourcingReason(company, jobName, null);
        if (outsourcingReason != null) {
            return new PreFilterDecision("SKIP_OUTSOURCING", outsourcingReason + "（点击前预过滤）", 0);
        }
        String blacklistReason = com.getjobs.worker.common.JobRelevanceFilter.findBlacklistReason(
                company, jobName, null, blackCompanies, blackJobs, null);
        if (blacklistReason != null) {
            return new PreFilterDecision("SKIP_BLACKLIST", blacklistReason + "（点击前预过滤）", 0);
        }
        if (!company.isEmpty() && !jobName.isEmpty()
                && com.getjobs.application.service.RoleFamilyNormalizer.matchesAny(blackCompanyRoles, company, jobName)) {
            return new PreFilterDecision("SKIP_BLACKLIST", "同公司同类岗位已被拒（点击前预过滤）", 0);
        }
        if (!allowIntern && !jobName.isEmpty() && jobName.contains("实习")) {
            return new PreFilterDecision("SKIP_BLACKLIST", "实习岗位（点击前预过滤）", 5);
        }
        if (crossPlatformDuplicate != null && !crossPlatformDuplicate.isBlank()) {
            return new PreFilterDecision("SKIP_DUPLICATE", "已在 " + crossPlatformDuplicate + " 投递过同公司同类岗位（点击前预过滤）", 0);
        }
        if (!salary.isEmpty() && expectedSalary != null && !expectedSalary.isEmpty()
                && looksLikeCleanSalaryRange(salary)
                && isSalaryOutOfExpectedRangeStatic(salary, expectedSalary)) {
            return new PreFilterDecision("SKIP_SALARY", "薪资(" + salary + ")不在期望范围" + expectedSalary + "（点击前预过滤）", 10);
        }
        return null;
    }

    private static boolean looksLikeCleanSalaryRange(String salary) {
        // 仅当包含清晰的 ASCII 数字与 K/元/天 单位时才在点击前按薪资跳过，避免 Boss 私有字体未解码时误杀
        return salary != null && salary.matches("^\\s*\\d{1,4}\\s*-\\s*\\d{1,4}\\s*(?:[Kk]|元/天).*$");
    }

    private static boolean isSalaryOutOfExpectedRangeStatic(String rawSalary, List<Integer> expectedSalary) {
        try {
            String s = rawSalary.replaceAll("·\\d+薪", "").trim();
            boolean isDay = s.contains("元/天");
            s = s.replace("K", "").replace("k", "").replace("元/天", "");
            int dotIdx = s.indexOf('·');
            if (dotIdx >= 0) s = s.substring(0, dotIdx);
            String[] parts = s.split("-");
            if (parts.length < 1) return false;
            int jobMin = Integer.parseInt(parts[0].replaceAll("[^0-9]", ""));
            int jobMax = parts.length > 1 ? Integer.parseInt(parts[1].replaceAll("[^0-9]", "")) : jobMin;
            Integer minExp = expectedSalary.get(0);
            Integer maxExp = expectedSalary.size() > 1 ? expectedSalary.get(1) : null;
            if (minExp == null) return false;
            if (isDay) {
                minExp = BigDecimal.valueOf(minExp).multiply(BigDecimal.valueOf(1000))
                        .divide(BigDecimal.valueOf(21.75), 0, RoundingMode.HALF_UP).intValue();
                if (maxExp != null) {
                    maxExp = BigDecimal.valueOf(maxExp).multiply(BigDecimal.valueOf(1000))
                            .divide(BigDecimal.valueOf(21.75), 0, RoundingMode.HALF_UP).intValue();
                }
            }
            if (jobMax < minExp) return true;
            return maxExp != null && maxExp > 0 && jobMin > maxExp;
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * 主列表页实时风控/安全验证探测（含 URL 跳转、正文提示与页内极验/滑块浮层）：
     * 一旦命中立即触发人工接管告警并熔断暂停，彻底杜绝触发风控后继续盲点撞墙。
     */
    private boolean checkMainPageRiskAndTrip(String keyword) {
        if (page == null) return false;
        try {
            String url = safeUrl();
            if (isSecurityVerifyUrl(url)) {
                String reason = "检测到 Boss 直聘跳转至安全验证页（" + url + "），已立即熔断暂停，请手动完成验证后休整冷却";
                triggerBossTakeoverAlert(keyword, reason);
                return true;
            }
            boolean inlineVerifyVisible = false;
            try {
                Locator modal = page.locator("div.geetest_panel, div.geetest_popup_box, .verify-slider-dialog, .sec-verify-dialog, iframe[src*='verify'], iframe[src*='captcha']");
                if (modal.count() > 0 && modal.first().isVisible()) {
                    inlineVerifyVisible = true;
                }
            } catch (Exception ignored) {}
            if (inlineVerifyVisible) {
                String reason = "检测到 Boss 直聘页内弹出人机安全验证浮层，已立即熔断暂停保护账号";
                triggerBossTakeoverAlert(keyword, reason);
                return true;
            }
            if (checkDetailPageRiskAndTrip(page)) {
                return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private void triggerBossTakeoverAlert(String keyword, String reason) {
        log.warn("【{}】[风控熔断] {}", keyword, reason);
        emitStatus("[风控熔断] " + reason);
        if (accountRiskService != null) {
            accountRiskService.raiseHumanTakeoverAlert("BOSS直聘", reason);
        }
        safetyGuard.tripForHumanTakeover("BOSS直聘", reason, accountRiskService != null ? null : notificationService);
    }

    /**
     * 判断是不是 Boss 的安全验证页。
     * <p>
     * 实测密集遍历后会被弹到 /web/passport/zp/verify.html（极验滑块，页面上是
     * div.geetest_success_correct 那一套），而原来的判断只认 verify-slider，
     * 导致真正遇到验证时程序把关键词当失败跳过，人也不知道要去过验证。
     */
    private static boolean isSecurityVerifyUrl(String url) {
        if (url == null) {
            return false;
        }
        return url.contains("/web/user/safe/verify-slider")
                || url.contains("/web/passport/zp/verify")
                || url.contains("/web/passport/zp/security")
                || url.contains("security-check");
    }

    private void waitForSliderVerify(Page page) {
        // 最多等待 5 分钟；全程轮询并响应停止信号，不再阻塞 System.in.read()
        long start = System.currentTimeMillis();
        boolean notified = false;
        while (true) {
            if (isStopRequested()) {
                log.info("等待滑块验证期间收到停止指令，结束等待");
                return;
            }
            if ((System.currentTimeMillis() - start) > 5 * 60 * 1000) {
                String timeoutReason = "检测到滑块验证且 5 分钟未完成，已自动暂停等待人工处理";
                if (accountRiskService != null) {
                    accountRiskService.raiseHumanTakeoverAlert("BOSS直聘", timeoutReason);
                }
                safetyGuard.tripForHumanTakeover("BOSS直聘", timeoutReason, accountRiskService != null ? null : notificationService);
                throw new RuntimeException("滑块验证超时！");
            }
            String url = page != null ? page.url() : "";
            if (!isSecurityVerifyUrl(url)) {
                if (notified) {
                    log.info("Boss 滑块验证已通过，恢复投递");
                    if (accountRiskService != null) {
                        accountRiskService.acknowledgeAlert();
                    }
                }
                return;
            }
            if (!notified) {
                notified = true;
                if (progressCallback != null) {
                    progressCallback.accept("检测到 Boss 直聘安全验证，请在浏览器中完成滑块验证，通过后自动继续...", 0, 0);
                }
                String verifyReason = "检测到安全滑块验证，请在本地浏览器中手动完成验证，系统不会自动绕过验证码。";
                if (accountRiskService != null) {
                    accountRiskService.raiseHumanTakeoverAlert("BOSS直聘", verifyReason);
                } else if (notificationService != null) {
                    try {
                        notificationService.broadcastUrgent("[BOSS直聘 需人工接管] " + verifyReason);
                    } catch (Exception ignored) {}
                }
                log.warn("检测到 Boss 滑块验证页面，等待用户在浏览器完成验证（最多 5 分钟）");
            }
            PlaywrightUtil.sleep(2);
        }
    }


    private boolean checkDetailPageRiskAndTrip(Page targetPage) {
        return checkDetailPageRiskAndTrip(targetPage, false);
    }

    private boolean checkDetailPageRiskAndTrip(Page targetPage, boolean inspectLayers) {
        if (targetPage == null) return false;
        try {
            var risk = inspectLayers ? PlatformFeedback.inspect(targetPage, "boss") : PlatformFeedback.bossPageRisk(targetPage);
            if (risk != PlatformFeedback.Signal.CLEAR) {
                String anomaly = risk.pauseMessage();
                emitStatus("[风控护航] " + anomaly);
                if (accountRiskService != null) {
                    accountRiskService.raiseHumanTakeoverAlert("BOSS直聘", anomaly);
                }
                safetyGuard.tripForHumanTakeover("BOSS直聘", anomaly, accountRiskService != null ? null : notificationService);
                return true;
            }
        } catch (RuntimeException failure) {
            log.warn("无法核实平台页面状态：{}", failure.getClass().getSimpleName());
            stopRun("页面状态无法核实，已暂停，请检查登录及页面状态");
            return true;
        }
        return false;
    }

    private boolean isLoginRequired() {
        try {
            Locator buttonLocator = page.locator(LOGIN_BTNS);
            if (buttonLocator.count() > 0 && buttonLocator.textContent().contains("登录")) {
                return true;
            }
        } catch (Exception e) {
            try {
                page.locator(PAGE_HEADER).waitFor();
                Locator errorLoginLocator = page.locator(ERROR_PAGE_LOGIN);
                if (errorLoginLocator.count() > 0) {
                    errorLoginLocator.click();
                }
                return true;
            } catch (Exception ex) {
                log.info("没有出现403访问异常");
            }
            log.info("cookie有效，已登录...");
            return false;
        }
        return false;
    }

}
