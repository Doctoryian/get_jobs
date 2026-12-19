package com.getjobs.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.getjobs.application.entity.CompanyDossierEntity;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.mapper.CompanyDossierMapper;
import com.getjobs.worker.common.JobRelevanceFilter;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 站内企业档案与五维风控测评服务（v2.7.0）：
 * 1. 0-Token 聚合本机 boss_data / liepin_data / job51_data / gj_job_match_candidate / blacklist 企业画像；
 * 2. 0-Token 五维企业与用工风险测评（用工性质 / 薪酬作息 / 体量稳定 / 岗位真实性 / 历史避坑）+ 面试排雷必问清单；
 * 3. 本机公司口碑标注（心仪 / 观察 / 谨慎 / 拉黑）与避坑备注四平台共享；
 * 4. 支持粘贴企查查/天眼查摘要本地自动解析归档、可选 AI 企业深度评估、可选合规官方工商 API 拉取并本地缓存。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CompanyDossierService {

    public static final String KEY_COMPANY_API_URL = "COMPANY_REGISTRY_API_URL";
    public static final String KEY_COMPANY_API_KEY = "COMPANY_REGISTRY_API_KEY";
    public static final String KEY_COMPANY_API_HEADER = "COMPANY_REGISTRY_API_HEADER";

    private static final Set<String> VALID_STANCES = Set.of("NONE", "FAVORITE", "WATCH", "CAUTION", "BLOCKED");
    private static final Pattern SALARY_RANGE_PATTERN = Pattern.compile("(\\d{1,3})\\s*[-~至—]\\s*(\\d{1,3})\\s*[kK千]");
    private static final Pattern ESTABLISHED_PATTERN = Pattern.compile("(?:成立(?:日期|时间)|注册时间)\\s*[:：]?\\s*(\\d{4}[-/年]\\d{1,2}[-/月]\\d{1,2}日?|\\d{4}[-/年]\\d{1,2}月?)");
    private static final Pattern CAPITAL_PATTERN = Pattern.compile("(?:注册资本|实缴资本)\\s*[:：]?\\s*([0-9.,]+\\s*(?:万|亿)?(?:元|人民币|美元|港币)?(?:人民币|美元)?)");
    private static final Pattern INSURED_PATTERN = Pattern.compile("(?:参保人数|社保人数)\\s*[:：]?\\s*(\\d+\\s*人?|-)");
    private static final Pattern STATUS_PATTERN = Pattern.compile("(?:经营状态|登记状态|企业状态)\\s*[:：]?\\s*(存续(?:（在营、开业、在册）)?|在业|开业|正常|注销|吊销|迁出|停业|经营异常)");
    private static final Pattern LEGAL_REP_PATTERN = Pattern.compile("(?:法定代表人|法人代表|法人)\\s*[:：]?\\s*([\\u4e00-\\u9fa5A-Za-z·]{2,18})");
    private static final Pattern LITIGATION_PATTERN = Pattern.compile("((?:司法案件|裁判文书|开庭公告|劳动争议|劳动仲裁|失信被执行人|限制高消费|经营异常|行政处罚|终本案件)[^\\n。；;]{0,36})");
    private static final Pattern NUMBER_PATTERN = Pattern.compile("(\\d+)");
    private static final Pattern JSON_FENCE = Pattern.compile("(?is)```(?:json)?\\s*(.*?)```");
    private static final List<String> OUTSOURCE_HR_HINTS = List.of("猎头", "外包", "驻场", "派遣", "顾问", "人力", "招聘专员(外包)");

    private final CompanyDossierMapper dossierMapper;
    private final ConfigService configService;
    private final ObjectMapper objectMapper;

    @Autowired(required = false)
    private AiService aiService;

    @PostConstruct
    public void ensureTable() {
        try {
            dossierMapper.createTableIfNotExists();
            dossierMapper.createKeyIndexIfNotExists();
        } catch (Exception e) {
            log.warn("初始化 gj_company_dossier 表失败: {}", e.getMessage());
        }
    }

    public static String normalizeCompanyKey(String raw) {
        if (raw == null) return "";
        String cleaned = raw.trim()
                .replace("（", "(")
                .replace("）", ")")
                .replaceAll("\\s+", "")
                .toLowerCase(Locale.ROOT);
        return cleaned.length() > 120 ? cleaned.substring(0, 120) : cleaned;
    }

    /** 批量为候选列表附加轻量 0-Token 企业画像与风险摘要（不触发外部网络请求）。 */
    public void attachBriefs(List<JobMatchCandidateEntity> items) {
        if (items == null || items.isEmpty()) return;
        try {
            Map<String, CompanyDossierEntity> dossierMap = new HashMap<>();
            List<CompanyDossierEntity> allDossiers = dossierMapper.listAllDossiers();
            if (allDossiers != null) {
                for (CompanyDossierEntity d : allDossiers) {
                    if (d.getCompanyKey() != null) dossierMap.put(d.getCompanyKey(), d);
                }
            }

            Map<String, Map<String, Object>> bossFactsByKey = new HashMap<>();
            if (tableExists("boss_data")) {
                List<Map<String, Object>> bossRows = dossierMapper.listRecentBossCompanyFacts();
                if (bossRows != null) {
                    for (Map<String, Object> row : bossRows) {
                        String key = normalizeCompanyKey(str(row.get("company_name")));
                        if (!key.isEmpty() && !bossFactsByKey.containsKey(key)) {
                            bossFactsByKey.put(key, row);
                        }
                    }
                }
            }

            Map<String, int[]> countsByKey = new HashMap<>();
            List<Map<String, Object>> countRows = dossierMapper.listCompanyPostingCounts();
            if (countRows != null) {
                for (Map<String, Object> row : countRows) {
                    String key = normalizeCompanyKey(str(row.get("company_name")));
                    if (!key.isEmpty()) {
                        int posts = toInt(row.get("posting_count"));
                        int reposts = toInt(row.get("repost_count"));
                        countsByKey.put(key, new int[]{posts, reposts});
                    }
                }
            }

            for (JobMatchCandidateEntity item : items) {
                String company = str(item.getCompanyName());
                String key = normalizeCompanyKey(company);
                if (key.isEmpty()) continue;

                CompanyDossierEntity dossier = dossierMap.get(key);
                Map<String, Object> bossFact = bossFactsByKey.get(key);
                int[] counts = countsByKey.getOrDefault(key, new int[]{1, 0});

                String industry = bossFact != null ? str(bossFact.get("industry")) : "";
                String scale = bossFact != null ? str(bossFact.get("company_scale")) : "";
                String stage = bossFact != null ? str(bossFact.get("financing_stage")) : "";
                String hrPos = bossFact != null ? str(bossFact.get("hr_position")) : "";
                String hrAct = item.getBossFacts() != null && item.getBossFacts().activity() != null
                        ? item.getBossFacts().activity()
                        : (bossFact != null ? str(bossFact.get("hr_active_status")) : "");
                boolean blacklisted = "SKIP_BLACKLIST".equals(item.getDecision())
                        || (item.getBossFacts() != null && item.getBossFacts().blacklistReason() != null);
                boolean outsourcing = "SKIP_OUTSOURCING".equals(item.getDecision())
                        || (item.getBossFacts() != null && item.getBossFacts().outsourcingReason() != null);

                RiskEvaluation eval = evaluateRisk(new RiskInput(
                        company,
                        str(item.getJobName()),
                        str(item.getSalary()),
                        str(item.getJdSummary()),
                        str(item.getRedFlagTags()),
                        industry,
                        scale,
                        stage,
                        bossFact != null ? str(bossFact.get("company_address")) : "",
                        "",
                        hrPos,
                        hrAct,
                        counts[0],
                        counts[1],
                        0,
                        blacklisted,
                        outsourcing,
                        dossier
                ));

                String stance = dossier != null && VALID_STANCES.contains(str(dossier.getStance()))
                        ? str(dossier.getStance()) : "NONE";
                item.setCompanyBrief(new JobMatchCandidateEntity.CompanyBrief(
                        industry,
                        scale,
                        stage,
                        eval.riskLevel(),
                        eval.riskScore(),
                        stance,
                        dossier != null ? str(dossier.getInsuredCount()) : "",
                        counts[0],
                        counts[1],
                        eval.topAlert(),
                        dossier != null && !str(dossier.getAiReviewJson()).isBlank()
                ));
            }
        } catch (Exception e) {
            log.debug("批量附加企业风控摘要跳过: {}", e.getMessage());
        }
    }

    /** 读取完整站内企业档案与五维风险测评（100% 本地只读，零外网请求）。 */
    public Map<String, Object> getCompanyDossier(String companyName, Long candidateId) {
        String cleanName = companyName == null ? "" : companyName.trim();
        if (cleanName.isEmpty()) {
            throw new IllegalArgumentException("公司名称不能为空");
        }
        String key = normalizeCompanyKey(cleanName);
        CompanyDossierEntity dossier = dossierMapper.findByCompanyKey(key);

        // 1. 聚合本机四平台企业基础事实
        String industry = "";
        String scale = "";
        String stage = "";
        String address = "";
        String introduce = "";
        String hrPosition = "";
        String hrActiveStatus = "";

        if (tableExists("boss_data")) {
            for (Map<String, Object> row : safeList(dossierMapper.findBossCompanyFacts(cleanName))) {
                if (industry.isEmpty()) industry = str(row.get("industry"));
                if (scale.isEmpty()) scale = str(row.get("company_scale"));
                if (stage.isEmpty()) stage = str(row.get("financing_stage"));
                if (address.isEmpty()) address = str(row.get("company_address"));
                if (introduce.isEmpty()) introduce = str(row.get("introduce"));
                if (hrPosition.isEmpty()) hrPosition = str(row.get("hr_position"));
                if (hrActiveStatus.isEmpty()) hrActiveStatus = str(row.get("hr_active_status"));
            }
        }
        if ((industry.isEmpty() || scale.isEmpty() || hrPosition.isEmpty()) && tableExists("liepin_data")) {
            for (Map<String, Object> row : safeList(dossierMapper.findLiepinCompanyFacts(cleanName))) {
                if (industry.isEmpty()) industry = str(row.get("comp_industry"));
                if (scale.isEmpty()) scale = str(row.get("comp_scale"));
                if (hrPosition.isEmpty()) hrPosition = str(row.get("hr_title"));
            }
        }
        if ((industry.isEmpty() || scale.isEmpty() || hrPosition.isEmpty()) && tableExists("job51_data")) {
            for (Map<String, Object> row : safeList(dossierMapper.findJob51CompanyFacts(cleanName))) {
                if (industry.isEmpty()) industry = str(row.get("comp_industry"));
                if (scale.isEmpty()) scale = str(row.get("comp_scale"));
                if (hrPosition.isEmpty()) hrPosition = str(row.get("hr_title"));
            }
        }

        // 2. 聚合该公司在本机候选池中的全部岗位与行为统计
        List<Map<String, Object>> postings = safeList(dossierMapper.findCandidatePostingsByCompany(cleanName));
        int repostCount = toInt(dossierMapper.countRepostsForCompany(cleanName));
        int salaryChangeCount = toInt(dossierMapper.countSalaryChangesForCompany(cleanName));

        Set<String> platforms = new LinkedHashSet<>();
        Set<String> cities = new LinkedHashSet<>();
        Set<String> combinedRedFlags = new LinkedHashSet<>();
        Set<String> combinedBenefits = new LinkedHashSet<>();
        double salaryMidSum = 0;
        int salaryMidCount = 0;
        boolean blacklisted = false;
        boolean outsourcing = false;
        Map<String, Object> focusPosting = null;

        for (Map<String, Object> row : postings) {
            if (candidateId != null && candidateId.equals(toLong(row.get("id")))) {
                focusPosting = row;
            }
            String p = str(row.get("platform"));
            if (!p.isEmpty()) platforms.add(p);
            String loc = str(row.get("location"));
            if (!loc.isEmpty()) cities.add(loc);
            String dec = str(row.get("decision"));
            if ("SKIP_BLACKLIST".equals(dec)) blacklisted = true;
            if ("SKIP_OUTSOURCING".equals(dec)) outsourcing = true;
            for (String tag : splitCsv(str(row.get("red_flag_tags")))) combinedRedFlags.add(tag);
            for (String tag : splitCsv(str(row.get("benefit_tags")))) combinedBenefits.add(tag);
            double mid = parseMonthlyMidK(str(row.get("salary")));
            if (mid > 0) {
                salaryMidSum += mid;
                salaryMidCount++;
            }
        }
        if (focusPosting == null && !postings.isEmpty()) {
            focusPosting = postings.get(0);
        }

        String focusTitle = focusPosting != null ? str(focusPosting.get("job_name")) : "";
        String focusSalary = focusPosting != null ? str(focusPosting.get("salary")) : "";
        String focusJd = focusPosting != null ? str(focusPosting.get("jd_summary")) : "";

        // 3. 五维风控测评
        RiskEvaluation eval = evaluateRisk(new RiskInput(
                cleanName,
                focusTitle,
                focusSalary,
                focusJd,
                String.join(",", combinedRedFlags),
                industry,
                scale,
                stage,
                address,
                introduce,
                hrPosition,
                hrActiveStatus,
                postings.size(),
                repostCount,
                salaryChangeCount,
                blacklisted,
                outsourcing,
                dossier
        ));

        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("companyName", cleanName);
        profile.put("companyKey", key);
        profile.put("industry", industry);
        profile.put("scale", scale);
        profile.put("financingStage", stage);
        profile.put("address", address);
        profile.put("introduce", introduce);
        profile.put("hrPosition", hrPosition);
        profile.put("hrActiveStatus", hrActiveStatus);

        Map<String, Object> behavior = new LinkedHashMap<>();
        behavior.put("postingCount", postings.size());
        behavior.put("platforms", new ArrayList<>(platforms));
        behavior.put("cities", new ArrayList<>(cities));
        behavior.put("repostCount", repostCount);
        behavior.put("salaryChangeCount", salaryChangeCount);
        behavior.put("avgMonthlyK", salaryMidCount > 0 ? Math.round((salaryMidSum / salaryMidCount) * 10.0) / 10.0 : null);
        behavior.put("benefitTags", new ArrayList<>(combinedBenefits));
        behavior.put("redFlagTags", new ArrayList<>(combinedRedFlags));

        Map<String, Object> registry = new LinkedHashMap<>();
        registry.put("establishedDate", dossier != null ? str(dossier.getEstablishedDate()) : "");
        registry.put("registeredCapital", dossier != null ? str(dossier.getRegisteredCapital()) : "");
        registry.put("insuredCount", dossier != null ? str(dossier.getInsuredCount()) : "");
        registry.put("operatingStatus", dossier != null ? str(dossier.getOperatingStatus()) : "");
        registry.put("legalRep", dossier != null ? str(dossier.getLegalRep()) : "");
        registry.put("litigationSummary", dossier != null ? str(dossier.getLitigationSummary()) : "");
        registry.put("registrySource", dossier != null ? str(dossier.getRegistrySource()) : "");
        registry.put("registryUpdatedAt", dossier != null ? str(dossier.getRegistryUpdatedAt()) : "");

        Map<String, Object> aiReview = parseAiReviewJson(dossier != null ? dossier.getAiReviewJson() : null);

        List<Map<String, Object>> postingSummaries = new ArrayList<>();
        for (Map<String, Object> row : postings) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", toLong(row.get("id")));
            item.put("platform", str(row.get("platform")));
            item.put("jobName", str(row.get("job_name")));
            item.put("salary", str(row.get("salary")));
            item.put("location", str(row.get("location")));
            item.put("decision", str(row.get("decision")));
            item.put("score", row.get("score"));
            item.put("delivered", toInt(row.get("delivered")));
            item.put("jobUrl", str(row.get("job_url")));
            item.put("updatedAt", str(row.get("updated_at")));
            postingSummaries.add(item);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("companyName", cleanName);
        result.put("stance", dossier != null && VALID_STANCES.contains(str(dossier.getStance())) ? str(dossier.getStance()) : "NONE");
        result.put("userNote", dossier != null ? str(dossier.getUserNote()) : "");
        result.put("profile", profile);
        result.put("behavior", behavior);
        result.put("risk", eval.toMap());
        result.put("registry", registry);
        result.put("aiReview", aiReview);
        result.put("aiReviewedAt", dossier != null ? str(dossier.getAiReviewedAt()) : "");
        result.put("registryApiConfigured", isRegistryApiConfigured());
        result.put("postings", postingSummaries);
        return result;
    }

    /** 保存用户口碑标注、个人避坑备注及工商档案字段。 */
    public Map<String, Object> saveDossier(Map<String, Object> payload) {
        String companyName = str(payload.get("companyName"));
        if (companyName.isEmpty()) {
            throw new IllegalArgumentException("公司名称不能为空");
        }
        String key = normalizeCompanyKey(companyName);
        CompanyDossierEntity entity = dossierMapper.findByCompanyKey(key);
        boolean isNew = entity == null;
        if (isNew) {
            entity = new CompanyDossierEntity();
            entity.setCompanyKey(key);
            entity.setCompanyName(companyName);
            entity.setStance("NONE");
            entity.setCreatedAt(LocalDateTime.now());
        } else {
            entity.setCompanyName(companyName);
        }

        if (payload.containsKey("stance")) {
            String stance = str(payload.get("stance")).toUpperCase(Locale.ROOT);
            if (!VALID_STANCES.contains(stance)) {
                throw new IllegalArgumentException("不支持的公司态度标签: " + stance);
            }
            entity.setStance(stance);
        }
        if (payload.containsKey("userNote")) {
            entity.setUserNote(truncate(str(payload.get("userNote")), 1200));
        }
        boolean registryTouched = false;
        if (payload.containsKey("establishedDate")) {
            entity.setEstablishedDate(truncate(str(payload.get("establishedDate")), 40));
            registryTouched = true;
        }
        if (payload.containsKey("registeredCapital")) {
            entity.setRegisteredCapital(truncate(str(payload.get("registeredCapital")), 60));
            registryTouched = true;
        }
        if (payload.containsKey("insuredCount")) {
            entity.setInsuredCount(truncate(str(payload.get("insuredCount")), 40));
            registryTouched = true;
        }
        if (payload.containsKey("operatingStatus")) {
            entity.setOperatingStatus(truncate(str(payload.get("operatingStatus")), 40));
            registryTouched = true;
        }
        if (payload.containsKey("legalRep")) {
            entity.setLegalRep(truncate(str(payload.get("legalRep")), 40));
            registryTouched = true;
        }
        if (payload.containsKey("litigationSummary")) {
            entity.setLitigationSummary(truncate(str(payload.get("litigationSummary")), 500));
            registryTouched = true;
        }
        if (registryTouched) {
            String src = str(payload.get("registrySource"));
            entity.setRegistrySource(src.isEmpty() ? "MANUAL" : truncate(src, 32));
            entity.setRegistryUpdatedAt(LocalDateTime.now().toString());
        }
        entity.setUpdatedAt(LocalDateTime.now());

        if (isNew) {
            dossierMapper.insert(entity);
        } else {
            dossierMapper.updateById(entity);
        }

        return getCompanyDossier(companyName, toLong(payload.get("candidateId")));
    }

    /** 0-Token 解析用户从企查查/天眼查/国家公示复制粘贴的文本摘要，并可一键归档。 */
    public Map<String, Object> parseRegistryText(String companyName, String rawText, boolean save) {
        if (rawText == null || rawText.isBlank()) {
            throw new IllegalArgumentException("请粘贴企查查、天眼查或国家企业信用公示页面的企业信息文本");
        }
        String normalized = rawText.replace('\r', '\n');
        Map<String, Object> parsed = new LinkedHashMap<>();
        parsed.put("establishedDate", firstGroup(ESTABLISHED_PATTERN, normalized));
        parsed.put("registeredCapital", firstGroup(CAPITAL_PATTERN, normalized));
        parsed.put("insuredCount", firstGroup(INSURED_PATTERN, normalized));
        parsed.put("operatingStatus", firstGroup(STATUS_PATTERN, normalized));
        parsed.put("legalRep", firstGroup(LEGAL_REP_PATTERN, normalized));

        Set<String> litigations = new LinkedHashSet<>();
        Matcher lm = LITIGATION_PATTERN.matcher(normalized);
        while (lm.find() && litigations.size() < 6) {
            String hit = lm.group(1).trim().replaceAll("\\s+", " ");
            if (!hit.isEmpty()) litigations.add(hit);
        }
        parsed.put("litigationSummary", String.join("；", litigations));

        int extractedCount = 0;
        for (Object v : parsed.values()) {
            if (v instanceof String s && !s.isBlank()) extractedCount++;
        }
        parsed.put("extractedCount", extractedCount);

        if (save && companyName != null && !companyName.isBlank()) {
            Map<String, Object> saveReq = new LinkedHashMap<>(parsed);
            saveReq.put("companyName", companyName.trim());
            saveReq.put("registrySource", "MANUAL_PASTE");
            Map<String, Object> dossier = saveDossier(saveReq);
            parsed.put("dossier", dossier);
        }
        return parsed;
    }

    /** 显式触发 AI 企业深度评估（复用已有 AI 配置，结果持久化到本机公司档案）。 */
    public Map<String, Object> runAiDeepReview(String companyName, Long candidateId) {
        String cleanName = companyName == null ? "" : companyName.trim();
        if (cleanName.isEmpty()) throw new IllegalArgumentException("公司名称不能为空");
        if (aiService == null) throw new IllegalStateException("AI 服务未启用，请先在「AI 与通知」配置模型。");

        Map<String, Object> current = getCompanyDossier(cleanName, candidateId);
        @SuppressWarnings("unchecked")
        Map<String, Object> profile = (Map<String, Object>) current.get("profile");
        @SuppressWarnings("unchecked")
        Map<String, Object> behavior = (Map<String, Object>) current.get("behavior");
        @SuppressWarnings("unchecked")
        Map<String, Object> registry = (Map<String, Object>) current.get("registry");
        @SuppressWarnings("unchecked")
        Map<String, Object> risk = (Map<String, Object>) current.get("risk");

        List<Map<String, Object>> postings = safeList(dossierMapper.findCandidatePostingsByCompany(cleanName));
        StringBuilder jdSample = new StringBuilder();
        for (int i = 0; i < Math.min(3, postings.size()); i++) {
            Map<String, Object> p = postings.get(i);
            jdSample.append("- ").append(str(p.get("job_name")))
                    .append(" (").append(str(p.get("salary"))).append("): ")
                    .append(truncate(JobRelevanceFilter.sanitizeJdText(str(p.get("jd_summary")), 420), 420))
                    .append("\n");
        }

        String prompt = """
                你是严谨务实的求职企业背调顾问。请基于下方本机已采集到的【企业公开资料与招聘行为事实】，为求职者做一份客观的企业与岗位风险深评。
                【铁律】：绝不编造工商注册数据、融资额或负面新闻；不确定的地方必须明确标注“需进一步核实”。

                【目标公司】：%s
                【基础画像】：行业=%s | 规模=%s | 融资=%s | 地址=%s
                【公司简介】：%s
                【已归档工商字段】：成立=%s | 注册资本=%s | 参保人数=%s | 状态=%s | 司法摘要=%s
                【本机招聘行为】：收录岗位=%s | 跨平台=%s | 重发次数=%s | 薪资变动=%s | 规则风险分=%s(%s)
                【该公司已抓取的 JD 摘录】：
                %s

                请只输出一个合法 JSON 对象（不要 markdown 代码块），结构如下：
                {
                  "businessModel": "1-2句客观概括该公司可能的主营业务形态与商业模式（标注基于已有资料推断）",
                  "verdict": "综合结论（推荐深入了解 / 谨慎核实 / 高风险避坑）",
                  "strengths": ["2-3条可见的积极信号或岗位亮点"],
                  "riskHypotheses": ["2-4条需要重点排查的潜在坑点（例如外包嫌疑、薪酬结构、团队稳定性、业务真实性）"],
                  "questionsToAsk": ["3-4个可以直接拿去问 HR 或面试官的高情商排雷问题"],
                  "cautionNote": "1句免责与核实提醒"
                }
                """.formatted(
                cleanName,
                fallback(str(profile.get("industry")), "未知"),
                fallback(str(profile.get("scale")), "未知"),
                fallback(str(profile.get("financingStage")), "未知"),
                fallback(str(profile.get("address")), "未知"),
                truncate(fallback(str(profile.get("introduce")), "暂无"), 500),
                fallback(str(registry.get("establishedDate")), "未录入"),
                fallback(str(registry.get("registeredCapital")), "未录入"),
                fallback(str(registry.get("insuredCount")), "未录入"),
                fallback(str(registry.get("operatingStatus")), "未录入"),
                fallback(str(registry.get("litigationSummary")), "未录入"),
                String.valueOf(behavior.get("postingCount")),
                String.valueOf(behavior.get("platforms")),
                String.valueOf(behavior.get("repostCount")),
                String.valueOf(behavior.get("salaryChangeCount")),
                String.valueOf(risk.get("riskScore")),
                String.valueOf(risk.get("riskLevelLabel")),
                jdSample.length() > 0 ? jdSample.toString() : "暂无 JD 摘要"
        );

        String raw = aiService.sendRequest(prompt);
        Map<String, Object> parsed = parseAiReviewJson(raw);
        if (parsed == null || parsed.isEmpty()) {
            throw new IllegalStateException("AI 返回的企业深评格式无效，已保留原有档案，请稍后重试。");
        }

        String key = normalizeCompanyKey(cleanName);
        CompanyDossierEntity entity = dossierMapper.findByCompanyKey(key);
        boolean isNew = entity == null;
        if (isNew) {
            entity = new CompanyDossierEntity();
            entity.setCompanyKey(key);
            entity.setCompanyName(cleanName);
            entity.setStance("NONE");
            entity.setCreatedAt(LocalDateTime.now());
        }
        try {
            entity.setAiReviewJson(objectMapper.writeValueAsString(parsed));
        } catch (Exception e) {
            throw new IllegalStateException("序列化 AI 企业深评失败", e);
        }
        entity.setAiReviewedAt(LocalDateTime.now().toString());
        entity.setUpdatedAt(LocalDateTime.now());
        if (isNew) dossierMapper.insert(entity);
        else dossierMapper.updateById(entity);

        return getCompanyDossier(cleanName, candidateId);
    }

    /** 可选合规官方工商 API 拉取（仅 HTTPS、严格防 SSRF、用户显式触发并持久化缓存）。 */
    public Map<String, Object> fetchOfficialRegistry(String companyName, Long candidateId) {
        String cleanName = companyName == null ? "" : companyName.trim();
        if (cleanName.isEmpty()) throw new IllegalArgumentException("公司名称不能为空");
        var saved = registryValues();
        String urlTemplate = str(saved.get(KEY_COMPANY_API_URL));
        String apiKey = str(saved.get(KEY_COMPANY_API_KEY));
        String authHeader = registryHeader(str(saved.get(KEY_COMPANY_API_HEADER)));
        if (urlTemplate.isEmpty() || apiKey.isEmpty()) {
            throw new IllegalStateException("尚未配置工商查询 API。请在「AI 与通知」中配置合规的企查查/天眼查/阿里云工商接口后重试。");
        }
        URI destination = registryTemplate(urlTemplate);
        validateRegistryKey(apiKey, urlTemplate, authHeader);
        String encoded = URLEncoder.encode(cleanName, StandardCharsets.UTF_8);
        String finalUrl = urlTemplate.contains("{company}")
                ? urlTemplate.replace("{company}", encoded)
                : urlTemplate + (urlTemplate.contains("?") ? "&" : "?") + "keyword=" + encoded;
        URI uri = parseRegistryUri(finalUrl);
        checkExternalHost(uri, true);
        if (!destination.getRawAuthority().equalsIgnoreCase(uri.getRawAuthority())) {
            throw new IllegalArgumentException("工商 API 的查询参数不能改变目标地址");
        }
        String authValue = "Authorization".equalsIgnoreCase(authHeader) && !apiKey.contains(" ")
                ? "APPCODE " + apiKey : apiKey;

        try (HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()) {
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(15))
                    .header("Accept", "application/json")
                    .header(authHeader, authValue)
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("工商 API 返回 HTTP " + response.statusCode() + "，请核对接口地址与密钥。");
            }
            Map<String, Object> extracted = extractRegistryFromJson(response.body());
            if (extracted.isEmpty()) {
                throw new IllegalStateException("工商 API 返回中未识别到常见企业字段，建议使用文本粘贴解析归档。");
            }
            extracted.put("companyName", cleanName);
            extracted.put("registrySource", "OFFICIAL_API");
            extracted.put("candidateId", candidateId);
            return saveDossier(extracted);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("工商查询已中断。");
        } catch (java.io.IOException | IllegalArgumentException e) {
            throw new IllegalStateException("工商查询失败，请核对接口地址、鉴权方式和网络。");
        }
    }

    private Map<String, String> registryValues() {
        return configService.readConfigs(KEY_COMPANY_API_URL, KEY_COMPANY_API_HEADER, KEY_COMPANY_API_KEY);
    }

    public Map<String, Object> getRegistryApiConfig() {
        var saved = registryValues();
        String url = str(saved.get(KEY_COMPANY_API_URL));
        String key = str(saved.get(KEY_COMPANY_API_KEY));
        String header = str(saved.get(KEY_COMPANY_API_HEADER));
        try {
            header = registryHeader(header);
            if (!url.isEmpty()) registryTemplate(url);
            if (!key.isEmpty()) validateRegistryKey(key, url, header);
        } catch (IllegalArgumentException e) {
            // 旧配置可能在地址里嵌入凭据。不要回显或在企业档案中标为可用。
            return Map.of("apiUrl", "", "apiHeader", "Authorization", "apiKeyConfigured", !key.isEmpty(),
                    "configured", false, "needsRepair", true);
        }
        return Map.of("apiUrl", url, "apiHeader", header, "apiKeyConfigured", !key.isEmpty(),
                "configured", !url.isEmpty() && !key.isEmpty());
    }

    @Transactional
    public Map<String, Object> saveRegistryApiConfig(String apiUrl, String apiKey, String apiHeader, boolean clearKey) {
        String url = str(apiUrl);
        String header = registryHeader(str(apiHeader));
        if (apiKey != null && !apiKey.isEmpty() && (apiKey.isBlank() || clearKey)) {
            throw new IllegalArgumentException("请填写有效工商密钥，留空保留或单独清除。");
        }
        String key = clearKey ? "" : str(apiKey);
        if (!url.isEmpty()) {
            registryTemplate(url);
            validateExternalHttpsUri(url.replace("{company}", "sample"));
        } else if (!key.isEmpty()) {
            throw new IllegalArgumentException("请先填写工商 API 地址。");
        }
        var old = registryValues();
        String previousKey = str(old.get(KEY_COMPANY_API_KEY));
        if (!previousKey.isEmpty() && containsCredential(previousKey, url, header)) {
            throw new IllegalArgumentException("原工商密钥不能写入地址或请求头名称。");
        }
        if (!clearKey && key.isEmpty() && !previousKey.isEmpty()) {
            String previousHeader = str(old.get(KEY_COMPANY_API_HEADER));
            if (!url.equals(str(old.get(KEY_COMPANY_API_URL)))
                    || !header.equalsIgnoreCase(previousHeader.isEmpty() ? "Authorization" : previousHeader)) {
                throw new IllegalArgumentException("修改工商地址或请求头时请重新输入专用密钥，或先清除原密钥。");
            }
            validateRegistryKey(previousKey, url, header);
        }
        if (!key.isEmpty()) validateRegistryKey(key, url, header);
        configService.writeConfig(KEY_COMPANY_API_URL, url);
        configService.writeConfig(KEY_COMPANY_API_HEADER, header);
        if (clearKey || !key.isEmpty()) configService.writeConfig(KEY_COMPANY_API_KEY, key);
        return getRegistryApiConfig();
    }

    public boolean isRegistryApiConfigured() {
        return Boolean.TRUE.equals(getRegistryApiConfig().get("configured"));
    }

    private static String registryHeader(String header) {
        if (header.isEmpty()) return "Authorization";
        if (!header.matches("^[A-Za-z0-9-]{2,40}$") || Set.of("host", "connection", "content-length",
                "expect", "upgrade", "cookie", "proxy-authorization", "transfer-encoding", "referer", "origin",
                "accept", "content-type").contains(header.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("请使用 Authorization 或服务商指定的鉴权头名称。");
        }
        return header;
    }

    private static void validateRegistryKey(String key, String url, String header) {
        if (key.startsWith("****") || !key.matches("[ -~]{1,4096}") || containsCredential(key, url, header)) {
            throw new IllegalArgumentException("请只在专用密钥框中填写有效凭据，不要写入地址或请求头名称。");
        }
    }

    private static boolean containsCredential(String key, String url, String header) {
        String secret = key.replaceFirst("(?i)^(?:Bearer|APPCODE) +", "");
        if (header.equals(secret) || url.contains(secret)) return true;
        if (!url.contains("%")) return false;
        URI uri = parseRegistryUri(url.replace("{company}", "sample"));
        return uri.getPath().contains(secret) || (uri.getQuery() != null && uri.getQuery().contains(secret));
    }

    private static URI registryTemplate(String template) {
        URI uri = parseRegistryUri(template.replace("{company}", "sample"));
        int position = template.indexOf("{company}");
        if (position >= 0 && position < "https://".length() + uri.getRawAuthority().length()) {
            throw new IllegalArgumentException("企业名称占位符只能放在路径或查询参数中。");
        }
        // 读回旧配置时也拒绝受限 IP 字面量，普通域名只在保存和拉取时解析。
        if (uri.getHost().contains(":") || uri.getHost().matches("[0-9.]+")) checkExternalHost(uri, true);
        return uri;
    }

    // ==================== 0-Token 五维风控测评核心算法（纯确定性，可单测） ====================

    public record RiskInput(
            String companyName,
            String jobName,
            String salary,
            String jdSummary,
            String redFlagCsv,
            String industry,
            String scale,
            String financingStage,
            String address,
            String introduce,
            String hrPosition,
            String hrActiveStatus,
            int postingCount,
            int repostCount,
            int salaryChangeCount,
            boolean blacklisted,
            boolean outsourcingHit,
            CompanyDossierEntity dossier
    ) {}

    public record RiskDimension(String key, String label, String status, int points, List<String> evidences) {
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", key);
            m.put("label", label);
            m.put("status", status);
            m.put("points", points);
            m.put("evidences", evidences);
            return m;
        }
    }

    public record RiskEvaluation(
            int riskScore,
            String riskLevel,
            String riskLevelLabel,
            String topAlert,
            List<RiskDimension> dimensions,
            List<String> interviewChecklist
    ) {
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("riskScore", riskScore);
            m.put("riskLevel", riskLevel);
            m.put("riskLevelLabel", riskLevelLabel);
            m.put("topAlert", topAlert);
            m.put("dimensions", dimensions.stream().map(RiskDimension::toMap).toList());
            m.put("interviewChecklist", interviewChecklist);
            return m;
        }
    }

    public static RiskEvaluation evaluateRisk(RiskInput in) {
        List<RiskDimension> dims = new ArrayList<>();
        Set<String> checklist = new LinkedHashSet<>();
        String topAlert = "";

        // 1. 用工性质风险（最高 30 分）
        int empPts = 0;
        List<String> empEv = new ArrayList<>();
        String combinedText = (str(in.companyName()) + " " + str(in.jobName()) + " " + str(in.jdSummary())).toLowerCase(Locale.ROOT);
        if (in.outsourcingHit() || combinedText.contains("外包") || combinedText.contains("派遣") || combinedText.contains("派驻")) {
            empPts += 24;
            empEv.add("命中外包/驻场/劳务派遣线索，需确认签约主体");
            checklist.add("确认劳动合同签约主体是否为贵司直签，还是第三方外包/人力公司？");
        }
        if (str(in.redFlagCsv()).contains("驻场")) {
            empPts = Math.max(empPts, 20);
            if (empEv.isEmpty()) empEv.add("JD 包含驻场/外派描述");
            checklist.add("确认日常办公地点是否在贵司总部，是否涉及长期驻场甲方？");
        }
        String hrPos = str(in.hrPosition());
        if (!hrPos.isEmpty() && OUTSOURCE_HR_HINTS.stream().anyMatch(hrPos::contains)) {
            empPts += 8;
            empEv.add("招聘者身份为「" + hrPos + "」，可能为代理招聘或外包顾问");
            checklist.add("请问本岗位是公司内部直招还是猎头/外包代理招聘？");
        }
        empPts = Math.min(30, empPts);
        if (empEv.isEmpty()) empEv.add("暂未发现外包、驻场或第三方派遣关键词");
        dims.add(new RiskDimension("employment", "用工性质", statusFor(empPts, 10, 20), empPts, empEv));
        if (empPts >= 20 && topAlert.isEmpty()) topAlert = empEv.get(0);

        // 2. 薪酬与作息风险（最高 25 分）
        int compPts = 0;
        List<String> compEv = new ArrayList<>();
        List<String> rTags = splitCsv(in.redFlagCsv());
        for (String tag : rTags) {
            if (List.of("大小周", "单休", "试用期打折", "高频出差", "销售导向").contains(tag)) {
                compPts += 10;
                compEv.add("JD 检出风险标签：「" + tag + "」");
                if ("试用期打折".equals(tag)) checklist.add("试用期时长多久？试用期薪资是否 100% 全额发放？");
                if ("大小周".equals(tag) || "单休".equals(tag)) checklist.add("团队实际考勤与周末排班制度如何，是否有调休或加班费？");
            }
        }
        double ratio = salarySpanRatio(in.salary());
        if (ratio >= 2.3) {
            compPts += 8;
            compEv.add("标称薪资跨度较大（" + in.salary() + "，上下限比 " + String.format(Locale.ROOT, "%.1f", ratio) + "x），需核实基本薪资与绩效占比");
            checklist.add("薪资结构中固定底薪、绩效奖金和年终奖各占多少比例？公积金按全额基数还是最低基数缴纳？");
        }
        if (in.salaryChangeCount() > 0) {
            compPts += 6;
            compEv.add("本机雷达观察到该公司岗位薪资变动 " + in.salaryChangeCount() + " 次");
        }
        compPts = Math.min(25, compPts);
        if (compEv.isEmpty()) compEv.add("未检出大小周/单休/薪资大幅虚标等明显作息薪酬风险");
        dims.add(new RiskDimension("compensation", "薪酬与作息", statusFor(compPts, 8, 16), compPts, compEv));
        if (compPts >= 16 && topAlert.isEmpty()) topAlert = compEv.get(0);

        // 3. 企业体量与工商稳定性（最高 20 分）
        int stabPts = 0;
        List<String> stabEv = new ArrayList<>();
        String scale = str(in.scale());
        String stage = str(in.financingStage());
        if ((scale.contains("0-20") || scale.contains("20人以下")) && (stage.isEmpty() || stage.contains("未融资"))) {
            stabPts += 8;
            stabEv.add("企业规模较小（" + scale + " · " + fallback(stage, "未标注融资") + "），建议核实团队稳定性与现金流");
            checklist.add("目前研发/业务团队有多少人？项目资金来源与盈利模式是否稳定？");
        }
        if (in.dossier() != null) {
            String opStatus = str(in.dossier().getOperatingStatus());
            if (opStatus.contains("异常") || opStatus.contains("吊销") || opStatus.contains("注销") || opStatus.contains("停业")) {
                stabPts += 18;
                stabEv.add("已归档工商经营状态异常：「" + opStatus + "」");
            }
            int insured = extractFirstInt(in.dossier().getInsuredCount());
            if (insured >= 0 && insured < 10) {
                stabPts += 10;
                stabEv.add("已归档参保人数偏低（" + in.dossier().getInsuredCount() + "），需防范空壳/皮包或关联主体代缴");
                checklist.add("社保与公积金是否由面试公司主体直接缴纳？");
            } else if (insured >= 50) {
                stabEv.add("已归档参保人数 " + in.dossier().getInsuredCount() + "，实体用工规模较明确");
            }
            String lit = str(in.dossier().getLitigationSummary());
            if (!lit.isEmpty() && (lit.contains("失信") || lit.contains("限高") || lit.contains("劳动争议") || lit.contains("劳动仲裁") || lit.contains("终本"))) {
                stabPts += 12;
                stabEv.add("已归档司法/仲裁风险线索：" + truncate(lit, 80));
            }
        } else if (scale.isEmpty() && stage.isEmpty() && str(in.industry()).isEmpty()) {
            stabPts += 4;
            stabEv.add("本机暂缺企业规模与工商信息，可在右侧档案抽屉补充或一键 AI 深评");
        }
        stabPts = Math.min(20, stabPts);
        if (stabEv.isEmpty()) {
            stabEv.add("基础画像正常（" + fallback(scale, "规模待补充") + " · " + fallback(stage, "融资未标注") + "）");
        }
        dims.add(new RiskDimension("stability", "体量与稳定性", statusFor(stabPts, 7, 14), stabPts, stabEv));
        if (stabPts >= 14 && topAlert.isEmpty()) topAlert = stabEv.get(0);

        // 4. 岗位真实性 / KPI 岗风险（最高 15 分）
        int authPts = 0;
        List<String> authEv = new ArrayList<>();
        if (in.repostCount() > 0) {
            authPts += Math.min(10, 5 + in.repostCount() * 3);
            authEv.add("本机观察到该公司同岗换编号重发 " + in.repostCount() + " 次，需警惕长期挂岗或刷 KPI");
            checklist.add("该岗位目前是业务新增 HC 还是替换岗？预计多久内完成入职？");
        }
        String act = str(in.hrActiveStatus());
        if (act.contains("月内") || act.contains("半年") || act.contains("年前")) {
            authPts += 7;
            authEv.add("采集时 HR 活跃度偏低（" + act + "），回复概率可能较低");
        }
        authPts = Math.min(15, authPts);
        if (authEv.isEmpty()) {
            authEv.add(act.isEmpty() ? "未检测到换皮重发异常" : "采集时 HR 状态：" + act + "，未见重发异常");
        }
        dims.add(new RiskDimension("authenticity", "招聘真实性", statusFor(authPts, 5, 10), authPts, authEv));
        if (authPts >= 10 && topAlert.isEmpty()) topAlert = authEv.get(0);

        // 5. 历史交互与避坑记忆（最高 20 分）
        int histPts = 0;
        List<String> histEv = new ArrayList<>();
        if (in.blacklisted()) {
            histPts += 20;
            histEv.add("已命中本机四平台共享黑名单");
        }
        if (in.dossier() != null) {
            String stance = str(in.dossier().getStance());
            if ("BLOCKED".equals(stance)) {
                histPts = Math.max(histPts, 20);
                histEv.add("你已将该公司标注为「永久拉黑」");
            } else if ("CAUTION".equals(stance)) {
                histPts = Math.max(histPts, 12);
                histEv.add("你已将该公司标注为「谨慎核实」");
            } else if ("FAVORITE".equals(stance)) {
                histEv.add("你已将该公司标注为「⭐ 心仪目标」");
            }
            if (!str(in.dossier().getUserNote()).isBlank()) {
                histEv.add("个人避坑备注：" + truncate(str(in.dossier().getUserNote()), 70));
            }
        }
        histPts = Math.min(20, histPts);
        if (histEv.isEmpty()) histEv.add("无历史拉黑或负面标注记录");
        dims.add(new RiskDimension("history", "避坑记忆", statusFor(histPts, 8, 16), histPts, histEv));
        if (histPts >= 16 && topAlert.isEmpty()) topAlert = histEv.get(0);

        int totalScore = Math.min(100, empPts + compPts + stabPts + authPts + histPts);
        if (in.blacklisted() || (in.dossier() != null && "BLOCKED".equals(in.dossier().getStance()))) {
            totalScore = Math.max(totalScore, 75);
        }
        String level = totalScore >= 60 ? "HIGH" : (totalScore >= 30 ? "MEDIUM" : "LOW");
        String label = switch (level) {
            case "HIGH" -> "高风险";
            case "MEDIUM" -> "需核实";
            default -> "低风险";
        };
        if (checklist.isEmpty()) {
            checklist.add("常规核实：团队技术栈与分工、绩效考核周期、试用期与公积金缴纳基数。");
        }
        return new RiskEvaluation(totalScore, level, label, topAlert, dims, new ArrayList<>(checklist));
    }

    private static String statusFor(int points, int warnAt, int highAt) {
        if (points >= highAt) return "HIGH";
        if (points >= warnAt) return "MEDIUM";
        return "LOW";
    }

    static double salarySpanRatio(String salary) {
        if (salary == null || salary.isBlank()) return 0.0;
        Matcher m = SALARY_RANGE_PATTERN.matcher(salary);
        if (!m.find()) return 0.0;
        try {
            double lo = Double.parseDouble(m.group(1));
            double hi = Double.parseDouble(m.group(2));
            if (lo <= 0 || hi < lo) return 0.0;
            return hi / lo;
        } catch (NumberFormatException e) {
            return 0.0;
        }
    }

    static double parseMonthlyMidK(String salary) {
        if (salary == null || salary.isBlank()) return 0.0;
        Matcher m = SALARY_RANGE_PATTERN.matcher(salary);
        if (!m.find()) return 0.0;
        try {
            double lo = Double.parseDouble(m.group(1));
            double hi = Double.parseDouble(m.group(2));
            if (lo <= 0 || hi < lo || hi > 300) return 0.0;
            return (lo + hi) / 2.0;
        } catch (NumberFormatException e) {
            return 0.0;
        }
    }

    private Map<String, Object> parseAiReviewJson(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String cleaned = raw.trim();
        Matcher fm = JSON_FENCE.matcher(cleaned);
        if (fm.find()) cleaned = fm.group(1).trim();
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            JsonNode root = objectMapper.readTree(cleaned.substring(start, end + 1));
            if (!root.isObject()) return null;
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("businessModel", truncate(root.path("businessModel").asText(""), 400));
            out.put("verdict", truncate(root.path("verdict").asText("需进一步核实"), 40));
            out.put("strengths", readStringArray(root.path("strengths"), 5));
            out.put("riskHypotheses", readStringArray(root.path("riskHypotheses"), 6));
            out.put("questionsToAsk", readStringArray(root.path("questionsToAsk"), 6));
            out.put("cautionNote", truncate(root.path("cautionNote").asText("以上内容基于已有资料辅助分析，最终决策请以官方工商信息及面试核实为准。"), 200));
            if (str(out.get("businessModel")).isEmpty() && ((List<?>) out.get("riskHypotheses")).isEmpty()) {
                return null;
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    private Map<String, Object> extractRegistryFromJson(String body) {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode data = root.has("Result") ? root.get("Result")
                    : (root.has("result") ? root.get("result")
                    : (root.has("data") ? root.get("data") : root));
            if (data != null && data.isArray() && !data.isEmpty()) data = data.get(0);
            if (data == null || !data.isObject()) return out;

            putFirstText(out, "establishedDate", data, "StartDate", "estiblishTime", "establishDate", "establishedDate", "start_date");
            putFirstText(out, "registeredCapital", data, "RegistCapi", "regCapital", "registeredCapital", "regist_capi");
            putFirstText(out, "insuredCount", data, "InsuredCount", "socialStaffNum", "insuredCount", "insured_count");
            putFirstText(out, "operatingStatus", data, "Status", "regStatus", "operatingStatus", "status");
            putFirstText(out, "legalRep", data, "OperName", "legalPersonName", "legalRep", "oper_name");
            putFirstText(out, "litigationSummary", data, "LitigationSummary", "riskSummary", "litigationSummary");
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("工商 API 返回格式无效，请核对服务商的 JSON 接口。");
        }
        return out;
    }

    private static void putFirstText(Map<String, Object> out, String targetKey, JsonNode node, String... candidates) {
        for (String key : candidates) {
            JsonNode child = node.get(key);
            if (child != null && !child.isNull()) {
                String val = child.asText("").trim();
                if (!val.isEmpty()) {
                    out.put(targetKey, val);
                    return;
                }
            }
        }
    }

    private static URI parseRegistryUri(String raw) {
        URI uri;
        try {
            uri = URI.create(raw.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("工商 API 地址格式无效");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getHost().isBlank()
                || uri.getPort() == 0 || uri.getPort() > 65535 || uri.getUserInfo() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("工商 API 仅允许不含凭据的外部 HTTPS 地址。");
        }
        if (uri.getQuery() != null && uri.getQuery().matches(
                "(?is).*(?:^|[&;])[^=&;]*(?:key|token|secret|password|appcode|authorization|signature|sign)\\s*=.*")) {
            throw new IllegalArgumentException("工商 API 凭据只能放在鉴权头中，不要写入地址。");
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if ("localhost".equals(host) || host.endsWith(".local") || host.endsWith(".internal")) {
            throw new IllegalArgumentException("工商 API 不允许指向本机或内网地址");
        }
        return uri;
    }

    static URI validateExternalHttpsUri(String raw) {
        URI uri = parseRegistryUri(raw);
        checkExternalHost(uri, false);
        return uri;
    }

    private static void checkExternalHost(URI uri, boolean requireResolution) {
        try {
            for (InetAddress addr : InetAddress.getAllByName(uri.getHost())) {
                byte[] ip = addr.getAddress();
                if (addr.isAnyLocalAddress() || addr.isLoopbackAddress() || addr.isLinkLocalAddress()
                        || addr.isSiteLocalAddress() || addr.isMulticastAddress()
                        || (ip.length == 16 && (ip[0] & 0xfe) == 0xfc)
                        || (ip.length == 4 && ip[0] == 100 && (ip[1] & 0xc0) == 64)) {
                    throw new IllegalArgumentException("工商 API 目标 IP 属于受限内网地址，已拒绝连接");
                }
            }
        } catch (java.net.UnknownHostException e) {
            if (requireResolution) throw new IllegalArgumentException("无法解析工商 API 地址，请检查地址和网络。");
        }
    }

    private boolean tableExists(String tableName) {
        try {
            return dossierMapper.findTableName(tableName) != null;
        } catch (Exception e) {
            return false;
        }
    }

    private static List<String> readStringArray(JsonNode node, int limit) {
        List<String> list = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode el : node) {
                String v = el.asText("").trim();
                if (!v.isEmpty()) list.add(truncate(v, 240));
                if (list.size() >= limit) break;
            }
        }
        return list;
    }

    private static String firstGroup(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        return m.find() ? m.group(1).trim() : "";
    }

    private static int extractFirstInt(String raw) {
        if (raw == null || raw.isBlank()) return -1;
        Matcher m = NUMBER_PATTERN.matcher(raw);
        if (!m.find()) return -1;
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static List<String> splitCsv(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        for (String part : raw.split("[,，]")) {
            String t = part.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private static List<Map<String, Object>> safeList(List<Map<String, Object>> list) {
        return list == null ? Collections.emptyList() : list;
    }

    private static String str(Object obj) {
        return obj == null ? "" : String.valueOf(obj).trim();
    }

    private static int toInt(Object obj) {
        if (obj instanceof Number n) return n.intValue();
        try { return obj == null ? 0 : Integer.parseInt(String.valueOf(obj).trim()); }
        catch (Exception e) { return 0; }
    }

    private static Long toLong(Object obj) {
        if (obj instanceof Number n) return n.longValue();
        try { return obj == null ? null : Long.parseLong(String.valueOf(obj).trim()); }
        catch (Exception e) { return null; }
    }

    private static String fallback(String v, String def) {
        return (v == null || v.isBlank()) ? def : v;
    }

    private static String truncate(String v, int max) {
        if (v == null) return "";
        return v.length() <= max ? v : v.substring(0, max);
    }
}
