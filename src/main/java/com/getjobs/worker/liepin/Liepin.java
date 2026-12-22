package com.getjobs.worker.liepin;

import com.getjobs.worker.utils.PlaywrightUtil;
import com.getjobs.application.service.DeliverySelection;
import com.getjobs.worker.common.DeliveryAttempt;
import com.getjobs.worker.common.PlatformFeedback;
import com.getjobs.application.service.SelectedDeliveryQueue.Reason;
import com.getjobs.worker.service.StandardJobService;
import com.getjobs.application.service.LiepinService;
import com.getjobs.application.entity.LiepinEntity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.WaitForSelectorState;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;

// 移除保存页面源码相关的导入
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.function.Supplier;

import static com.getjobs.worker.liepin.Locators.*;


/**
 * @author loks666
 * 项目链接: <a href="https://github.com/loks666/get_jobs">https://github.com/loks666/get_jobs</a>
 */
@Slf4j
@Component
@Scope("prototype")
public class Liepin implements StandardJobService.Worker {
    static {
        // 在类加载时就设置日志文件名，确保Logger初始化时能获取到正确的属性
        System.setProperty("log.name", "liepin");
    }

    private int maxPage = 50;
    private final List<String> resultList = new ArrayList<>();
    private final List<LiepinEntity> lastApiEntities = new ArrayList<>();
    private boolean monitoringRegistered = false;
    private java.util.function.Consumer<Response> responseListener;
    @Setter
    private LiepinConfig config;
    @Getter
    private Date startDate;
    @Setter
    private Page page;
    @Autowired
    private LiepinService liepinService;
    @Autowired(required = false)
    private com.getjobs.application.service.BossService bossService;
    @Autowired(required = false)
    private com.getjobs.application.service.NotificationService notificationService;
    @Autowired(required = false)
    private com.getjobs.application.service.AiService aiService;
    @Autowired(required = false)
    private com.getjobs.application.service.ResumeMatchService resumeMatchService;
    @Autowired(required = false)
    private com.getjobs.application.service.AccountRiskService accountRiskService;
    @Setter
    private Integer maxPerRunOverride;
    @Setter
    private boolean scanOnlyMode = false;
    @Setter
    private Integer scanMaxJobsPerKeyword;
    private int scanMatchedCount = 0;
    private int scannedInKeyword = 0;
    private boolean limitReached = false;
    private String currentKeyword;
    private com.getjobs.worker.common.DeliverySafetyGuard safetyGuard = new com.getjobs.worker.common.DeliverySafetyGuard();

    public interface ProgressCallback {
        void onProgress(String message, Integer current, Integer total);
    }

    @Setter
    private ProgressCallback progressCallback;
    @Setter
    private Supplier<Boolean> shouldStopCallback;

    public void prepare() {
        this.startDate = new Date();
        this.resultList.clear();
        this.scanMatchedCount = 0;
        this.scannedInKeyword = 0;
        this.limitReached = false;
        this.maxPage = 50;
        this.safetyGuard = resumeMatchService != null
                ? resumeMatchService.createSafetyGuard(maxPerRunOverride)
                : com.getjobs.worker.common.DeliverySafetyGuard.fromPreset("balanced", maxPerRunOverride);

        // 监控猎聘接口返回，并在 execute() 结束时解绑避免原型 Bean 在单例 Page 上泄漏监听器
        if (page != null && !monitoringRegistered) {
            responseListener = (Response response) -> {
                try {
                    String url = response.url();
                    if (url != null && response.status() == 200 &&
                            url.contains("com.liepin.searchfront4c.pc-search-job") &&
                            !url.contains("com.liepin.searchfront4c.pc-search-job-cond-init")) {
                        log.info("[拦截][响应] {}", url);
                        String contentType = null;
                        try { contentType = response.headers().get("content-type"); } catch (Exception ignored) {}
                        if (contentType == null || contentType.contains("application/json")) {
                            String text = response.text();
                            if (text != null && !text.isEmpty()) {
                                parseAndPersistLiepinData(text);
                            }
                        }
                    }
                } catch (Exception e) {
                    log.warn("监控猎聘接口响应时发生错误: {}", e.getMessage());
                }
            };
            page.onResponse(responseListener);
            monitoringRegistered = true;
        }
    }

    private void detachListeners() {
        if (page != null && responseListener != null) {
            try {
                page.offResponse(responseListener);
            } catch (Exception ignored) {
            }
            responseListener = null;
            monitoringRegistered = false;
        }
    }

    public int execute() {
        if (page == null) {
            throw new IllegalStateException("Liepin.page 未设置");
        }
        if (config == null) {
            throw new IllegalStateException("Liepin.config 未设置");
        }

        prepare();
        try {
            List<String> keywords = com.getjobs.worker.common.HumanBehaviorPacer.shuffledCopy(config.getKeywords());
            if (keywords.isEmpty()) {
                log.warn("未配置关键词，执行结束");
                return 0;
            }

            for (int k = 0; k < keywords.size(); k++) {
                String keyword = keywords.get(k);
                if (shouldStop() || safetyGuard.isTripped() || limitReached) {
                    info(safetyGuard.isTripped() ? "风控安全护栏已触发暂停，结束关键词循环"
                            : (limitReached ? "已达安全额度上限，结束关键词循环" : "收到停止指令，提前结束关键词循环"));
                    break;
                }
                this.scannedInKeyword = 0;
                submit(keyword);
                if (k < keywords.size() - 1 && !shouldStop() && !safetyGuard.isTripped() && !limitReached) {
                    safetyGuard.keywordSwitchCooldown(this::shouldStop);
                }
            }
            return scanOnlyMode ? scanMatchedCount : resultList.size();
        } finally {
            detachListeners();
        }
    }

    /** 精准投递用户在候选池勾选的猎聘高分岗位。 */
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
            if (!DeliverySelection.readyForItem(resumeMatchService, candidates, idx, "liepin")) {
                info("岗位、门槛或材料已变化，暂停本批并请重新核对");
                break;
            }
            com.getjobs.worker.common.DeliverySafetyGuard.CheckResult guard =
                    safetyGuard.checkBeforeDelivery(item.getCompanyName(), item.getJobName(), rejectedRoles);
            if (guard.decision() == com.getjobs.worker.common.DeliverySafetyGuard.Decision.SKIP_COMPANY_ROLE_REJECTED) {
                resumeMatchService.skipSelected(item, Reason.FILTERED);
                log.info("[猎聘] {}", guard.reason());
                continue;
            }
            if (guard.shouldStopRun()) {
                log.warn("[猎聘] {}", guard.reason());
                info(guard.reason());
                break;
            }
            Page detailPage = null;
            try {
                resumeMatchService.checkSelectedItem(item);
                info(String.format("正在定向投递 (%d/%d)：%s · %s", idx + 1, candidates.size(), item.getCompanyName(), item.getJobName()));
                detailPage = page.context().newPage();
                var response = detailPage.navigate(item.getJobUrl().trim(), new Page.NavigateOptions().setTimeout(30000));
                if (response != null && !response.ok()) {
                    safetyGuard.tripForHumanTakeover("liepin", "岗位页面加载失败，未点击，请核实登录和网络", null);
                    break;
                }
                com.getjobs.worker.common.HumanBehaviorPacer.dwellOnJobCard(
                        detailPage, ".job-intro-container, .paragraph-box",
                        item.getJdSummary() != null ? item.getJdSummary().length() : 160,
                        safetyGuard.getPreset(), this::shouldStop);
                if (checkPageRiskAndTrip(detailPage)) {
                    break;
                }
                if (PlatformFeedback.before(detailPage, item, resumeMatchService, safetyGuard)) {
                    if (safetyGuard.isTripped()) break;
                    continue;
                }
                Locator chatBtn = detailPage.locator("button:has-text('聊一聊'):visible, a:has-text('聊一聊'):visible, button:has-text('立即沟通'):visible");
                if (chatBtn.count() == 1 && chatBtn.isVisible()) {
                    if (shouldStop() || safetyGuard.isTripped() || !resumeMatchService.isSelectionCurrent(item)
                            || !DeliverySelection.matchesTarget(item, detailPage.url()) || chatBtn.isDisabled() || shouldStop()) {
                        info("岗位或材料已变化、按钮不可用或任务已停止，未点击，暂停本批");
                        break;
                    }
                    Page target = detailPage;
                    boolean clicked = DeliveryAttempt.clickSelected(resumeMatchService, safetyGuard, item,
                            this::shouldStop, () -> DeliverySelection.matchesTarget(item, target.url())
                                    && !chatBtn.isDisabled() && resumeMatchService.isSelectionCurrent(item),
                            target, chatBtn, () -> checkPageRiskAndTrip(target));
                    if (clicked) sent++;
                    if (safetyGuard.isTripped() || !clicked && !resumeMatchService.selectionSettled(List.of(item))) {
                        if (safetyGuard.isTripped()) info(safetyGuard.getTrippedReason());
                        break;
                    }
                    safetyGuard.humanPacedWaitAndMaybeBreak(this::shouldStop, this::info);
                } else {
                    safetyGuard.tripForHumanTakeover("liepin", "未找到唯一可见的聊一聊按钮，请核对岗位状态", null);
                    break;
                }
            } catch (Exception e) {
                log.warn("[猎聘] 定向操作中断：{}", e.getClass().getSimpleName());
                safetyGuard.tripForHumanTakeover("liepin", "页面或本机记录不可用，请先核对当前岗位", null);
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

    // ========== 解析接口JSON并保存到数据库 ==========
    private void parseAndPersistLiepinData(String json) {
        try {
            ObjectMapper mapper = new ObjectMapper();
            JsonNode root = mapper.readTree(json);
            // 兼容两种结构：data.data.jobCardList 或 data.jobCardList
            JsonNode cardList = root.path("data").path("data").path("jobCardList");
            if (!cardList.isArray()) {
                cardList = root.path("data").path("jobCardList");
            }
            if (!cardList.isArray()) {
                return;
            }
            lastApiEntities.clear();
            var excluded = resumeMatchService == null ? java.util.Set.<String>of() : resumeMatchService.excludedPostingIds("liepin");
            for (JsonNode item : cardList) {
                JsonNode job = item.path("job");
                JsonNode comp = item.path("comp");
                JsonNode recruiter = item.path("recruiter");

                Long jobId = readLong(job.path("jobId"));
                if (jobId == null || excluded.contains(jobId.toString())) {
                    continue;
                }

                LiepinEntity entity = new LiepinEntity();
                entity.setJobId(jobId);
                entity.setJobTitle(readText(job.path("title")));
                entity.setJobLink(readText(job.path("link")));
                entity.setJobSalaryText(readText(job.path("salary")));
                entity.setJobArea(readText(job.path("dq")));
                entity.setJobEduReq(readText(job.path("requireEduLevel")));
                entity.setJobExpReq(readText(job.path("requireWorkYears")));
                entity.setJobPublishTime(readText(job.path("refreshTime")));

                entity.setCompId(readLong(comp.path("compId")));
                entity.setCompName(readText(comp.path("compName")));
                entity.setCompIndustry(readText(comp.path("compIndustry")));
                entity.setCompScale(readText(comp.path("compScale")));

                entity.setHrId(readText(recruiter.path("recruiterId")));
                entity.setHrName(readText(recruiter.path("recruiterName")));
                entity.setHrTitle(readText(recruiter.path("recruiterTitle")));
                entity.setHrImId(readText(recruiter.path("imId")));

                // 缓存到内存供页面投递显示使用（避免从页面读取文本）
                lastApiEntities.add(entity);
            }
            // 批量持久化：仅不存在时插入，默认 delivered=0
            try {
                liepinService.insertSnapshotsIfNotExistsBatch(lastApiEntities);
            } catch (Exception e) {
                log.warn("批量保存猎聘岗位数据失败: {}", e.getMessage());
            }
        } catch (Exception e) {
            log.warn("解析猎聘JSON失败: {}", e.getMessage());
        }
    }

    private String readText(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        String v = node.asText();
        return (v == null || v.isEmpty()) ? null : v;
    }

    private Long readLong(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) return null;
        try {
            if (node.isNumber()) {
                long v = node.asLong();
                return v == 0 ? null : v;
            }
            if (node.isTextual()) {
                String t = node.asText();
                if (t == null || t.isEmpty()) return null;
                long v = Long.parseLong(t.trim());
                return v == 0 ? null : v;
            }
        } catch (Exception ignored) {}
        return null;
    }

    private String safeText(String s) {
        if (s == null) return null;
        return s.replaceAll("\n", " ").replaceAll("【 ", "[").replaceAll(" 】", "]");
    }

    private boolean shouldStop() {
        return shouldStopCallback != null && Boolean.TRUE.equals(shouldStopCallback.get());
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
            String anomaly = com.getjobs.worker.common.DeliverySafetyGuard.detectPageRiskAnomaly("猎聘", url, title, snippet);
            if (anomaly != null) {
                info("[风控护航] " + anomaly);
                if (accountRiskService != null) {
                    accountRiskService.raiseHumanTakeoverAlert("猎聘", anomaly);
                }
                safetyGuard.tripForHumanTakeover("猎聘", anomaly, accountRiskService != null ? null : notificationService);
                return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private com.getjobs.application.entity.JobMatchCandidateEntity recordLiepinCandidate(
            Long platformId, String company, String jobName, String salary, String location, String jobUrl, String jdSummary,
            int score, String decision, String evidence, String risk, boolean delivered,
            String resumeVersionId, String resumeLabel
    ) {
        if (resumeMatchService == null) return null;
        com.getjobs.application.entity.JobMatchCandidateEntity c = new com.getjobs.application.entity.JobMatchCandidateEntity();
        c.setPlatform("liepin");
        c.setKeyword(currentKeyword);
        c.setCompanyName(company != null ? company : "");
        c.setJobName(jobName != null ? jobName : "");
        c.setSalary(salary != null ? salary : "");
        c.setLocation(location != null ? location : "");
        c.setJobUrl(normalizeLiepinUrl(jobUrl));
        c.setJdSummary(jdSummary);
        c.setScore(score);
        c.setDecision(decision);
        c.setMatchedEvidence(evidence);
        c.setRiskReason(risk);
        c.setResumeVersionId(resumeVersionId);
        c.setResumeLabel(resumeLabel);
        c.setDelivered(delivered ? 1 : 0);
        return resumeMatchService.recordCandidate(c, platformId == null ? null : platformId.toString());
    }

    private static String normalizeLiepinUrl(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String t = raw.trim();
        if (t.startsWith("//")) return "https:" + t;
        if (t.startsWith("/")) return "https://www.liepin.com" + t;
        return t;
    }

    private int scanCapPerKeyword() {
        return (scanMaxJobsPerKeyword != null && scanMaxJobsPerKeyword > 0) ? scanMaxJobsPerKeyword : 20;
    }

    private void info(String msg) {
        if (progressCallback != null) {
            progressCallback.onProgress(msg, null, null);
        } else {
            log.info(msg);
        }
    }

    private void submit(String keyword) {
        // 清洗关键词：去掉前后引号与多余空白，并重置本轮分页上限
        String cleanKeyword = keyword == null ? "" : keyword.replace("\"", "").trim();
        this.currentKeyword = cleanKeyword;
        this.maxPage = 50;
        lastApiEntities.clear();
        String encodedKeyword = java.net.URLEncoder.encode(cleanKeyword, java.nio.charset.StandardCharsets.UTF_8);
        page.navigate(getSearchUrl() + "&key=" + encodedKeyword);
        PlaywrightUtil.sleep(1);
        if (checkPageRiskAndTrip(page)) {
            return;
        }
        
        // 兼容仅有 1 页或无结果（页面不渲染 .list-pagination-box）的场景，避免因等待分页条超时导致整个猎聘任务中断
        try {
            page.waitForSelector(
                    JOB_CARDS + ", " + PAGINATION_BOX,
                    new Page.WaitForSelectorOptions().setState(WaitForSelectorState.ATTACHED).setTimeout(10000)
            );
        } catch (Exception waitEx) {
            if (checkPageRiskAndTrip(page)) {
                return;
            }
            log.info("[猎聘] 关键词【{}】未检测到岗位列表或分页条（可能无匹配岗位），优雅跳过本关键词：{}", cleanKeyword, waitEx.getMessage());
            info(String.format("【%s】暂未找到匹配岗位，自动跳过该关键词", cleanKeyword));
            return;
        }
        Locator paginationBox = page.locator(PAGINATION_BOX);
        if (paginationBox.count() > 0) {
            Locator lis = paginationBox.locator("li");
            setMaxPage(lis);
        } else {
            this.maxPage = 1;
            log.info("[猎聘] 关键词【{}】仅 1 页结果（无分页条），按单页模式继续处理", cleanKeyword);
        }
        
        for (int i = 0; i < maxPage; i++) {
            if (shouldStop() || safetyGuard.isTripped() || limitReached) {
                info(shouldStop() ? "收到停止指令，结束分页循环" : "已触及风控或额度上限，停止继续翻页");
                return;
            }
            try {
                // 尝试关闭订阅弹窗
                Locator closeBtn = page.locator(SUBSCRIBE_CLOSE_BTN);
                if (closeBtn.count() > 0) {
                    closeBtn.click();
                }
            } catch (Exception ignored) {
            }
            
        // 等待岗位卡片挂载（不要求可见，避免因遮挡造成超时）
        page.waitForSelector(
            JOB_CARDS,
            new Page.WaitForSelectorOptions()
                .setState(WaitForSelectorState.ATTACHED)
                .setTimeout(15000)
        );
            // 接口响应在卡片渲染前就已到达并被 onResponse 处理，这里不能再等 30 秒默认超时，
            // 否则每页白白卡住半分钟。lastApiEntities 为空时才短暂等一下。
            if (lastApiEntities.isEmpty()) {
                try {
                    page.waitForResponse(r -> {
                        try {
                            String u = r.url();
                            return u != null && u.contains("com.liepin.searchfront4c.pc-search-job") && r.status() == 200;
                        } catch (Exception ignored) { return false; }
                    }, new Page.WaitForResponseOptions().setTimeout(3000), () -> {});
                } catch (Exception ignored) {}
            }
            info(String.format(scanOnlyMode ? "正在抓岗打分【%s】第【%d】页..." : "正在投递【%s】第【%d】页...", cleanKeyword, i + 1));
            submitJob();
            if (shouldStop() || safetyGuard.isTripped() || limitReached) {
                info(shouldStop() ? "收到停止指令，结束分页循环" : "已触及风控或额度上限，停止继续翻页");
                return;
            }
            if (scanOnlyMode && scannedInKeyword >= scanCapPerKeyword()) {
                info(String.format("【%s】已达到抓岗上限(%d)，切换下一关键词", cleanKeyword, scanCapPerKeyword()));
                break;
            }
            info(String.format(scanOnlyMode ? "已完成【%s】第【%d】页抓岗打分" : "已投递【%s】第【%d】页所有的岗位...", cleanKeyword, i + 1));
            
            // 查找下一页按钮（AntD v5 结构）
            paginationBox = page.locator(PAGINATION_BOX);
            Locator nextLi = paginationBox.locator(NEXT_PAGE);
            if (nextLi.count() > 0) {
                String cls = nextLi.first().getAttribute("class");
                boolean disabled = cls != null && cls.contains("ant-pagination-disabled");
                if (!disabled) {
                    lastApiEntities.clear(); // 下一页接口数据到达前不要沿用上一页的
                    Locator btn = nextLi.first().locator("button.ant-pagination-item-link");
                    if (btn.count() > 0) {
                        btn.first().click();
                    } else {
                        nextLi.first().click();
                    }
                    safetyGuard.pageTurnCooldown(this::shouldStop);
                    if (checkPageRiskAndTrip(page)) {
                        return;
                    }
                } else {
                    break;
                }
            } else {
                break;
            }
        }
        info(String.format("【%s】关键词投递完成！", cleanKeyword));
    }

    private String getSearchUrl() {
        String baseUrl = "https://www.liepin.com/zhaopin/?";
        StringBuilder sb = new StringBuilder(baseUrl);
        // 直接拼接参数，参数为空则忽略
        if (config.getCityCode() != null && !config.getCityCode().isEmpty()) {
            sb.append("city=").append(config.getCityCode()).append("&");
            sb.append("dq=").append(config.getCityCode()).append("&");
        }
        if (config.getSalary() != null && !config.getSalary().isEmpty()) {
            sb.append("salary=").append(config.getSalary()).append("&");
        }
        sb.append("currentPage=0");
        return sb.toString();
    }

    private void setMaxPage(Locator lis) {
        try {
            int count = lis.count();
            if (count >= 2) {
                String pageText = lis.nth(count - 2).textContent();
                int page = Integer.parseInt(pageText);
                if (page > 1) {
                    maxPage = page;
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void submitJob() {
        // 获取hr数量
        Locator jobCards = page.locator(JOB_CARDS);
        int count = jobCards.count();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (shouldStop()) {
                info("收到停止指令，结束卡片遍历");
                return;
            }
            // 获取当前岗位卡片（用于后续操作与缺省展示）
            Locator currentJobCard = page.locator(JOB_CARDS).nth(i);
            // 广告、置顶或刷新会改变卡片顺序；只接受同一职位 ID 的唯一元数据。
            Long jobIdForUpdate = extractJobIdFromCard(currentJobCard);
            if (jobIdForUpdate != null && resumeMatchService != null
                    && resumeMatchService.isPostingExcluded("liepin", jobIdForUpdate.toString(), null)) continue;
            LiepinEntity apiMeta = metadataFor(lastApiEntities, jobIdForUpdate);
            if (apiMeta == null || apiMeta.getJobTitle() == null || apiMeta.getJobTitle().isBlank()
                    || apiMeta.getCompName() == null || apiMeta.getCompName().isBlank()) {
                info("猎聘第 " + (i + 1) + " 张卡片无法核对职位身份，已跳过");
                continue;
            }
            String jobName = safeText(apiMeta.getJobTitle());
            String companyName = safeText(apiMeta.getCompName());
            String salary = safeText(apiMeta.getJobSalaryText());
            String recruiterName = safeText(apiMeta.getHrName());
            if (recruiterName == null) recruiterName = "HR";
            if (salary == null) salary = "";
            
            try {
                // 使用平滑滚动入视口（替代机械 instant 瞬跳），并按类人阅读节律停留
                com.getjobs.worker.common.HumanBehaviorPacer.smoothScrollIntoView(page, currentJobCard, this::shouldStop);
                
                // 查找HR区域 - 尝试多种可能的HR标签选择器
                Locator hrArea = null;
                String[] hrSelectors = {
                    ".recruiter-info-box",  // 根据页面源码，这是主要的HR区域类名
                    ".recruiter-info, .hr-info, .contact-info",
                    "[class*='recruiter'], [class*='hr-'], [class*='contact']",
                    ".job-card-footer, .card-footer",
                    ".job-bottom, .bottom-info"
                };
                
                for (String selector : hrSelectors) {
                    Locator tempHrArea = currentJobCard.locator(selector);
                    if (tempHrArea.count() > 0) {
                        hrArea = tempHrArea.first();
                        log.debug("找到HR区域，使用选择器: {}", selector);
                        break;
                    }
                }
                
                // 如果找不到特定的HR区域，使用整个卡片
                if (hrArea == null) {
                    log.debug("未找到特定HR区域，使用整个岗位卡片");
                    hrArea = currentJobCard;
                }
                
                // 鼠标悬停到HR区域，触发按钮显示 - 简化悬停逻辑
                boolean hoverSuccess = false;
                int hoverRetries = 3;
                for (int retry = 0; retry < hoverRetries; retry++) {
                    try {
                        // 检查HR区域是否可见，如果不可见则跳过悬停
                        if (!hrArea.isVisible()) {
                            log.debug("HR区域不可见，跳过悬停操作");
                            hoverSuccess = true; // 设为成功，继续后续流程
                            break;
                        }
                        
                        // 直接悬停，不再进行复杂的微调
                        hrArea.hover(new Locator.HoverOptions().setTimeout(5000));
                        hoverSuccess = true;
                        break;
                    } catch (Exception hoverError) {
                        log.warn("第{}次悬停失败: {}", retry + 1, hoverError.getMessage());
                        if (retry < hoverRetries - 1) {
                            com.getjobs.worker.common.HumanBehaviorPacer.smoothScrollIntoView(page, currentJobCard, this::shouldStop);
                        }
                    }
                }
                
                if (!hoverSuccess) {
                    log.warn("悬停操作失败，但继续查找按钮");
                    // 不再跳过，而是继续查找按钮，因为有些按钮可能不需要悬停就能显示
                }
                
                // PlaywrightUtil.sleep(1); // 等待按钮显示
                
                // 获取hr名字
                // 已从接口获取 HR 名字，无需再从页面读
                
            } catch (Exception e) {
                log.error("处理岗位卡片失败: {}", e.getMessage());
                continue;
            }
            
            // 查找聊一聊按钮
            Locator button = null;
            String buttonText = "";
            try {
                // 在当前岗位卡片中查找按钮，尝试多种选择器
                
                String[] buttonSelectors = {
                    "button.ant-btn.ant-btn-primary.ant-btn-round",
                    "button.ant-btn.ant-btn-round.ant-btn-primary", 
                    "button[class*='ant-btn'][class*='primary']",
                    "button[class*='ant-btn'][class*='round']",
                    "button[class*='chat'], button[class*='talk']",
                    ".chat-btn, .talk-btn, .contact-btn",
                    "button:has-text('聊一聊')",
                    "button" // 最后尝试所有按钮
                };
                
                for (String selector : buttonSelectors) {
                    try {
                        Locator tempButtons = currentJobCard.locator(selector);
                        int buttonCount = tempButtons.count();
                        log.debug("选择器 '{}' 找到 {} 个按钮", selector, buttonCount);
                        
                        for (int j = 0; j < buttonCount; j++) {
                            Locator tempButton = tempButtons.nth(j);
                            try {
                                if (tempButton.isVisible()) {
                                    String text = tempButton.textContent();
                                    log.debug("按钮文本: '{}'", text);
                                    if (text != null && !text.trim().isEmpty()) {
                                        button = tempButton;
                                        buttonText = text.trim();
                                        // 只关注"聊一聊"按钮
                                        if (text.contains("聊一聊")) {
                                            log.debug("找到目标按钮: '{}'", text);
                                            break;
                                        }
                                    }
                                }
                            } catch (Exception ignore) {
                                log.debug("获取按钮文本失败: {}", ignore.getMessage());
                            }
                        }
                        
                        if (button != null && buttonText.contains("聊一聊")) {
                            break;
                        }
                    } catch (Exception e) {
                        log.debug("选择器 '{}' 查找失败: {}", selector, e.getMessage());
                    }
                }
                
            } catch (Exception e) {
                log.error("查找按钮失败: {}", e.getMessage());
                // 不再保存页面源码
                continue;
            }
            

            // 检查按钮文本并点击（抓岗模式下也扫描“聊一聊”候选并跳过点击）
            if (button != null && buttonText.contains("聊一聊")) {
                if (scanOnlyMode && scannedInKeyword >= scanCapPerKeyword()) {
                    break;
                }
                scannedInKeyword++;
                String jobLink = safeText(apiMeta.getJobLink());
                String area = safeText(apiMeta.getJobArea());
                StringBuilder metaJd = new StringBuilder();
                if (apiMeta.getCompIndustry() != null && !apiMeta.getCompIndustry().isBlank()) metaJd.append("行业：").append(apiMeta.getCompIndustry()).append("；");
                if (apiMeta.getCompScale() != null && !apiMeta.getCompScale().isBlank()) metaJd.append("规模：").append(apiMeta.getCompScale()).append("；");
                if (area != null && !area.isBlank()) metaJd.append("城市：").append(area).append("；");
                if (apiMeta.getJobExpReq() != null && !apiMeta.getJobExpReq().isBlank()) metaJd.append("经验：").append(apiMeta.getJobExpReq()).append("；");
                if (apiMeta.getJobEduReq() != null && !apiMeta.getJobEduReq().isBlank()) metaJd.append("学历：").append(apiMeta.getJobEduReq()).append("；");
                if (apiMeta.getHrTitle() != null && !apiMeta.getHrTitle().isBlank()) metaJd.append("招聘者：").append(apiMeta.getHrTitle()).append("；");
                String jdSummary = metaJd.length() > 0 ? metaJd.toString() : null;

                // 每浏览一张猎聘卡片均保持自然阅读节奏与周期休整，防止抓岗预览阶段高频刷页
                safetyGuard.paceCardBrowse(page, null, jdSummary != null ? jdSummary.length() : 0, this::shouldStop, this::info);
                if (shouldStop()) break;

                String outsourcingReason = com.getjobs.worker.common.JobRelevanceFilter.findOutsourcingReason(
                        companyName, jobName, jdSummary);
                if (outsourcingReason != null) {
                    log.info("[猎聘] 被过滤：{} | 公司：{} | 岗位：{}", outsourcingReason, companyName, jobName);
                    recordLiepinCandidate(jobIdForUpdate, companyName, jobName, salary, area, jobLink, jdSummary, 0, "SKIP_OUTSOURCING", "", outsourcingReason, false, null, null);
                    continue;
                }
                java.util.Set<String> blackCompanies = bossService != null ? bossService.getBlackCompanies() : java.util.Collections.emptySet();
                java.util.Set<String> blackJobs = bossService != null ? bossService.getBlackJobs() : java.util.Collections.emptySet();
                java.util.Set<String> blackRecruiters = bossService != null ? bossService.getBlackRecruiters() : java.util.Collections.emptySet();
                String blacklistReason = com.getjobs.worker.common.JobRelevanceFilter.findBlacklistReason(
                        companyName, jobName, recruiterName, blackCompanies, blackJobs, blackRecruiters);
                if (blacklistReason != null) {
                    log.info("[猎聘] 被过滤：{} | 公司：{} | 岗位：{}", blacklistReason, companyName, jobName);
                    recordLiepinCandidate(jobIdForUpdate, companyName, jobName, salary, area, jobLink, jdSummary, 0, "SKIP_BLACKLIST", "", blacklistReason, false, null, null);
                    continue;
                }
                if (resumeMatchService != null) {
                    String dupPlatform = resumeMatchService.findDeliveredPlatformCrossPlatform("liepin", companyName, jobName);
                    if (dupPlatform != null) {
                        String dupReason = "已在 " + dupPlatform + " 投递过同公司同类岗位，跨平台去重跳过";
                        log.info("[猎聘] 跨平台去重跳过 | 公司：{} | 岗位：{}", companyName, jobName);
                        recordLiepinCandidate(jobIdForUpdate, companyName, jobName, salary, area, jobLink, jdSummary, 0, "SKIP_DUPLICATE", "", dupReason, false, null, null);
                        continue;
                    }
                }
                java.util.Set<String> rejectedRoles = bossService != null ? bossService.getBlackCompanyRoles() : java.util.Collections.emptySet();
                com.getjobs.worker.common.DeliverySafetyGuard.CheckResult guard =
                        safetyGuard.checkBeforeDelivery(companyName, jobName, rejectedRoles);
                if (guard.decision() == com.getjobs.worker.common.DeliverySafetyGuard.Decision.SKIP_COMPANY_ROLE_REJECTED) {
                    log.info("[猎聘] {}", guard.reason());
                    continue;
                }
                if (!scanOnlyMode && guard.shouldStopRun()) {
                    log.warn("[猎聘] {}", guard.reason());
                    limitReached = true;
                    if (progressCallback != null) progressCallback.onProgress(guard.reason(), resultList.size(), null);
                    break;
                }
                int minScore = resumeMatchService != null ? resumeMatchService.getMinScore() : com.getjobs.worker.common.JobRelevanceFilter.DEFAULT_MIN_SCORE;
                com.getjobs.application.service.ResumeMatchService.SelectedResume sel = resumeMatchService != null
                        ? resumeMatchService.selectBestResumeForJob(jobName, jdSummary, currentKeyword)
                        : null;
                String resumeText = sel != null ? sel.text() : null;
                String routedVerId = sel != null ? sel.versionId() : null;
                String routedLabel = sel != null ? sel.label() : null;
                com.getjobs.worker.common.JobRelevanceFilter.ScoreResult aiScore =
                        com.getjobs.worker.common.JobRelevanceFilter.evaluateAiScore(
                                aiService, resumeText, companyName, jobName, salary, jdSummary, currentKeyword, minScore);
                if (!aiScore.matched()) {
                    log.info("[猎聘] 未达标或未判定（{}，门槛{}），跳过 | 公司：{} | 岗位：{} | 薪资：{} | 原因：{}", aiScore.decision(), minScore, companyName, jobName, salary, aiScore.riskReason());
                    recordLiepinCandidate(jobIdForUpdate, companyName, jobName, salary, area, jobLink, jdSummary, aiScore.score(), aiScore.decision(), aiScore.matchedEvidence(), aiScore.riskReason(), false, routedVerId, routedLabel);
                    continue;
                }
                // 修复 Bug：点击成功前先记录 delivered=false，避免点击失败导致误标已投递
                var candidate = recordLiepinCandidate(jobIdForUpdate, companyName, jobName, salary, area, jobLink, jdSummary, aiScore.score(), "MATCH", aiScore.matchedEvidence(), aiScore.riskReason(), false, routedVerId, routedLabel);
                if (scanOnlyMode) {
                    scanMatchedCount++;
                    info(String.format("[猎聘] 抓岗达标(%d分)：%s · %s", aiScore.score(), companyName, jobName));
                    continue;
                }
                if (candidate == null || candidate.getId() == null || candidate.isArchivedForDelivery()
                        || Integer.valueOf(1).equals(candidate.getDelivered())
                        || resumeMatchService.protectedFromAutomaticDelivery(candidate.getId())) continue;
                com.getjobs.worker.common.HumanBehaviorPacer.interruptibleSleepMillis(
                        com.getjobs.worker.common.HumanBehaviorPacer.sampleHumanDelayMillis(280L, 760L), this::shouldStop);
                Locator chat = button;
                boolean clicked = DeliveryAttempt.click(resumeMatchService, safetyGuard, "liepin", List.of(candidate),
                        this::shouldStop, () -> jobIdForUpdate.equals(extractJobIdFromCard(currentJobCard))
                                && !chat.isDisabled() && chat.textContent().contains("聊一聊"),
                        chat::click, () -> liepinService.markDelivered(jobIdForUpdate));
                if (clicked) {
                    resultList.add(sb.append("【").append(companyName).append(" ").append(jobName)
                            .append(" ").append(salary).append(" ").append(recruiterName).append("】").toString());
                    sb.setLength(0);
                }
                if (!clicked || safetyGuard.isTripped()) {
                    if (safetyGuard.isTripped()) info(safetyGuard.getTrippedReason());
                    limitReached = true;
                    break;
                }
                // 窗口清理不影响已经完成的点击和留痕，不得再次记账。
                try {
                    page.waitForSelector(CHAT_HEADER, new Page.WaitForSelectorOptions().setTimeout(3000));
                    Locator close = page.locator(CHAT_CLOSE);
                    if (close.count() > 0) close.first().click();
                } catch (com.microsoft.playwright.PlaywrightException failure) {
                    log.warn("聊天窗口未关闭：{}", failure.getClass().getSimpleName());
                }
                safetyGuard.humanPacedWaitAndMaybeBreak(this::shouldStop, this::info);
            } else {
                // 如果按钮是“继续聊”，视为已投递
                if (button != null && buttonText.contains("继续聊") && jobIdForUpdate != null) {
                    liepinService.markDelivered(jobIdForUpdate);
                }
                if (button != null) {
                    log.debug("跳过岗位（按钮文本不匹配）: 【{}】的【{}·{}】岗位，按钮文本: '{}'", companyName, jobName, salary, buttonText);
                } else {
                    // 不再保存页面源码
                }
            }
        }
    }

    static LiepinEntity metadataFor(List<LiepinEntity> records, Long jobId) {
        if (jobId == null || jobId <= 0) return null;
        LiepinEntity match = null;
        for (var row : records) {
            if (!jobId.equals(row.getJobId())) continue;
            if (match != null) return null;
            match = row;
        }
        return match;
    }

    // 从岗位卡片提取平台 ID，不按页面序号猜测。
    private Long extractJobIdFromCard(Locator card) {
        try {
            // 新版页面：jobId 在"聊一聊"容器的 data-tlg-ext 里（%7B%22jobId%22%3A%22...）
            Locator chatBox = card.locator("[data-tlg-elem-id='c_pc_search_job_listcard_chat_btn']");
            if (chatBox.count() > 0) {
                String chatExt = chatBox.first().getAttribute("data-tlg-ext");
                if (chatExt != null && !chatExt.isEmpty()) {
                    String decoded = java.net.URLDecoder.decode(chatExt, java.nio.charset.StandardCharsets.UTF_8);
                    String id = new com.fasterxml.jackson.databind.ObjectMapper().readTree(decoded).path("jobId").asText(null);
                    if (id != null && !id.isEmpty()) {
                        return Long.parseLong(id);
                    }
                }
            }
        } catch (Exception ignore) {}
        try {
            String ext = card.getAttribute("data-tlg-ext");
            if (ext != null && !ext.isEmpty()) {
                try {
                    String decoded = java.net.URLDecoder.decode(ext, java.nio.charset.StandardCharsets.UTF_8);
                    com.fasterxml.jackson.databind.JsonNode node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(decoded);
                    String jobIdStr = node.path("jobId").asText(null);
                    if (jobIdStr != null && !jobIdStr.isEmpty()) {
                        return Long.parseLong(jobIdStr);
                    }
                } catch (Exception ignore) {
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\\\\"jobId\\\\\":\\\\\"(\\d+)\\\\\"").matcher(ext);
                    if (m.find()) {
                        return Long.parseLong(m.group(1));
                    }
                }
            }
            String scm = card.getAttribute("data-tlg-scm");
            if (scm != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("jobId=(\\d+)").matcher(scm);
                if (m.find()) {
                    return Long.parseLong(m.group(1));
                }
            }
        } catch (Exception ignore) {}
        return null;
    }

    @Override public String pauseReason() { return safetyGuard.getTrippedReason(); }
}
