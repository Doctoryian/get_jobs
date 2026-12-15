package com.getjobs.worker.zhilian;

import com.getjobs.application.entity.ZhilianJobDataEntity;
import com.getjobs.application.service.DeliverySelection;
import com.getjobs.application.service.ZhilianService;
import com.getjobs.worker.utils.Job;
import com.getjobs.worker.utils.JobUtils;
import com.getjobs.worker.utils.PlaywrightUtil;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.WaitUntilState;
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
 * 智联招聘自动投递 - Playwright版本
 */
@Slf4j
@Component
@Scope("prototype")
@RequiredArgsConstructor
public class ZhiLian {

    @Setter
    private Page page;

    @Setter
    private ZhilianConfig config;

    @Setter
    private ProgressCallback progressCallback;

    @Setter
    private Supplier<Boolean> shouldStopCallback;

    private final List<Job> resultList = new ArrayList<>();
    private boolean isLimit = false;
    private int maxPage = 500;

    private static final String HOME_URL = "https://www.zhaopin.com/sou/";
    private static final String SOU_DIRECT_URL = "https://sou.zhaopin.com/";
    private static final String CARD_SELECTOR = "div.joblist-box__item, [class*='joblist-box__item'], div.positionlist__item";

    private final ZhilianService zhilianService;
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

    private static class PageJob {
        int index;
        String jobId;
        String jobTitle;
        String companyName;
        String jobLink;
        String salary;
        String location;
        String jdSummary;

        PageJob(int index, String jobId, String jobTitle, String companyName,
                String jobLink, String salary, String location, String jdSummary) {
            this.index = index;
            this.jobId = jobId;
            this.jobTitle = jobTitle;
            this.companyName = companyName;
            this.jobLink = jobLink;
            this.salary = salary;
            this.location = location;
            this.jdSummary = jdSummary;
        }
    }

    /**
     * 进度回调接口
     */
    @FunctionalInterface
    public interface ProgressCallback {
        void accept(String message, Integer current, Integer total);
    }

    private static String normalizeZhilianUrl(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String t = raw.trim();
        if (t.startsWith("//")) return "https:" + t;
        if (t.startsWith("/")) return "https://www.zhaopin.com" + t;
        return t;
    }

    private int scanCapPerKeyword() {
        return (scanMaxJobsPerKeyword != null && scanMaxJobsPerKeyword > 0) ? scanMaxJobsPerKeyword : 20;
    }

    private com.getjobs.application.entity.JobMatchCandidateEntity recordZhilianCandidate(
            String company, String title, String salary, String location, String jobUrl, String jdSummary,
            int score, String decision, String evidence, String risk, boolean delivered,
            String resumeVersionId, String resumeLabel
    ) {
        if (resumeMatchService == null) return null;
        com.getjobs.application.entity.JobMatchCandidateEntity c = new com.getjobs.application.entity.JobMatchCandidateEntity();
        c.setPlatform("zhilian");
        c.setKeyword(currentKeyword);
        c.setCompanyName(company != null ? company : "");
        c.setJobName(title != null ? title : "");
        c.setSalary(salary != null ? salary : "");
        c.setLocation(location != null ? location : "");
        c.setJobUrl(normalizeZhilianUrl(jobUrl));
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

    /**
     * 准备工作：加载配置、初始化数据
     */
    public void prepare() {
        log.info("智联招聘准备工作开始...");
        resultList.clear();
        isLimit = false;
        scanMatchedCount = 0;
        scannedInKeyword = 0;
        safetyGuard = resumeMatchService != null
                ? resumeMatchService.createSafetyGuard(maxPerRunOverride)
                : com.getjobs.worker.common.DeliverySafetyGuard.fromPreset("balanced", maxPerRunOverride);
        log.info("智联招聘准备工作完成");
    }

    /** 精准投递用户在候选池勾选的智联高分岗位。 */
    public int deliverCandidates(List<com.getjobs.application.entity.JobMatchCandidateEntity> candidates) {
        if (page == null || candidates == null || candidates.isEmpty()) return 0;
        this.safetyGuard = resumeMatchService != null
                ? resumeMatchService.createSafetyGuard(candidates.size())
                : com.getjobs.worker.common.DeliverySafetyGuard.fromPreset("balanced", candidates.size());
        int sent = 0;
        java.util.Set<String> rejectedRoles = bossService != null ? bossService.getBlackCompanyRoles() : java.util.Collections.emptySet();
        for (int idx = 0; idx < candidates.size(); idx++) {
            if (shouldStop() || safetyGuard.isTripped()) break;
            com.getjobs.application.entity.JobMatchCandidateEntity item = candidates.get(idx);
            if (!DeliverySelection.readyForItem(resumeMatchService, candidates, idx, "zhilian")) {
                sendProgress("岗位、门槛或材料已变化，暂停本批并请重新核对", idx + 1, candidates.size());
                break;
            }
            com.getjobs.worker.common.DeliverySafetyGuard.CheckResult guard =
                    safetyGuard.checkBeforeDelivery(item.getCompanyName(), item.getJobName(), rejectedRoles);
            if (guard.decision() == com.getjobs.worker.common.DeliverySafetyGuard.Decision.SKIP_COMPANY_ROLE_REJECTED) {
                log.info("[智联] {}", guard.reason());
                continue;
            }
            if (guard.shouldStopRun()) {
                log.warn("[智联] {}", guard.reason());
                sendProgress(guard.reason(), idx + 1, candidates.size());
                break;
            }
            Page detailPage = null;
            try {
                sendProgress(String.format("正在定向投递 (%d/%d)：%s · %s", idx + 1, candidates.size(), item.getCompanyName(), item.getJobName()), idx + 1, candidates.size());
                detailPage = page.context().newPage();
                detailPage.navigate(item.getJobUrl().trim(), new Page.NavigateOptions().setTimeout(30000));
                com.getjobs.worker.common.HumanBehaviorPacer.dwellOnJobCard(
                        detailPage, ".describtion__detail-content, .job-detail",
                        item.getJdSummary() != null ? item.getJdSummary().length() : 160,
                        safetyGuard.getPreset(), this::shouldStop);
                if (checkPageRiskAndTrip(detailPage)) {
                    break;
                }
                Locator applyBtn = detailPage.locator("button:has-text('申请职位'), button:has-text('立即投递'), a:has-text('申请职位'), .a-job-apply-button").first();
                if (applyBtn.count() > 0 && applyBtn.isVisible()) {
                    if (shouldStop() || safetyGuard.isTripped() || !resumeMatchService.isSelectionCurrent(item)
                            || !DeliverySelection.matchesTarget(item, detailPage.url()) || applyBtn.isDisabled() || shouldStop()) {
                        sendProgress("岗位或材料已变化、按钮不可用或任务已停止，未点击，暂停本批", idx + 1, candidates.size());
                        break;
                    }
                    applyBtn.click();
                    sent++;
                    if (!resumeMatchService.markCandidateAction(item)) {
                        sendProgress("已点击但未能记录，请在原平台核实，暂停本批", idx + 1, candidates.size());
                        break;
                    }
                    PlaywrightUtil.sleep(2);
                    safetyGuard.recordDeliverySuccess();
                    final int stepNum = idx + 1;
                    safetyGuard.humanPacedWaitAndMaybeBreak(this::shouldStop, m -> sendProgress(m, stepNum, candidates.size()));
                } else {
                    log.warn("[智联] 定向投递未找到申请职位按钮: {}", item.getJobUrl());
                }
            } catch (Exception e) {
                log.warn("[智联] 定向投递失败 ({} - {}): {}", item.getCompanyName(), item.getJobName(), e.getMessage());
                if (safetyGuard.recordErrorAndCheckBreaker("智联招聘", e.getMessage(), notificationService)) {
                    break;
                }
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
        log.info("智联招聘投递任务开始...");
        long startTime = System.currentTimeMillis();

        try {
            // 遍历所有关键词进行投递（每轮随机打乱关键词顺序，降低规律性）
            List<String> kws = com.getjobs.worker.common.HumanBehaviorPacer.shuffledCopy(config.getKeywords());
            for (int k = 0; k < kws.size(); k++) {
                String keyword = kws.get(k);
                if (shouldStop() || isLimit || safetyGuard.isTripped()) {
                    sendProgress(safetyGuard.isTripped() ? "风控安全护栏已暂停，请人工检查" : "用户取消投递或已达上限", null, null);
                    break;
                }

                String baseUrl = buildBaseUrl(1);
                this.currentKeyword = keyword;
                this.scannedInKeyword = 0;
                deliverByKeyword(keyword, baseUrl);
                if (k < kws.size() - 1 && !shouldStop() && !isLimit && !safetyGuard.isTripped()) {
                    safetyGuard.keywordSwitchCooldown(this::shouldStop);
                }
            }

            long duration = System.currentTimeMillis() - startTime;
            String message = scanOnlyMode
                    ? String.format("智联招聘抓岗打分完成，共发现%d个达标岗位，用时%s", scanMatchedCount, formatDuration(duration))
                    : String.format("智联招聘投递完成，共投递%d个岗位，用时%s", resultList.size(), formatDuration(duration));
            log.info(message);
            sendProgress(message, null, null);

            if (!resultList.isEmpty()) {
                log.info("新投递公司如下:");
                resultList.forEach(job -> log.info(job.toString()));
            } else {
                log.info("未投递新的岗位...");
            }

        } catch (Exception e) {
            log.error("智联招聘投递过程出现异常", e);
            sendProgress("投递出现异常: " + e.getMessage(), null, null);
        }

        return scanOnlyMode ? scanMatchedCount : resultList.size();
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
            String anomaly = com.getjobs.worker.common.DeliverySafetyGuard.detectPageRiskAnomaly("智联招聘", url, title, snippet);
            if (anomaly != null) {
                sendProgress("[风控护航] " + anomaly, null, null);
                if (accountRiskService != null) {
                    accountRiskService.raiseHumanTakeoverAlert("智联招聘", anomaly);
                }
                safetyGuard.tripForHumanTakeover("智联招聘", anomaly, accountRiskService != null ? null : notificationService);
                return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    /**
     * 按关键词投递
     */
    private void deliverByKeyword(String keyword, String baseUrl) {
        if (isLimit || safetyGuard.isTripped()) {
            return;
        }

        try {
            log.info("开始投递关键词: {}", keyword);
            sendProgress("正在搜索关键词: " + keyword, null, null);

            // 直接携带 kw 关键词 URL 导航（使用 DOMCONTENTLOADED 防止广告脚本拖满 30s 超时）
            String directUrl = buildKeywordSearchUrl(keyword, 1);
            boolean cardsReady = navigateAndWaitZhilianCards(directUrl);
            if (checkPageRiskAndTrip(page)) {
                return;
            }
            if (!cardsReady) {
                // 回退到旧路径并携带 kw 参数再试一次
                String fallbackUrl = buildFallbackKeywordUrl(keyword, 1);
                cardsReady = navigateAndWaitZhilianCards(fallbackUrl);
                if (checkPageRiskAndTrip(page)) {
                    return;
                }
            }
            if (!cardsReady) {
                // 最终回退：在当前搜索框输入并回车/点搜索按钮
                try {
                    Locator keywordInput = findKeywordInput();
                    if (keywordInput != null && keywordInput.count() > 0) {
                        keywordInput.fill("");
                        keywordInput.fill(keyword);
                        Locator searchBtn = page.locator("button:has-text('搜索'), .search-box__btn, [class*='search-btn']").first();
                        if (searchBtn.count() > 0 && searchBtn.isVisible()) {
                            searchBtn.click();
                        } else {
                            keywordInput.press("Enter");
                        }
                        PlaywrightUtil.sleep(2);
                        page.waitForSelector(CARD_SELECTOR, new Page.WaitForSelectorOptions().setTimeout(10_000));
                        cardsReady = true;
                    }
                } catch (Exception ignored) {}
            }
            if (!cardsReady) {
                log.warn("等待智联岗位列表超时（url={}），跳过当前关键词: {}", page.url(), keyword);
                return;
            }

            // 遍历所有页面：仅以“下一页”按钮禁用状态为主，最多50页
            int pageNum = 1;
            while (pageNum <= 50) {
                if (shouldStop() || isLimit || safetyGuard.isTripped()) {
                    sendProgress(safetyGuard.isTripped() ? "风控安全护栏已暂停，请人工检查" : "用户取消投递或已达上限", null, null);
                    return;
                }

                log.info("开始投递【{}】关键词，第【{}】页...", keyword, pageNum);
                sendProgress(String.format("正在投递第%d页", pageNum), pageNum, 50);

                // 等待岗位列表出现（多选择器兼容）
                try {
                    page.waitForSelector(CARD_SELECTOR,
                        new Page.WaitForSelectorOptions().setTimeout(10_000));
                } catch (Exception e) {
                    log.warn("等待岗位列表失败，刷新页面重试");
                    try {
                        page.reload(new Page.ReloadOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED).setTimeout(15_000));
                    } catch (Exception ignored) {}
                    PlaywrightUtil.sleep(1);
                }

                // 投递当前页面
                if (!deliverCurrentPage(keyword) || safetyGuard.isTripped()) {
                    break;
                }
                if (scanOnlyMode && scannedInKeyword >= scanCapPerKeyword()) {
                    sendProgress(String.format("【%s】已达抓岗上限(%d)，切换下一关键词", keyword, scanCapPerKeyword()), null, null);
                    break;
                }

                safetyGuard.pageTurnCooldown(this::shouldStop);
                if (checkPageRiskAndTrip(page)) {
                    break;
                }

                // 判断是否还有下一页
                if (isNextDisabled()) {
                    log.info("下一页按钮不可点击，结束翻页");
                    break;
                }

                // 点击下一页（兼容新版翻页按钮）
                Locator nextBtn = page.locator("a.soupager__btn:has-text(\"下一页\"), button:has-text(\"下一页\"), button.btn-next");
                if (nextBtn.count() > 0) {
                    com.getjobs.worker.common.HumanBehaviorPacer.smoothScrollIntoView(page, nextBtn.first(), this::shouldStop);
                    nextBtn.first().click();
                    PlaywrightUtil.sleep(2);
                    pageNum++;
                } else {
                    log.info("未找到下一页按钮，结束翻页");
                    break;
                }
            }

            log.info("关键词【{}】投递完成", keyword);
        } catch (Exception e) {
            log.error("投递关键词【{}】时出现异常", keyword, e);
        }
    }

    /**
     * 投递当前页面的所有职位
     * @return 是否继续投递下一页
     */
    private boolean deliverCurrentPage(String keyword) {
        try {
            page.waitForSelector(CARD_SELECTOR,
                    new Page.WaitForSelectorOptions().setTimeout(12_000));

            if (checkIsLimit()) {
                sendProgress("用户取消投递或已达上限", null, null);
                return false;
            }

            Locator cards = page.locator(CARD_SELECTOR);
            int count = cards.count();
            log.info("检测到当前页岗位数量: {}", count);

            List<PageJob> jobs = new ArrayList<>();
            // 统一采集当前页岗位后再保存（不在循环中逐个入库）
            List<ZhilianJobDataEntity> toInsert = new ArrayList<>();

            for (int i = 0; i < count; i++) {
                if (shouldStop()) {
                    sendProgress("用户取消投递或已达上限", null, null);
                    return false;
                }

                Locator card = cards.nth(i);
                String jobTitle = safeGetText(card, "a.jobinfo__name, a.job-name, .jobname__title, a[href*='jobdetail']");
                String jobLink = null;
                try {
                    Locator linkLoc = card.locator("a.jobinfo__name, a.job-name, a[href*='jobdetail']").first();
                    if (linkLoc.count() > 0) jobLink = linkLoc.getAttribute("href");
                } catch (Exception ignored) {}
                String salary = safeGetText(card, "p.jobinfo__salary, .job-salary, [class*='salary']");
                String location = safeGetText(card, "div.jobinfo__other-info div.jobinfo__other-info-item > span, .job-area");
                String experience = safeGetText(card, "div.jobinfo__other-info-item:nth-child(2)");
                String degree = safeGetText(card, "div.jobinfo__other-info-item:nth-child(3)");
                String companyName = safeGetText(card, "div.companyinfo__name, a.companyinfo__name, .company-name, [class*='companyinfo__name']");

                String jobId = extractJobIdFromLink(jobLink);

                try {
                    String jid = jobId == null ? "" : jobId.trim();
                    String jtitle = jobTitle == null ? "" : jobTitle.trim();
                    if (jid.isEmpty() || jtitle.isEmpty()) {
                        log.info("岗位缺少jobId或jobTitle，跳过采集：title={}，company={}", jtitle, companyName);
                    } else {
                        boolean exists = false;
                        try { exists = zhilianService.existsByJobId(jid); } catch (Exception checkEx) {
                            log.warn("查询jobId是否已存在失败: {}", checkEx.getMessage());
                        }
                        if (exists) {
                            log.info("jobId已存在，跳过采集：jobId={}，title={}", jid, jtitle);
                        } else {
                            ZhilianJobDataEntity entity = new ZhilianJobDataEntity();
                            entity.setJobId(jid);
                            entity.setJobTitle(jtitle);
                            entity.setJobLink(jobLink);
                            entity.setSalary(salary);
                            entity.setLocation(location);
                            entity.setExperience(experience);
                            entity.setDegree(degree);
                            entity.setCompanyName(companyName);
                            entity.setDeliveryStatus("未投递");
                            toInsert.add(entity);
                        }
                    }
                } catch (Exception ex) {
                    log.warn("采集岗位数据失败: {}", ex.getMessage());
                }

                StringBuilder meta = new StringBuilder();
                if (salary != null && !salary.isBlank()) meta.append("薪资：").append(salary.trim()).append("；");
                if (location != null && !location.isBlank()) meta.append("城市：").append(location.trim()).append("；");
                if (experience != null && !experience.isBlank()) meta.append("经验：").append(experience.trim()).append("；");
                if (degree != null && !degree.isBlank()) meta.append("学历：").append(degree.trim()).append("；");
                try {
                    String tags = safeGetText(card, "div.jobinfo__tag, div.companyinfo__tag");
                    if (tags != null && !tags.isBlank()) meta.append("标签：").append(tags.replaceAll("\\s+", " ").trim());
                } catch (Exception ignored) {}
                String jdSummary = meta.length() > 0 ? meta.toString() : null;

                jobs.add(new PageJob(i, jobId, jobTitle, companyName, jobLink, salary, location, jdSummary));
            }

            // 统一保存采集到的一整页岗位
            if (!toInsert.isEmpty()) {
                for (ZhilianJobDataEntity entity : toInsert) {
                    try {
                        zhilianService.insertJob(entity);
                        log.info("已保存岗位数据：jobId={}，title={}，company={}", entity.getJobId(), entity.getJobTitle(), entity.getCompanyName());
                    } catch (Exception ex) {
                        log.warn("保存岗位数据失败: {}", ex.getMessage());
                    }
                }
            }

            // 在分页循环外层注册子窗口关闭监听器，避免 click 后立即 offPage 导致弹窗泄漏，并去除错误的 sleep(200) 秒休眠
            java.util.function.Consumer<Page> closer = (Page newPage) -> {
                try {
                    if (newPage.opener() == page) {
                        try {
                            newPage.waitForLoadState(com.microsoft.playwright.options.LoadState.DOMCONTENTLOADED,
                                    new Page.WaitForLoadStateOptions().setTimeout(5000));
                        } catch (Exception ignored) {}
                        try { newPage.close(); } catch (Exception ignored) {}
                    }
                } catch (Exception ignored) {}
            };
            page.context().onPage(closer);
            try {
                java.util.Set<String> blackCompanies = bossService != null ? bossService.getBlackCompanies() : java.util.Collections.emptySet();
                java.util.Set<String> blackJobs = bossService != null ? bossService.getBlackJobs() : java.util.Collections.emptySet();
                java.util.Set<String> rejectedRoles = bossService != null ? bossService.getBlackCompanyRoles() : java.util.Collections.emptySet();
                for (PageJob pj : jobs) {
                    if (shouldStop()) {
                        sendProgress("用户取消投递或已达上限", null, null);
                        return false;
                    }
                    if (scanOnlyMode && scannedInKeyword >= scanCapPerKeyword()) {
                        sendProgress(String.format("【%s】已达抓岗上限(%d)，切换下一关键词", keyword, scanCapPerKeyword()), null, null);
                        return false;
                    }
                    scannedInKeyword++;

                    String outsourcingReason = com.getjobs.worker.common.JobRelevanceFilter.findOutsourcingReason(
                            pj.companyName, pj.jobTitle, pj.jdSummary);
                    if (outsourcingReason != null) {
                        log.info("[智联] 被过滤：{} | 公司：{} | 岗位：{}", outsourcingReason, pj.companyName, pj.jobTitle);
                        recordZhilianCandidate(pj.companyName, pj.jobTitle, pj.salary, pj.location, pj.jobLink, pj.jdSummary, 0, "SKIP_OUTSOURCING", "", outsourcingReason, false, null, null);
                        continue;
                    }
                    String blacklistReason = com.getjobs.worker.common.JobRelevanceFilter.findBlacklistReason(
                            pj.companyName, pj.jobTitle, null, blackCompanies, blackJobs, null);
                    if (blacklistReason != null) {
                        log.info("[智联] 被过滤：{} | 公司：{} | 岗位：{}", blacklistReason, pj.companyName, pj.jobTitle);
                        recordZhilianCandidate(pj.companyName, pj.jobTitle, pj.salary, pj.location, pj.jobLink, pj.jdSummary, 0, "SKIP_BLACKLIST", "", blacklistReason, false, null, null);
                        continue;
                    }
                    if (resumeMatchService != null) {
                        String dupPlatform = resumeMatchService.findDeliveredPlatformCrossPlatform("zhilian", pj.companyName, pj.jobTitle);
                        if (dupPlatform != null) {
                            String dupReason = "已在 " + dupPlatform + " 投递过同公司同类岗位，跨平台去重跳过";
                            log.info("[智联] 跨平台去重跳过 | 公司：{} | 岗位：{}", pj.companyName, pj.jobTitle);
                            recordZhilianCandidate(pj.companyName, pj.jobTitle, pj.salary, pj.location, pj.jobLink, pj.jdSummary, 0, "SKIP_DUPLICATE", "", dupReason, false, null, null);
                            continue;
                        }
                    }
                    com.getjobs.worker.common.DeliverySafetyGuard.CheckResult guard =
                            safetyGuard.checkBeforeDelivery(pj.companyName, pj.jobTitle, rejectedRoles);
                    if (guard.decision() == com.getjobs.worker.common.DeliverySafetyGuard.Decision.SKIP_COMPANY_ROLE_REJECTED) {
                        log.info("[智联] {}", guard.reason());
                        continue;
                    }
                    if (!scanOnlyMode && guard.shouldStopRun()) {
                        log.warn("[智联] {}", guard.reason());
                        sendProgress(guard.reason(), resultList.size(), null);
                        isLimit = true;
                        return false;
                    }
                    int minScore = resumeMatchService != null ? resumeMatchService.getMinScore() : com.getjobs.worker.common.JobRelevanceFilter.DEFAULT_MIN_SCORE;
                    com.getjobs.application.service.ResumeMatchService.SelectedResume sel = resumeMatchService != null
                            ? resumeMatchService.selectBestResumeForJob(pj.jobTitle, pj.jdSummary, currentKeyword)
                            : null;
                    String resumeText = sel != null ? sel.text() : null;
                    String routedVerId = sel != null ? sel.versionId() : null;
                    String routedLabel = sel != null ? sel.label() : null;
                    com.getjobs.worker.common.JobRelevanceFilter.ScoreResult aiScore =
                            com.getjobs.worker.common.JobRelevanceFilter.evaluateAiScore(
                                    aiService, resumeText, pj.companyName, pj.jobTitle, pj.salary, pj.jdSummary, currentKeyword, minScore);
                    if (!aiScore.matched()) {
                        log.info("[智联] 未达标或未判定（{}，门槛{}），跳过 | 公司：{} | 岗位：{} | 原因：{}", aiScore.decision(), minScore, pj.companyName, pj.jobTitle, aiScore.riskReason());
                        recordZhilianCandidate(pj.companyName, pj.jobTitle, pj.salary, pj.location, pj.jobLink, pj.jdSummary, aiScore.score(), aiScore.decision(), aiScore.matchedEvidence(), aiScore.riskReason(), false, routedVerId, routedLabel);
                        continue;
                    }
                    // 修复 Bug：点击成功前先记录 delivered=false，防止点击失败误标已投递
                    var candidate = recordZhilianCandidate(pj.companyName, pj.jobTitle, pj.salary, pj.location, pj.jobLink, pj.jdSummary, aiScore.score(), "MATCH", aiScore.matchedEvidence(), aiScore.riskReason(), false, routedVerId, routedLabel);
                    if (scanOnlyMode) {
                        scanMatchedCount++;
                        sendProgress(String.format("[智联] 抓岗达标(%d分)：%s · %s", aiScore.score(), pj.companyName, pj.jobTitle), scanMatchedCount, null);
                        safetyGuard.paceCardBrowse(page, null, pj.jdSummary != null ? pj.jdSummary.length() : 0, this::shouldStop, m -> sendProgress(m, null, null));
                        continue;
                    }

                    Locator card = page.locator(CARD_SELECTOR).nth(pj.index);
                    com.getjobs.worker.common.HumanBehaviorPacer.smoothScrollIntoView(page, card, this::shouldStop);
                    safetyGuard.paceCardBrowse(page, null, pj.jdSummary != null ? pj.jdSummary.length() : 0, this::shouldStop, m -> sendProgress(m, null, null));
                    Locator applyBtn = card.locator("button.collect-and-apply__btn, button:has-text('申请职位'), button:has-text('立即投递')").first();
                    if (applyBtn.count() == 0) {
                        log.info("岗位【{}】未找到立即投递按钮，跳过", pj.jobTitle);
                        continue;
                    }
                    try {
                        applyBtn.click(); /* 点击投递按钮（关键定位注释：delivery-click-line）*/
                        try {
                            if (pj.jobId != null && !pj.jobId.isEmpty()) {
                                zhilianService.markDeliveredByJobId(pj.jobId);
                                log.info("已标记投递：jobId={}，title={}，company={}", pj.jobId, pj.jobTitle, pj.companyName);
                            } else {
                                log.warn("缺少精确岗位 ID，不按同公司同名批量更新历史记录");
                            }
                        } catch (Exception ex) {
                            log.warn("更新投递状态失败: {}", ex.getMessage());
                        }
                        if (resumeMatchService != null) {
                            resumeMatchService.markCandidateAction(candidate);
                        }
                        Job delivered = new Job();
                        delivered.setJobName(pj.jobTitle != null ? pj.jobTitle : "");
                        delivered.setCompanyName(pj.companyName != null ? pj.companyName : "");
                        resultList.add(delivered);
                        safetyGuard.recordDeliverySuccess();
                        sendProgress("已点击申请，结果待核实：" + (pj.jobTitle != null ? pj.jobTitle : ""), resultList.size(), null);
                        safetyGuard.humanPacedWaitAndMaybeBreak(this::shouldStop, m -> sendProgress(m, null, null));
                    } catch (Exception clickEx) {
                        log.warn("投递失败，继续下一个岗位: {}", clickEx.getMessage());
                        if (safetyGuard.recordErrorAndCheckBreaker("智联招聘", clickEx.getMessage(), notificationService)) {
                            sendProgress(safetyGuard.getTrippedReason(), resultList.size(), null);
                            isLimit = true;
                            return false;
                        }
                    }

                    if (checkIsLimit()) {
                        sendProgress("用户取消投递或已达上限", null, null);
                        return false;
                    }
                }
            } finally {
                try { page.context().offPage(closer); } catch (Exception ignored) {}
            }

            return true;
        } catch (Exception e) {
            log.error("投递当前页面失败 ({})", e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * 处理投递弹窗
     */
    private void handleDeliveryDialog() {
        try {
            // 获取所有页面
            List<Page> pages = page.context().pages();
            if (pages.size() < 2) {
                log.warn("未检测到投递弹窗页面");
                return;
            }

            // 切换到最新打开的页面（投递弹窗）
            Page dialogPage = pages.get(pages.size() - 1);

            try {
                // 检查投递结果（CSS选择器）
                Locator deliverResult = dialogPage.locator("div.deliver-dialog");
                if (deliverResult.count() > 0) {
                    String text = deliverResult.textContent();
                    if (text != null && text.contains("申请成功")) {
                        log.info("岗位申请成功！");
                    }
                }
            } catch (Exception e) {
                log.debug("读取投递结果失败: {}", e.getMessage());
            }

            // 关闭弹窗
            try {
                Locator closeButton = dialogPage.locator("img[title='close-icon']");
                if (closeButton.count() > 0) {
                    closeButton.click();
                    PlaywrightUtil.sleep(1);
                }
            } catch (Exception e) {
                log.debug("关闭投递弹窗失败: {}", e.getMessage());
                if (checkIsLimit()) {
                    return;
                }
            }

            // 投递相似职位
            deliverSimilarJobs(dialogPage);

            // 关闭弹窗页面
            try {
                dialogPage.close();
            } catch (Exception e) {
                log.debug("关闭弹窗页面失败: {}", e.getMessage());
            }

        } catch (Exception e) {
            log.error("处理投递弹窗失败", e);
        }
    }

    /**
     * 投递相似职位
     */
    private void deliverSimilarJobs(Page dialogPage) {
        try {
            // 全选相似职位
            Locator selectAllCheckbox = dialogPage.locator("div.applied-select-all input");
            if (selectAllCheckbox.count() > 0 && !selectAllCheckbox.isChecked()) {
                selectAllCheckbox.click();
                PlaywrightUtil.sleep(1);
            }

            // 获取相似职位列表
            Locator jobs = dialogPage.locator("div.recommend-job");
            int jobCount = jobs.count();

            if (jobCount == 0) {
                log.info("没有匹配到相似职位");
                return;
            }

            // 记录相似职位信息
            for (int i = 0; i < jobCount; i++) {
                try {
                    Locator jobElement = jobs.nth(i);
                    String jobName = safeGetText(jobElement, ".recommend-job__position");
                    String salary = safeGetText(jobElement, "span.recommend-job__demand__salary");
                    String years = safeGetText(jobElement, "span.recommend-job__demand__experience").replace("\n", " ");
                    String education = safeGetText(jobElement, "span.recommend-job__demand__educational").replace("\n", " ");
                    String companyName = safeGetText(jobElement, ".recommend-job__cname");
                    String companyTag = safeGetText(jobElement, ".recommend-job__demand__cinfo").replace("\n", " ");

                    Job job = new Job();
                    job.setJobName(jobName);
                    job.setSalary(salary);
                    job.setCompanyTag(companyTag);
                    job.setCompanyName(companyName);
                    job.setJobInfo(years + "·" + education);

                    log.info("投递【{}】公司【{}】岗位，薪资【{}】，要求【{}·{}】，规模【{}】",
                        companyName, jobName, salary, years, education, companyTag);
                    resultList.add(job);
                } catch (Exception e) {
                    log.debug("记录相似职位信息失败: {}", e.getMessage());
                }
            }

            // 点击投递按钮
            Locator postButton = dialogPage.locator("div.applied-select-all button");
            if (postButton.count() > 0) {
                postButton.click();
                PlaywrightUtil.sleep(2);
                log.info("相似职位投递成功！");
            }

        } catch (Exception e) {
            log.error("投递相似职位异常: {}", e.getMessage());
        }
    }

    /**
     * 检查是否达到投递上限
     */
    private boolean checkIsLimit() {
        try {
            PlaywrightUtil.sleep(1);
            Locator result = page.locator("//div[@class='a-job-apply-workflow']");
            if (result.count() > 0) {
                String text = result.textContent();
                if (text != null && text.contains("达到上限")) {
                    log.info("今日投递已达上限！");
                    isLimit = true;
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 设置最大页数（已废弃：使用“下一页不可点击”+最多50页）
     */
    private void setMaxPages() {
        // 保留方法避免旧调用报错，但不再依赖输入框改页码
        maxPage = 50;
    }

    private boolean navigateAndWaitZhilianCards(String url) {
        try {
            page.navigate(url, new Page.NavigateOptions()
                    .setWaitUntil(WaitUntilState.DOMCONTENTLOADED)
                    .setTimeout(20_000));
            PlaywrightUtil.sleep(2);
            page.waitForSelector(CARD_SELECTOR, new Page.WaitForSelectorOptions().setTimeout(10_000));
            return page.locator(CARD_SELECTOR).count() > 0;
        } catch (Exception e) {
            log.debug("智联搜索导航等待卡片未就绪 ({}): {}", url, e.getMessage());
            return false;
        }
    }

    /** 直接构造 sou.zhaopin.com 带关键词与城市码的标准搜索 URL。 */
    private String buildKeywordSearchUrl(String keyword, int pageNum) {
        String encodedKw = java.net.URLEncoder.encode(keyword != null ? keyword.trim() : "", java.nio.charset.StandardCharsets.UTF_8);
        StringBuilder url = new StringBuilder(SOU_DIRECT_URL).append("?");
        if (config != null && config.getCityCode() != null && !config.getCityCode().isBlank()) {
            url.append("jl=").append(config.getCityCode().trim()).append("&");
        }
        url.append("kw=").append(encodedKw).append("&p=").append(pageNum);
        if (config != null && config.getSalary() != null && !config.getSalary().isBlank()) {
            url.append("&sl=").append(java.net.URLEncoder.encode(config.getSalary().trim(), java.nio.charset.StandardCharsets.UTF_8));
        }
        return url.toString();
    }

    /** 备用搜索 URL（www.zhaopin.com/sou/ 路径 + kw 参数）。 */
    private String buildFallbackKeywordUrl(String keyword, int pageNum) {
        String encodedKw = java.net.URLEncoder.encode(keyword != null ? keyword.trim() : "", java.nio.charset.StandardCharsets.UTF_8);
        String base = buildBaseUrl(pageNum);
        return base + (base.endsWith("?") ? "" : "&") + "kw=" + encodedKw;
    }

    /**
     * 构建基础搜索URL（不含关键词，由搜索框触发）
     */
    private String buildBaseUrl(int pageNum) {
        StringBuilder url = new StringBuilder(HOME_URL);
        url.append("jl").append(config.getCityCode()).append("/");
        url.append("p").append(pageNum).append("?");
        url.append(JobUtils.appendParam("sl", config.getSalary()));
        return url.toString();
    }

    /**
     * 查找搜索关键词输入框（多候选选择器，提高鲁棒性）
     */
    private Locator findKeywordInput() {
        String[] candidates = new String[] {
            "input[placeholder*='职位']",
            "input[placeholder*='公司']",
            "input[name='kw']",
            "input[type='text']",
            "input[class*='search'], input[class*='sou'], input[class*='input']"
        };
        for (String sel : candidates) {
            try {
                Locator lc = page.locator(sel);
                if (lc != null && lc.count() > 0) {
                    return lc.first();
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    /**
     * 判断“下一页”是否不可点击
     */
    private boolean isNextDisabled() {
        try {
            Locator nextBtn = page.locator("a.soupager__btn:has-text(\"下一页\")");
            if (nextBtn.count() == 0) return true;
            String cls = null;
            try { cls = nextBtn.first().getAttribute("class"); } catch (Exception ignored) {}
            String disabledAttr = null;
            try { disabledAttr = nextBtn.first().getAttribute("disabled"); } catch (Exception ignored) {}
            if (cls != null && cls.contains("soupager__btn--disable")) return true;
            return disabledAttr != null && ("disabled".equalsIgnoreCase(disabledAttr) || "true".equalsIgnoreCase(disabledAttr));
        } catch (Exception e) {
            return false;
        }
    }

    private String extractJobIdFromLink(String link) {
        if (link == null) return null;
        try {
            int i = link.indexOf("jobdetail/");
            int j = link.lastIndexOf(".htm");
            if (i >= 0 && j > i) {
                return link.substring(i + "jobdetail/".length(), j);
            }
        } catch (Exception ignored) {}
        return null;
    }

    /**
     * 安全获取文本内容
     */
    private String safeGetText(Locator parent, String selector) {
        try {
            Locator element = parent.locator(selector);
            if (element.count() > 0) {
                return element.first().textContent();
            }
        } catch (Exception e) {
            log.debug("获取文本失败: {}", e.getMessage());
        }
        return "";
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
     * 将当前页面内容保存到项目内 page.html，覆盖原文件
     */
    private void saveCurrentPageHtml() {
        try {
            String html = page.content();
            java.nio.file.Path path = java.nio.file.Paths.get("src/main/java/com/getjobs/worker/zhilian/page.html");
            java.nio.file.Files.createDirectories(path.getParent());
            java.nio.file.Files.write(path, html.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new RuntimeException("写入 page.html 失败", e);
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
}
