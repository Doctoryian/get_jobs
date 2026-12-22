package com.getjobs.worker.job51;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.DeliverySelection;
import com.getjobs.worker.common.DeliveryAttempt;
import com.getjobs.worker.common.PlatformFeedback;
import com.getjobs.application.service.SelectedDeliveryQueue.Reason;
import com.getjobs.worker.service.StandardJobService;
import com.getjobs.application.service.Job51Service;
import com.getjobs.worker.utils.JobUtils;
import com.getjobs.worker.utils.PlaywrightUtil;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.WaitForSelectorState;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * @author loks666
 * 项目链接: <a href="https://github.com/loks666/get_jobs">https://github.com/loks666/get_jobs</a>
 * 前程无忧自动投递简历 - Playwright版本
 */
@Slf4j
@Component
@Scope("prototype")
@RequiredArgsConstructor
public class Job51 implements StandardJobService.Worker {

    // 显式setter，避免对 Lombok 的依赖导致编译问题
    @Setter
    private Page page;

    @Setter
    private Job51Config config;

    @Setter
    private ProgressCallback progressCallback;

    @Setter
    private Supplier<Boolean> shouldStopCallback;

    private final List<String> resultList = new ArrayList<>();
    private final Job51Service job51Service;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.getjobs.application.service.BossService bossService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.getjobs.application.service.NotificationService notificationService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.getjobs.application.service.AiService aiService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.getjobs.application.service.ResumeMatchService resumeMatchService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.getjobs.application.service.AccountRiskService accountRiskService;
    @Setter
    private Integer maxPerRunOverride;
    @Setter
    private boolean scanOnlyMode = false;
    @Setter
    private Integer scanMaxJobsPerKeyword;
    private int scanMatchedCount = 0;
    private int scannedInKeyword = 0;
    private String currentKeyword;
    private com.getjobs.worker.common.DeliverySafetyGuard safetyGuard = new com.getjobs.worker.common.DeliverySafetyGuard();
    private boolean networkHooked = false;
    private java.util.function.Consumer<com.microsoft.playwright.Response> responseListener;
    private boolean reachedDailyLimit = false;
    private final java.util.Set<String> processedRequestIds = new java.util.HashSet<>();
    @Getter
    private int currentPageNum = 0;

    private static final int DEFAULT_MAX_PAGE = 50;
    private static final int MAX_BATCH_SIZE = 5;
    private static final String BASE_URL = "https://we.51job.com/pc/search?";

    /**
     * 进度回调接口
     */
    @FunctionalInterface
    public interface ProgressCallback {
        void accept(String message, Integer current, Integer total);
    }

    /**
     * 准备工作：加载配置、初始化数据
     */
    public void prepare() {
        resultList.clear();
        reachedDailyLimit = false;
        scanMatchedCount = 0;
        scannedInKeyword = 0;
        processedRequestIds.clear();
        safetyGuard = resumeMatchService != null
                ? resumeMatchService.createSafetyGuard(maxPerRunOverride)
                : com.getjobs.worker.common.DeliverySafetyGuard.fromPreset("balanced", maxPerRunOverride);
    }

    private int scanCapPerKeyword() {
        return (scanMaxJobsPerKeyword != null && scanMaxJobsPerKeyword > 0) ? scanMaxJobsPerKeyword : 20;
    }

    /** 精准投递用户在候选池勾选的 51job 高分岗位。 */
    public int deliverCandidates(java.util.List<com.getjobs.application.entity.JobMatchCandidateEntity> candidates) {
        if (page == null || candidates == null || candidates.isEmpty()) return 0;
        this.safetyGuard = resumeMatchService != null
                ? resumeMatchService.createSafetyGuard(candidates.size())
                : com.getjobs.worker.common.DeliverySafetyGuard.fromPreset("balanced", candidates.size());
        int sent = 0;
        java.util.Set<String> rejectedRoles = bossService != null ? bossService.getBlackCompanyRoles() : java.util.Collections.emptySet();
        for (int idx = 0; idx < candidates.size(); idx++) {
            if (shouldStop() || safetyGuard.isTripped()) break;
            com.getjobs.application.entity.JobMatchCandidateEntity item = candidates.get(idx);
            if (!DeliverySelection.readyForItem(resumeMatchService, candidates, idx, "51job")) {
                sendProgress("岗位、门槛或材料已变化，暂停本批并请重新核对", idx + 1, candidates.size());
                break;
            }
            com.getjobs.worker.common.DeliverySafetyGuard.CheckResult guard =
                    safetyGuard.checkBeforeDelivery(item.getCompanyName(), item.getJobName(), rejectedRoles);
            if (guard.decision() == com.getjobs.worker.common.DeliverySafetyGuard.Decision.SKIP_COMPANY_ROLE_REJECTED) {
                resumeMatchService.skipSelected(item, Reason.FILTERED);
                log.info("[51job] {}", guard.reason());
                continue;
            }
            if (guard.shouldStopRun()) {
                log.warn("[51job] {}", guard.reason());
                sendProgress(guard.reason(), idx + 1, candidates.size());
                break;
            }
            Page detailPage = null;
            try {
                resumeMatchService.checkSelectedItem(item);
                sendProgress(String.format("正在定向投递 (%d/%d)：%s · %s", idx + 1, candidates.size(), item.getCompanyName(), item.getJobName()), idx + 1, candidates.size());
                detailPage = page.context().newPage();
                var response = detailPage.navigate(item.getJobUrl().trim(), new Page.NavigateOptions().setTimeout(30000));
                if (response != null && !response.ok()) {
                    safetyGuard.tripForHumanTakeover("51job", "岗位页面加载失败，未点击，请核实登录和网络", null);
                    break;
                }
                com.getjobs.worker.common.HumanBehaviorPacer.dwellOnJobCard(
                        detailPage, ".bmsg.job_msg, .tCompany_main",
                        item.getJdSummary() != null ? item.getJdSummary().length() : 180,
                        safetyGuard.getPreset(), this::shouldStop);
                if (checkPageRiskAndTrip(detailPage)) {
                    break;
                }
                if (PlatformFeedback.before(detailPage, item, resumeMatchService, safetyGuard)) {
                    if (safetyGuard.isTripped()) break;
                    continue;
                }
                Locator applyBtn = detailPage.locator("a:has-text('申请职位'):visible, button:has-text('申请职位'):visible, a.but_sq:visible, #app_ck:visible");
                if (applyBtn.count() == 1 && applyBtn.isVisible()) {
                    if (shouldStop() || safetyGuard.isTripped() || !resumeMatchService.isSelectionCurrent(item)
                            || !DeliverySelection.matchesTarget(item, detailPage.url()) || applyBtn.isDisabled() || shouldStop()) {
                        sendProgress("岗位或材料已变化、按钮不可用或任务已停止，未点击，暂停本批", idx + 1, candidates.size());
                        break;
                    }
                    Page target = detailPage;
                    boolean clicked = DeliveryAttempt.clickSelected(resumeMatchService, safetyGuard, item,
                            this::shouldStop, () -> DeliverySelection.matchesTarget(item, target.url())
                                    && !applyBtn.isDisabled() && resumeMatchService.isSelectionCurrent(item),
                            target, applyBtn, () -> checkPageRiskAndTrip(target));
                    if (clicked) sent++;
                    if (safetyGuard.isTripped() || !clicked && !resumeMatchService.selectionSettled(List.of(item))) {
                        if (safetyGuard.isTripped()) sendProgress(safetyGuard.getTrippedReason(), idx + 1, candidates.size());
                        break;
                    }
                    final int stepNum = idx + 1;
                    safetyGuard.humanPacedWaitAndMaybeBreak(this::shouldStop, m -> sendProgress(m, stepNum, candidates.size()));
                } else {
                    safetyGuard.tripForHumanTakeover("51job", "未找到唯一可见的申请职位按钮，请核对岗位状态", null);
                    break;
                }
            } catch (Exception e) {
                log.warn("[51job] 定向操作中断：{}", e.getClass().getSimpleName());
                safetyGuard.tripForHumanTakeover("51job", "页面或本机记录不可用，请先核对当前岗位", null);
                break;
            } finally {
                if (detailPage != null) {
                    try {
                        detailPage.close();
                    } catch (com.microsoft.playwright.PlaywrightException closeError) {
                        log.warn("关闭定向岗位详情失败：{}", closeError.getClass().getSimpleName());
                    }
                }
            }
        }
        return sent;
    }

    /**
     * 执行投递任务
     * @return 投递数量
     */
    public int execute() {
        prepare();
        long startTime = System.currentTimeMillis();

        try {
            // 检查配置是否有效
            if (config == null) {
                log.error("[51job] 配置为空，无法执行投递任务");
                sendProgress("配置为空，无法执行投递任务", null, null);
                return 0;
            }
            
            if (config.getKeywords() == null || config.getKeywords().isEmpty()) {
                log.warn("[51job] 关键词列表为空，无法执行投递任务");
                sendProgress("关键词列表为空，请先配置搜索关键词", null, null);
                return 0;
            }
            
            // 遍历所有关键词进行投递（每轮随机打乱关键词顺序，避免机械固定序列）
            List<String> kws = com.getjobs.worker.common.HumanBehaviorPacer.shuffledCopy(config.getKeywords());
            for (int k = 0; k < kws.size(); k++) {
                String keyword = kws.get(k);
                if (shouldStop() || reachedDailyLimit || safetyGuard.isTripped()) {
                    sendProgress(safetyGuard.isTripped() ? "风控安全护栏已暂停，请人工检查"
                            : (reachedDailyLimit ? "已达51job今日投递上限" : "用户取消投递"), null, null);
                    break;
                }

                String searchUrl = buildSearchUrl(keyword);
                this.currentKeyword = keyword;
                this.scannedInKeyword = 0;
                deliverByKeyword(keyword, searchUrl);
                if (k < kws.size() - 1 && !shouldStop() && !reachedDailyLimit && !safetyGuard.isTripped()) {
                    safetyGuard.keywordSwitchCooldown(this::shouldStop);
                }
            }

            long duration = System.currentTimeMillis() - startTime;
            String message = scanOnlyMode
                    ? String.format("51job抓岗打分完成，共发现%d个达标岗位，用时%s", scanMatchedCount, formatDuration(duration))
                    : String.format("51job 本轮已记录 %d 个申请操作，实际结果请核对平台回执，用时%s", resultList.size(), formatDuration(duration));
            sendProgress(message, null, null);

        } catch (Exception e) {
            log.error("51job投递过程出现异常", e);
            sendProgress("投递出现异常: " + e.getMessage(), null, null);
        } finally {
            detachNetworkListener();
        }

        return scanOnlyMode ? scanMatchedCount : resultList.size();
    }

    private void detachNetworkListener() {
        if (page != null && responseListener != null) {
            try {
                page.offResponse(responseListener);
            } catch (Exception ignored) {
            }
            responseListener = null;
            networkHooked = false;
        }
    }

    /**
     * 按关键词投递
     */
    private void deliverByKeyword(String keyword, String searchUrl) {
        try {
            // 收敛日志：不输出关键词级日志，仅保留页级摘要

            // 在跳转前监听 51job 搜索接口，抓取 JSON 并保存到数据库 + 打印诊断日志
            if (!networkHooked) {
                try {
                    responseListener = r -> {
                        try {
                            String url = r.url();
                            if (url != null && url.contains("/api/job/search-pc") && "GET".equalsIgnoreCase(r.request().method())) {
                                String text = null;
                                try { text = r.text(); } catch (Throwable ignored) {}
                                // 基于 URL 的 requestId 做去重，避免重复解析
                                String requestId = null;
                                try {
                                    java.net.URI u = new java.net.URI(url);
                                    String q = u.getQuery();
                                    if (q != null) {
                                        for (String part : q.split("&")) {
                                            int i = part.indexOf('=');
                                            if (i > 0 && "requestId".equals(part.substring(0, i))) {
                                                requestId = java.net.URLDecoder.decode(part.substring(i + 1), java.nio.charset.StandardCharsets.UTF_8);
                                                break;
                                            }
                                        }
                                    }
                                } catch (Exception ignored) {}
                                if (requestId != null && !requestId.isBlank() && processedRequestIds.contains(requestId)) {
                                    return;
                                }
                                if (text != null) {
                                    boolean isJson = false;
                                    try {
                                        java.util.Map<String, String> headers = r.headers();
                                        if (headers != null) {
                                            String ct = headers.getOrDefault("content-type", headers.get("Content-Type"));
                                            if (ct != null && ct.toLowerCase().contains("json")) isJson = true;
                                        }
                                    } catch (Throwable ignored) {}
                                    if (isJson) {
                                        job51Service.parseAndPersistJob51SearchJson(text, resumeMatchService == null
                                                ? java.util.Set.of() : resumeMatchService.excludedPostingIds("51job"));
                                        if (requestId != null && !requestId.isBlank()) processedRequestIds.add(requestId);
                                    }
                                }
                            }
                        } catch (Throwable e) {
                            log.debug("[51job] 拦截搜索响应异常: {}", e.getMessage());
                        }
                    };
                    page.onResponse(responseListener);
                    networkHooked = true;
                } catch (Throwable e) {
                    log.warn("[51job] 注册搜索接口监听失败: {}", e.getMessage());
                }
            }

            // 导航到搜索页面
            page.navigate(searchUrl);
            PlaywrightUtil.sleep(1);

            // 检查是否触发验证/限流或需要登录
            if (checkPageRiskAndTrip(page)) {
                return;
            }
            if (checkNeedLogin()) {
                String reason = "前程无忧会话失效，需要重新登录";
                if (accountRiskService != null) {
                    accountRiskService.raiseHumanTakeoverAlert("前程无忧", reason);
                }
                safetyGuard.tripForHumanTakeover("前程无忧", reason, accountRiskService != null ? null : notificationService);
                sendProgress(reason, null, null);
                return;
            }

            // 点击排序选项（选择第一个排序方式）
            try {
                Locator sortOptions = page.locator("div.ss");
                if (sortOptions.count() > 0) {
                    sortOptions.first().click();
                    PlaywrightUtil.sleep(1);
                }
            } catch (Exception e) { /* 静默 */ }

            // 遍历页面投递
            for (int pageNum = 1; pageNum <= DEFAULT_MAX_PAGE; pageNum++) {
                if (shouldStop()) {
                    sendProgress("用户取消投递", null, null);
                    return;
                }

                sendProgress(String.format("正在投递第%d页", pageNum), pageNum, DEFAULT_MAX_PAGE);
                currentPageNum = pageNum;

                // 跳转到指定页码
                if (pageNum > 1 && !jumpToPage(pageNum)) {
                    break;
                }

                PlaywrightUtil.sleep(2);

                // 检查是否出现访问验证
                if (checkPageRiskAndTrip(page) || checkAccessVerification()) {
                    String verifyReason = "前程无忧出现安全访问验证，已自动暂停等待人工处理";
                    if (accountRiskService != null) {
                        accountRiskService.raiseHumanTakeoverAlert("前程无忧", verifyReason);
                    }
                    safetyGuard.tripForHumanTakeover("前程无忧", verifyReason, accountRiskService != null ? null : notificationService);
                    sendProgress(verifyReason, null, null);
                    return;
                }

                // 检测“无职位”文案，提前结束当前关键词
                try {
                    if (detectNoJobs51job()) {
                        sendProgress("该关键词暂无职位，提前结束", null, null);
                        break;
                    }
                } catch (Exception ignored) {}

                // 投递/抓岗当前页面的所有职位
                deliverCurrentPage();
                if (reachedDailyLimit || safetyGuard.isTripped() || shouldStop()) break;
                if (scanOnlyMode && scannedInKeyword >= scanCapPerKeyword()) {
                    sendProgress(String.format("【%s】已达抓岗上限(%d)，切换下一关键词", keyword, scanCapPerKeyword()), null, null);
                    break;
                }

                safetyGuard.pageTurnCooldown(this::shouldStop);
            }

            // 关键词完成
        } catch (Exception e) {
            log.warn("[51job] 关键词 {} 投递异常: {}", keyword, e.getMessage());
            sendProgress("关键词 " + keyword + " 投递异常，继续下一个", null, null);
        }
    }

    private boolean checkPageRiskAndTrip(Page targetPage) {
        if (targetPage == null) return false;
        try {
            String url = targetPage.url();
            String title = "";
            try { title = targetPage.title(); } catch (Exception ignored) {}
            String snippet = "";
            try {
                Object raw = targetPage.evaluate("() => (document.body && document.body.innerText ? document.body.innerText.slice(0, 400) : '')");
                if (raw != null) snippet = String.valueOf(raw);
            } catch (Exception ignored) {}
            String anomaly = com.getjobs.worker.common.DeliverySafetyGuard.detectPageRiskAnomaly("前程无忧", url, title, snippet);
            if (anomaly != null) {
                sendProgress("[风控护航] " + anomaly, null, null);
                if (accountRiskService != null) {
                    accountRiskService.raiseHumanTakeoverAlert("前程无忧", anomaly);
                }
                safetyGuard.tripForHumanTakeover("前程无忧", anomaly, accountRiskService != null ? null : notificationService);
                return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    /**
     * 投递当前页面的所有职位
     */
    private void deliverCurrentPage() {
        try {
            PlaywrightUtil.sleep(1);

            // 同一张卡片内取字段和勾选框。独立的全页数组遇到缺字段会把相邻职位错配。
            Locator cards = page.locator("div.joblist-item");
            int jobCount = cards.count();

            // 选中未命中外包/黑名单/跨平台去重/同司同类拒投且未超安全上限的职位
            java.util.Set<String> blackCompanies = bossService != null ? bossService.getBlackCompanies() : java.util.Collections.emptySet();
            java.util.Set<String> blackJobs = bossService != null ? bossService.getBlackJobs() : java.util.Collections.emptySet();
            java.util.Set<String> rejectedRoles = bossService != null ? bossService.getBlackCompanyRoles() : java.util.Collections.emptySet();
            List<JobMatchCandidateEntity> checkedBatch = new ArrayList<>();
            for (int i = 0; i < jobCount; i++) {
                if (shouldStop()) {
                    return;
                }
                if (scanOnlyMode && scannedInKeyword >= scanCapPerKeyword()) {
                    break;
                }
                try {
                    Locator card = cards.nth(i);
                    Locator link = card.locator("a[href*='/pc/jobdetail'], a[href*='jobs.51job.com/'], a.jname[href]").first();
                    String jobUrl = link.count() == 0 ? null : normalize51Url(link.getAttribute("href"));
                    if (resumeMatchService != null && resumeMatchService.isPostingExcluded("51job", null, jobUrl)) continue;
                    scannedInKeyword++;
                    String title = cardText(card, "[class*='jname text-cut']");
                    String company = cardText(card, "[class*='cname text-cut']");
                    if (title.isBlank() || company.isBlank()) {
                        log.warn("[51job] 第 {} 张卡片缺少岗位名或公司名，未归入相邻岗位", i + 1);
                        continue;
                    }
                    String salary = cardText(card, "[class*='sal shrink-0'], span.sal");
                    String location = cardText(card, ".area, [class*='job-area']");
                    String jdSummary = safeTrim(card.innerText()).replaceAll("\\s+", " ");

                    String outsourcingReason = com.getjobs.worker.common.JobRelevanceFilter.findOutsourcingReason(
                            company, title, jdSummary);
                    if (outsourcingReason != null) {
                        log.info("[51job] 被过滤：{} | 公司：{} | 岗位：{}", outsourcingReason, company, title);
                        record51Candidate(company, title, salary, location, jobUrl, jdSummary, 0, "SKIP_OUTSOURCING", "", outsourcingReason, false, null, null);
                        continue;
                    }
                    String blacklistReason = com.getjobs.worker.common.JobRelevanceFilter.findBlacklistReason(
                            company, title, null, blackCompanies, blackJobs, null);
                    if (blacklistReason != null) {
                        log.info("[51job] 被过滤：{} | 公司：{} | 岗位：{}", blacklistReason, company, title);
                        record51Candidate(company, title, salary, location, jobUrl, jdSummary, 0, "SKIP_BLACKLIST", "", blacklistReason, false, null, null);
                        continue;
                    }
                    if (resumeMatchService != null) {
                        String dupPlatform = resumeMatchService.findDeliveredPlatformCrossPlatform("51job", company, title);
                        if (dupPlatform != null) {
                            String dupReason = "已在 " + dupPlatform + " 投递过同公司同类岗位，跨平台去重跳过";
                            log.info("[51job] 跨平台去重跳过 | 公司：{} | 岗位：{}", company, title);
                            record51Candidate(company, title, salary, location, jobUrl, jdSummary, 0, "SKIP_DUPLICATE", "", dupReason, false, null, null);
                            continue;
                        }
                    }
                    com.getjobs.worker.common.DeliverySafetyGuard.CheckResult guard =
                            safetyGuard.checkBeforeDelivery(company, title, rejectedRoles);
                    if (guard.decision() == com.getjobs.worker.common.DeliverySafetyGuard.Decision.SKIP_COMPANY_ROLE_REJECTED) {
                        log.info("[51job] {}", guard.reason());
                        continue;
                    }
                    if (!scanOnlyMode && guard.shouldStopRun()) {
                        log.warn("[51job] {}", guard.reason());
                        sendProgress(guard.reason(), resultList.size(), null);
                        reachedDailyLimit = true;
                        return;
                    }
                    int minScore = resumeMatchService != null ? resumeMatchService.getMinScore() : com.getjobs.worker.common.JobRelevanceFilter.DEFAULT_MIN_SCORE;
                    com.getjobs.application.service.ResumeMatchService.SelectedResume sel = resumeMatchService != null
                            ? resumeMatchService.selectBestResumeForJob(title, jdSummary, currentKeyword)
                            : null;
                    String resumeText = sel != null ? sel.text() : null;
                    String routedVerId = sel != null ? sel.versionId() : null;
                    String routedLabel = sel != null ? sel.label() : null;
                    com.getjobs.worker.common.JobRelevanceFilter.ScoreResult aiScore =
                            com.getjobs.worker.common.JobRelevanceFilter.evaluateAiScore(
                                    aiService, resumeText, company, title, salary, jdSummary, currentKeyword, minScore);
                    if (!aiScore.matched()) {
                        log.info("[51job] 未达标或未判定（{}，门槛{}），跳过 | 公司：{} | 岗位：{} | 原因：{}", aiScore.decision(), minScore, company, title, aiScore.riskReason());
                        record51Candidate(company, title, salary, location, jobUrl, jdSummary, aiScore.score(), aiScore.decision(), aiScore.matchedEvidence(), aiScore.riskReason(), false, routedVerId, routedLabel);
                        continue;
                    }
                    // 修复 Bug：批量点击提交前先记 delivered=false
                    var candidate = record51Candidate(company, title, salary, location, jobUrl, jdSummary, aiScore.score(), "MATCH", aiScore.matchedEvidence(), aiScore.riskReason(), false, routedVerId, routedLabel);
                    if (scanOnlyMode) {
                        scanMatchedCount++;
                        sendProgress(String.format("[51job] 抓岗达标(%d分)：%s · %s", aiScore.score(), company, title), scanMatchedCount, null);
                        safetyGuard.paceCardBrowse(page, null, jdSummary != null ? jdSummary.length() : 0, this::shouldStop, m -> sendProgress(m, null, null));
                        continue;
                    }

                    if (candidate == null || candidate.getId() == null || candidate.isArchivedForDelivery() || Integer.valueOf(1).equals(candidate.getDelivered())
                            || resumeMatchService.protectedFromAutomaticDelivery(candidate.getId())
                            || checkedBatch.stream().anyMatch(item -> item.getId().equals(candidate.getId()))) continue;
                    if (checkedBatch.size() >= batchCapacity()) break;

                    Locator checkbox = card.locator("div.ick");
                    if (checkbox.count() != 1) continue;
                    com.getjobs.worker.common.HumanBehaviorPacer.smoothScrollIntoView(page, checkbox, this::shouldStop);
                    com.getjobs.worker.common.HumanBehaviorPacer.checkboxSelectPause(safetyGuard.getPreset(), this::shouldStop);
                    if (shouldStop() || safetyGuard.isTripped()) return;
                    try {
                        checkbox.click(new Locator.ClickOptions().setTimeout(3000));
                    } catch (RuntimeException clickErr) {
                        pauseBatch("勾选状态不明确，未提交本批岗位，请在原页面核实");
                        return;
                    }

                    checkedBatch.add(candidate);
                    if (checkedBatch.size() >= batchCapacity()) break;
                } catch (Exception e) {
                    log.warn("[51job] 第 {} 张岗位卡片处理失败：{}", i + 1, e.getClass().getSimpleName());
                }
            }

            if (scanOnlyMode) {
                return;
            }

            if (checkedBatch.isEmpty()) {
                log.info("[51job] 当前页无可投递岗位（均被规则跳过或达到保守上限），跳过批量投递");
                return;
            }

            com.getjobs.worker.common.HumanBehaviorPacer.interruptibleSleepMillis(
                    com.getjobs.worker.common.HumanBehaviorPacer.sampleHumanDelayMillis(900L, 2100L), this::shouldStop);

            // 平滑滚动到页面顶部
            page.evaluate("window.scrollTo({top: 0, behavior: 'smooth'})");
            com.getjobs.worker.common.HumanBehaviorPacer.interruptibleSleepMillis(
                    com.getjobs.worker.common.HumanBehaviorPacer.sampleHumanDelayMillis(800L, 1600L), this::shouldStop);

            if (!clickBatchDeliverButton(checkedBatch)) return;

            // 处理单独投递申请弹窗
            handleSeparateDeliveryDialog();

            // 类人右偏态节流 + 阶段性冷却休整，降低高频触达风险
            safetyGuard.humanPacedWaitAndMaybeBreak(this::shouldStop, m -> sendProgress(m, null, null));

        } catch (Exception e) {
            log.error("投递当前页面失败", e);
        }
    }

    private static String cardText(Locator card, String selector) {
        var field = card.locator(selector).first();
        return field.count() == 0 ? "" : safeTrim(field.textContent());
    }

    private static String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }

    private static String normalize51Url(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String t = raw.trim();
        if (t.startsWith("//")) return "https:" + t;
        if (t.startsWith("/")) return "https://we.51job.com" + t;
        return t;
    }

    private JobMatchCandidateEntity record51Candidate(
            String company, String title, String salary, String location, String jobUrl, String jdSummary,
            int score, String decision, String evidence, String risk, boolean delivered,
            String resumeVersionId, String resumeLabel
    ) {
        if (resumeMatchService == null) return null;
        JobMatchCandidateEntity c = new JobMatchCandidateEntity();
        c.setPlatform("51job");
        c.setKeyword(currentKeyword);
        c.setCompanyName(company != null ? company : "");
        c.setJobName(title != null ? title : "");
        c.setSalary(salary != null ? salary : "");
        c.setLocation(location != null ? location : "");
        c.setJobUrl(jobUrl);
        c.setJdSummary(jdSummary);
        c.setScore(score);
        c.setDecision(decision);
        c.setMatchedEvidence(evidence);
        c.setRiskReason(risk);
        c.setResumeVersionId(resumeVersionId);
        c.setResumeLabel(resumeLabel);
        c.setDelivered(delivered ? 1 : 0);
        return resumeMatchService.recordCandidate(c);
    }

    private int batchCapacity() {
        return Math.min(Math.min(MAX_BATCH_SIZE, safetyGuard.remainingDeliverySlots()), resumeMatchService.deliverySlots());
    }

    private void pauseBatch(String reason) {
        safetyGuard.tripForHumanTakeover("前程无忧", reason, null);
        sendProgress(reason, resultList.size(), null);
    }

    // 同一帧核对实际勾选与岗位链接。缺少选中语义、附加勾选或同一 ID 重复均不提交。
    boolean matchesCheckedJobs(List<JobMatchCandidateEntity> expected) {
        if (expected.isEmpty() || confirmedJobIds(expected, expected.size(), 0).size() != expected.size()) return false;
        Object snapshot = page.locator("div.joblist-item").evaluateAll("""
                cards => {
                    const selected = [];
                    for (const card of cards) {
                        const controls = card.querySelectorAll('div.ick');
                        if (controls.length !== 1) return null;
                        const box = controls[0];
                        const inputs = box.querySelectorAll('input[type=checkbox]');
                        const aria = box.getAttribute('aria-checked');
                        if (inputs.length > 1 || (aria !== null && aria !== 'true' && aria !== 'false')) return null;
                        const input = inputs[0];
                        if (input?.indeterminate || (input && aria !== null && input.checked !== (aria === 'true'))) return null;
                        const checked = input ? input.checked : aria !== null ? aria === 'true'
                            : box.matches('.checked, .is-checked, .selected, .on') ? true
                            : box.matches('.unchecked, .is-unchecked, .off') ? false : null;
                        if (checked === null) return null;
                        if (!checked) continue;
                        const link = card.querySelector("a[href*='/pc/jobdetail'], a[href*='jobs.51job.com/'], a.jname[href]");
                        if (!link) return null;
                        selected.push(link.getAttribute('href'));
                    }
                    return selected;
                }
                """);
        if (!(snapshot instanceof List<?> urls) || urls.size() != expected.size()) return false;
        for (int i = 0; i < urls.size(); i++) {
            if (!(urls.get(i) instanceof String url) || !DeliverySelection.matchesTarget(expected.get(i), normalize51Url(url))) return false;
        }
        return true;
    }

    boolean clickBatchDeliverButton(List<JobMatchCandidateEntity> selected) {
        if (selected.isEmpty() || shouldStop() || reachedDailyLimit || safetyGuard.isTripped()) return false;
        try {
            if (selected.size() > batchCapacity()) return false;
            Locator buttons = page.locator("div.tabs_in").locator("button.p_but");
            if (buttons.count() != 2) {
                pauseBatch("批量操作按钮不明确，未提交本批岗位，请在原页面核实");
                return false;
            }
            Locator submit = buttons.nth(1);
            PlaywrightUtil.sleep(1);
            if (shouldStop() || Thread.currentThread().isInterrupted()) return false;
            if (!matchesCheckedJobs(selected)) {
                pauseBatch("实际勾选与待投岗位不一致或无法识别，未提交，请核实原页面");
                return false;
            }
            boolean clicked = DeliveryAttempt.click(resumeMatchService, safetyGuard, "51job", selected,
                    this::shouldStop, () -> !submit.isDisabled() && submit.isVisible()
                            && submit.innerText().matches("(?s).*(申请|投递).*") && matchesCheckedJobs(selected),
                    submit::click, () -> checkBatchResult(selected));
            if (clicked) {
                for (var row : selected) resultList.add(row.getCompanyName() + " | " + row.getJobName());
            }
            if (safetyGuard.isTripped()) sendProgress(safetyGuard.getTrippedReason(), resultList.size(), null);
            return clicked && !safetyGuard.isTripped();
        } catch (RuntimeException problem) {
            log.warn("[51job] 批量操作中断：{}", problem.getClass().getSimpleName());
            pauseBatch("批量操作中断，不会重复提交，请核对平台记录");
            return false;
        }
    }

    private void checkBatchResult(List<JobMatchCandidateEntity> selected) {
        try {
            for (int i = 0; i < 10; i++) {
                Thread.sleep(200);
                if (detectDailyLimitToast51job()) {
                    reachedDailyLimit = true;
                    pauseBatch("平台提示投递上限，本批结果待核实，已保留额度");
                    return;
                }
            }
            PlaywrightUtil.sleep(3);
            if (!handleDeliverySuccessDialog(selected)) pauseBatch("未取得完整的本批回执，已保留额度，请在原平台核实");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            pauseBatch("提交检查中断，已保留额度，请核对平台记录");
        }
    }

    /**
     * 处理投递成功弹窗
     */
    private boolean handleDeliverySuccessDialog(List<JobMatchCandidateEntity> checkedBatch) {
        boolean complete = false;
        try {
            PlaywrightUtil.sleep(2);

            Locator successContent = page.locator("//div[@class='successContent']");
            if (successContent.count() > 0) {
                String text = successContent.textContent();
                if (text != null && text.contains("快来扫码下载")) {
                    log.info("检测到下载App弹窗，关闭中...");
                    // 关闭弹窗
                    Locator closeButton = page.locator("[class*='van-icon van-icon-cross van-popup__close-icon van-popup__close-icon--top-right']");
                    if (closeButton.count() > 0) {
                        closeButton.click();
                        log.info("成功关闭下载App弹窗");
                    }
                }
            }

            // 兼容提示弹框：投递成功N个，未投递M个（更稳健选择器）
            Locator elDialogBody = page.locator(".el-dialog__body:visible");
            if (elDialogBody.count() == 1) {
                String dialogText = elDialogBody.first().innerText();
                if (dialogText != null && dialogText.contains("投递成功")) {
                    Integer successNum = receiptCount(dialogText, "投递成功");
                    Integer failNum = receiptCount(dialogText, "未投递");
                    log.info("[51job] 投递结果：成功 {} 个，未投递 {} 个", successNum, failNum);
                    sendProgress(String.format("投递结果：成功 %s 个，未投递 %s 个", successNum == null ? "?" : successNum, failNum == null ? "?" : failNum), null, null);

                    // 仅有成功数量时不能猜测哪几个职位成功，更不能按整页前 N 个岗位回写。
                    var confirmed = confirmedJobIds(checkedBatch, successNum, failNum);
                    if (!confirmed.isEmpty()) {
                        for (var row : checkedBatch) {
                            if (!resumeMatchService.confirm51JobReceipt(row)) {
                                log.warn("[51job] 首次操作记录不一致，未替换岗位 {} 的材料", row.getId());
                                return false;
                            }
                        }
                        job51Service.markDeliveredBatch(confirmed);
                        complete = true;
                    } else {
                        log.warn("[51job] 无法逐岗核实批次回执，保留待核实记录");
                    }

                    // 优先点击“确定/关闭”按钮，其次点右上角关闭，再次退格键
                    try {
                        Locator okBtn = page.locator(".el-dialog__footer button:has-text('确定'), .el-message-box__btns button:has-text('确定')");
                        if (okBtn.count() > 0) {
                            okBtn.first().click();
                        } else {
                            // 1) 点击关闭图标的父按钮
                            Locator iconClose = page.locator("i.el-dialog__close.el-icon.el-icon-close");
                            boolean closed = false;
                            if (iconClose.count() > 0 && iconClose.first().isVisible()) {
                                try {
                                    // 有些站点图标本身不接收点击，点击其父按钮更稳定
                                    iconClose.first().evaluate("el => el.parentElement && el.parentElement.click()");
                                    closed = true;
                                } catch (Exception ignored) {}
                            }
                            // 2) 直接点击 header 关闭按钮（带 aria-label="Close"）
                            if (!closed) {
                                Locator headerBtn = page.locator("button.el-dialog__headerbtn, .el-dialog__header button.el-dialog__headerbtn, button[aria-label='Close']");
                                if (headerBtn.count() > 0 && headerBtn.first().isVisible()) {
                                    try {
                                        headerBtn.first().click(new Locator.ClickOptions().setForce(true).setTimeout(2000));
                                        closed = true;
                                    } catch (Exception ignored) {}
                                }
                            }
                            // 3) JS 兜底点击
                            if (!closed) {
                                try {
                                    page.evaluate("document.querySelector('button.el-dialog__headerbtn')?.click() || document.querySelector('button[aria-label=\\'Close\\']')?.click() ");
                                    closed = true;
                                } catch (Exception ignored) {}
                            }
                            // 4) 最终兜底：按 ESC
                            if (!closed) {
                                page.keyboard().press("Escape");
                            }
                        }
                        PlaywrightUtil.sleep(1);
                    } catch (Exception ignored) {}
                }
            }

            // 统一尝试关闭任何残留的弹框覆盖层
            closeAnyModalOverlays();
            // 弹窗处理后再次检测是否出现“日投递上限”提示
            try {
                if (detectDailyLimitToast51job()) {
                    reachedDailyLimit = true;
                    log.warn("处理成功弹窗后，检测到 51job 日投递上限提示，停止当前页");
                }
            } catch (Exception ignored) {}
        } catch (Exception e) {
            log.warn("批量回执核实中断：{}", e.getClass().getSimpleName());
            return false;
        }
        return complete;
    }

    /**
     * 处理单独投递申请弹窗
     */
    private void handleSeparateDeliveryDialog() {
        try {
            Locator dialogContent = page.locator("//div[@class='el-dialog__body']/span");
            if (dialogContent.count() > 0) {
                String text = dialogContent.textContent();
                if (text != null && text.contains("需要到企业招聘平台单独申请")) {
                    log.info("检测到单独投递申请弹窗，关闭中...");
                    // 关闭弹窗
                    Locator closeButton = page.locator("#app > div > div.post > div > div > div.j_result > div > div:nth-child(2) > div > div:nth-child(2) > div:nth-child(2) > div > div.el-dialog__header > button > i");
                    if (closeButton.count() > 0) {
                        closeButton.click();
                        log.info("成功关闭单独投递申请弹窗");
                    }
                }
            }
        } catch (Exception e) {
            log.debug("未找到单独投递申请弹窗或处理失败: {}", e.getMessage());
        }
    }

    /**
     * 跳转到指定页码
     */
    private boolean jumpToPage(int pageNum) {
        for (int retry = 0; retry < 3; retry++) {
            try {
                if (shouldStop()) {
                    return false;
                }

                // 跳页前先尝试关闭可能遮挡操作的弹框
                closeAnyModalOverlays();

                // 优先点击 ElementUI 下一页按钮（兼容无 #jump_page 输入框的页脚布局）
                Locator nextBtn = page.locator("button.btn-next, .el-pagination .btn-next");
                if (nextBtn.count() > 0) {
                    String dis = null;
                    try { dis = nextBtn.first().getAttribute("disabled"); } catch (Exception ignored) {}
                    if (dis != null && !"false".equalsIgnoreCase(dis)) {
                        log.info("[51job] 下一页按钮已禁用，已到达最后一页");
                        return false;
                    }
                    if (nextBtn.first().isVisible()) {
                        com.getjobs.worker.common.HumanBehaviorPacer.smoothScrollIntoView(page, nextBtn.first(), this::shouldStop);
                        nextBtn.first().click();
                        page.evaluate("window.scrollTo({top: 0, behavior: 'smooth'})");
                        PlaywrightUtil.sleep(2);
                        log.info("[51job] 通过下一页按钮跳转到第{}页", pageNum);
                        return true;
                    }
                }

                Locator pageInput = page.locator("#jump_page");
                if (pageInput.count() == 0) {
                    log.info("[51job] 当前列表只有单页或无更多分页控件，结束翻页");
                    return false;
                }

                PlaywrightUtil.sleep(1);
                pageInput.click();
                pageInput.fill("");
                pageInput.fill(String.valueOf(pageNum));

                // 点击跳转按钮
                Locator jumpButton = page.locator("#app > div > div.post > div > div > div.j_result > div > div:nth-child(2) > div > div.bottom-page > div > div > span.jumpPage");
                if (jumpButton.count() > 0) {
                    jumpButton.click();
                }

                // 滚动到页面顶部
                page.evaluate("window.scrollTo(0, 0)");
                PlaywrightUtil.sleep(2);

                log.info("成功跳转到第{}页", pageNum);
                return true;
            } catch (Exception e) {
                log.warn("跳转到第{}页失败，重试第{}次: {}", pageNum, retry + 1, e.getMessage());
                PlaywrightUtil.sleep(1);

                // 检查是否出现异常，如果出现则刷新页面
                if (checkAccessVerification()) {
                    return false;
                }
                page.reload();
                PlaywrightUtil.sleep(2);
            }
        }
        return false;
    }

    /**
     * 统一关闭可能出现的弹框覆盖层（ElementUI/VanPopup 等）。
     */
    private void closeAnyModalOverlays() {
        try {
            boolean closedOnce = false;
            for (int t = 0; t < 3; t++) {
                boolean closedThisRound = false;
                Locator headerClose = page.locator("button.el-dialog__headerbtn, button[aria-label='Close']");
                if (headerClose.count() > 0 && headerClose.first().isVisible()) {
                    try {
                        headerClose.first().click(new Locator.ClickOptions().setForce(true).setTimeout(2000));
                        closedThisRound = true;
                    } catch (Exception ignored) {}
                }
                // 直接点击关闭图标或其父按钮
                Locator iconClose = page.locator("i.el-dialog__close.el-icon.el-icon-close");
                if (iconClose.count() > 0 && iconClose.first().isVisible()) {
                    try {
                        iconClose.first().evaluate("el => el.parentElement && el.parentElement.click()");
                        closedThisRound = true;
                    } catch (Exception ignored) {}
                }
                Locator okBtn = page.locator(".el-dialog__footer button:has-text('确定'), .el-message-box__btns button:has-text('确定')");
                if (okBtn.count() > 0 && okBtn.first().isVisible()) {
                    okBtn.first().click();
                    closedThisRound = true;
                }
                // JS 一次性点击所有可能的关闭按钮，作为强兜底
                if (!closedThisRound) {
                    try {
                        page.evaluate("document.querySelectorAll('button.el-dialog__headerbtn, button[aria-label=\\'Close\\']').forEach(b=>b.click())");
                    } catch (Exception ignored) {}
                }
                Locator popupClose = page.locator(".van-popup__close-icon, .van-icon-cross");
                if (popupClose.count() > 0 && popupClose.first().isVisible()) {
                    popupClose.first().click();
                    closedThisRound = true;
                }
                if (!closedThisRound) break;
                closedOnce = true;
                PlaywrightUtil.sleep(1);
            }
            if (closedOnce) {
                // 等待弹层移除
                try { page.waitForSelector(".el-dialog__wrapper, .van-popup", new Page.WaitForSelectorOptions().setState(WaitForSelectorState.DETACHED).setTimeout(2000)); } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            log.debug("关闭弹框覆盖层失败: {}", e.getMessage());
        }
    }

    /**
     * 检查是否需要登录
     */
    private boolean checkNeedLogin() {
        try {
            Locator loginElement = page.locator("//a[contains(@class, 'uname')]");
            if (loginElement.count() > 0) {
                String text = loginElement.textContent();
                return text != null && text.contains("登录");
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 检测 51job 页面是否出现“日投递上限”提示的浮框（短暂存在，需及时检查）。
     */
    private boolean detectDailyLimitToast51job() {
        try {
            String[] kws = new String[]{
                    "今日投递太多", "您今日投递太多", "休息一下明天再来", "达到上限", "次数过多"
            };
            for (String kw : kws) {
                Locator textToast = page.locator("text=" + kw);
                if (textToast.count() > 0 && textToast.first().isVisible()) {
                    return true;
                }
            }
            Locator msg = page.locator(".el-message, .el-message--info, .toast, .message, div[role='alert'], .el-notification__content");
            if (msg.count() > 0) {
                java.util.List<String> texts = new java.util.ArrayList<>();
                try { texts = msg.allInnerTexts(); } catch (Exception ignored) {}
                for (String t : texts) {
                    if (t == null) continue;
                    String tt = t.replace('\n', ' ').trim();
                    for (String kw : kws) {
                        if (tt.contains(kw)) return true;
                    }
                }
            }
            Object foundObj = page.evaluate("() => { const kws = ['今日投递太多','您今日投递太多','休息一下明天再来','达到上限','次数过多']; const bodyText = document.body ? (document.body.innerText || '') : ''; return kws.some(k=>bodyText.includes(k)); }");
            if (foundObj instanceof Boolean) {
                return (Boolean) foundObj;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 检查是否出现访问验证
     */
    private boolean checkAccessVerification() {
        try {
            Locator wafTitle = page.locator("//p[@class='waf-nc-title']");
            Locator wafScript = page.locator("script[name^='aliyunwaf_']");
            Locator verifyText = page.locator("text=访问验证, text=请按住滑块");
            if ((wafTitle.count() > 0 && wafTitle.first().isVisible()) || wafScript.count() > 0 || verifyText.count() > 0) {
                log.error("出现访问验证，需要手动处理");
                return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 检测 51job 页面是否显示“无职位/没有符合条件的职位”等提示。
     */
    private boolean detectNoJobs51job() {
        try {
            String[] kws = new String[]{
                    "暂无职位", "没有符合条件的职位", "暂无符合条件职位", "暂无符合职位", "暂无相关职位"
            };
            for (String kw : kws) {
                Locator t = page.locator("text=" + kw);
                if (t.count() > 0 && t.first().isVisible()) {
                    return true;
                }
            }
            // 常见空态容器（若存在则进一步通过文本确认）
            Locator empty = page.locator(".el-empty, .empty, .no-result, .no_res");
            if (empty.count() > 0) {
                java.util.List<String> texts = new java.util.ArrayList<>();
                try { texts = empty.allInnerTexts(); } catch (Exception ignored) {}
                for (String t : texts) {
                    if (t == null) continue;
                    String tt = t.replace('\n', ' ').trim();
                    for (String kw : kws) {
                        if (tt.contains(kw)) return true;
                    }
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 构建搜索URL
     */
    private String buildSearchUrl(String keyword) {
        StringBuilder url = new StringBuilder(BASE_URL);
        url.append(JobUtils.appendListParam("jobArea", config.getJobArea()));
        url.append(JobUtils.appendListParam("salary", config.getSalary()));
        String encoded = java.net.URLEncoder.encode(keyword == null ? "" : keyword.trim(),
                java.nio.charset.StandardCharsets.UTF_8);
        url.append("&keyword=").append(encoded);
        return url.toString();
    }


    /**
     * 格式化时长
     */
    private String formatDuration(long millis) {
        long seconds = millis / 1000;
        long minutes = seconds / 60;
        long hours = minutes / 60;

        if (hours > 0) {
            return String.format("%d小时%d分钟", hours, minutes % 60);
        } else if (minutes > 0) {
            return String.format("%d分钟%d秒", minutes, seconds % 60);
        } else {
            return String.format("%d秒", seconds);
        }
    }

    /**
     * 发送进度消息
     */
    private void sendProgress(String message, Integer current, Integer total) {
        if (progressCallback != null) {
            progressCallback.accept(message, current, total);
        }
    }

    /**
     * 检查是否应该停止
     */
    private boolean shouldStop() {
        return shouldStopCallback != null && shouldStopCallback.get();
    }

    static Integer receiptCount(String text, String label) {
        var match = java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(label)
                + "[\\s:：]*([0-9]{1,3})(?![0-9]|\\s*[./．／,，]\\s*[0-9])").matcher(text);
        if (!match.find()) return null;
        int count = Integer.parseInt(match.group(1));
        return match.find() ? null : count;
    }

    static List<Long> confirmedJobIds(List<JobMatchCandidateEntity> checked,
                                      Integer success, Integer failed) {
        if (success == null || success != checked.size() || !Integer.valueOf(0).equals(failed)) return List.of();
        var result = new java.util.LinkedHashSet<Long>();
        for (var row : checked) {
            if (row == null || !"51job".equals(row.getPlatform())) return List.of();
            String key = row.getPostingKey();
            if (key == null || !key.matches("id:[1-9][0-9]{0,17}")) return List.of();
            result.add(Long.valueOf(key.substring(3)));
        }
        return result.size() == checked.size() ? List.copyOf(result) : List.of();
    }

    @Override public String pauseReason() { return safetyGuard.getTrippedReason(); }
}
