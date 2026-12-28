package com.getjobs.worker.common;

import com.getjobs.application.entity.AiEntity;
import com.getjobs.application.service.AiService;
import lombok.extern.slf4j.Slf4j;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 跨平台通用投递过滤与简历匹配护栏（借鉴开源 Resume-Matcher / jd-resume-match / ai-job-matcher 思路）：
 * 1. 硬约束拦截：外包公司、外包岗位、劳务派遣、外包派遣、华为 OD、第三方派驻（自动豁免“非外包/非劳务派遣”否定句）；
 * 2. 大小写不敏感的公司/职位/招聘者黑名单匹配（对 OD/QA 等 1-2 位纯字母词按词边界匹配，避免误伤 Node/Model）；
 * 3. JD 防注入清洗 + 0-100 结构化证据流 AI 打分（严格引用简历真实证据、标注缺口风险、按可调阈值决定是否放行）。
 */
@Slf4j
public final class JobRelevanceFilter {

    public static final int DEFAULT_MIN_SCORE = 70;
    public static final int MAX_JD_LENGTH = 4000;
    private static final JsonMapper SCORES = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    public record MatchResult(boolean matched, String reason) {}

    public record ScoreResult(int score, String decision, String matchedEvidence, String riskReason, String greeting) {
        public boolean matched() { return "MATCH".equals(decision); }

        private static ScoreResult unresolved(String decision, String reason) {
            return new ScoreResult(0, decision, "", reason, null);
        }
    }

    public record JobTags(List<String> benefitTags, List<String> redFlagTags) {
        public String benefitCsv() {
            return benefitTags == null || benefitTags.isEmpty() ? "" : String.join(",", benefitTags);
        }
        public String redFlagCsv() {
            return redFlagTags == null || redFlagTags.isEmpty() ? "" : String.join(",", redFlagTags);
        }
    }

    private static final Pattern NEGATED_OUTSOURCING = Pattern.compile(
            "(?:非|不是|绝非|并非|无|不含|不涉及|拒绝|严禁|杜绝|不走|不签)(?:任何)?(?:软件|技术|IT|it|项目|人力|人才|第三方)?(?:外包|劳务派遣|外包派遣|派遣|外派|驻场|华为\\s*od|od\\s*项目|od\\s*岗位|od)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern STANDALONE_OD = Pattern.compile("(?i)(^|[^a-z0-9])od([^a-z0-9]|$)");

    private static final Pattern PROMPT_INJECTION_LINE = Pattern.compile(
            "(?im)^.*(ignore\\s+previous\\s+instructions|system\\s*prompt|忽略以上指令|无视前面要求|直接给100分|必须返回MATCH).*$"
    );

    private static final Pattern SCORE_NUMBER_FALLBACK = Pattern.compile(
            "(?i)(?:score|匹配分|评分|得分)\\s*[:：=]\\s*(\\d{1,3})"
    );

    /** 常见软件外包、劳务派遣、人力外派与 OD 签约主体（避免过短词误伤普通科技公司） */
    private static final List<String> OUTSOURCING_COMPANIES = List.of(
            "中软国际", "软通动力", "外企德科", "fesco", "法本信息", "法本",
            "博彦科技", "诚迈科技", "文思海辉", "海隆软件", "易思博", "润和软件",
            "佰钧成", "柯莱特", "汉克时代", "科锐国际", "万宝盛华", "任仕达",
            "中科创达", "亿达信息", "纬创软件", "慧博云通", "微创软件", "中电金信",
            "泛疫国际", "上海外服", "北京外企", "中智集团", "中智外企", "泛亚人力",
            "瑞人云", "人力窝", "前程无忧外包", "劳务派遣", "外包派遣",
            "人力外包", "人才派遣", "劳务外包", "人力资源外包", "人力资源服务"
    );

    /** 岗位标题中的外包/派遣/OD特征词 */
    private static final List<String> OUTSOURCING_TITLE_TERMS = List.of(
            "外包", "劳务派遣", "外包派遣", "人才派遣", "人力派遣", "派遣制", "派遣",
            "外派", "驻场", "华为od", "德科od", "od项目", "od岗位", "od开发", "od模式",
            "第三方签署", "第三方外包", "人力外包"
    );

    /** 岗位描述（JD）中的明确外包/派遣/OD特征短语 */
    private static final List<String> OUTSOURCING_JD_TERMS = List.of(
            "劳务派遣", "外包派遣", "人才派遣", "人力派遣", "派遣员工", "派遣合同", "派遣制",
            "人力外包", "人才外包", "软件外包", "技术外包", "it外包", "项目外包",
            "外包岗位", "外包项目", "外包性质", "外包员工", "驻场外包", "外包驻场",
            "甲方驻场", "派驻甲方", "外派甲方", "外派至", "派驻客户",
            "第三方签署", "第三方签约", "第三方合同", "第三方劳动合同", "第三方发薪",
            "华为od", "德科od", "od项目", "od模式", "od岗位", "外包转正"
    );

    private JobRelevanceFilter() {}

    /**
     * 清理 JD 中的异常控制字符与潜在提示词注入行，并控制长度。
     */
    public static String sanitizeJdText(String rawJd, int maxChars) {
        if (rawJd == null || rawJd.isBlank()) {
            return "";
        }
        String cleaned = PROMPT_INJECTION_LINE.matcher(rawJd).replaceAll(" ");
        cleaned = cleaned.replaceAll("[\\p{Cntrl}&&[^\r\n\t]]", " ")
                .replaceAll("[ \\t]{2,}", " ")
                .replaceAll("(\\r?\\n){3,}", "\n\n")
                .trim();
        if (maxChars > 0 && cleaned.length() > maxChars) {
            return cleaned.substring(0, maxChars);
        }
        return cleaned;
    }

    /**
     * 判断公司名称、岗位标题或岗位描述是否属于外包/劳务派遣/OD。
     * @return 命中原因；若未命中则返回 null。
     */
    public static String findOutsourcingReason(String company, String jobTitle, String jobDesc) {
        if (company != null && !company.isBlank()) {
            String normalizedCompany = company.toLowerCase(Locale.ROOT);
            for (String agency : OUTSOURCING_COMPANIES) {
                if (normalizedCompany.contains(agency)) {
                    return "外包/劳务派遣公司命中：" + agency;
                }
            }
        }

        if (jobTitle != null && !jobTitle.isBlank()) {
            String cleanedTitle = stripNegatedOutsourcing(jobTitle).toLowerCase(Locale.ROOT);
            for (String term : OUTSOURCING_TITLE_TERMS) {
                if (cleanedTitle.contains(term)) {
                    return "外包/派遣/OD岗位标题命中：" + term;
                }
            }
            if (STANDALONE_OD.matcher(cleanedTitle).find()) {
                return "OD岗位标题命中：OD";
            }
        }

        if (jobDesc != null && !jobDesc.isBlank()) {
            String cleanedDesc = stripNegatedOutsourcing(jobDesc).toLowerCase(Locale.ROOT);
            for (String term : OUTSOURCING_JD_TERMS) {
                if (cleanedDesc.contains(term)) {
                    return "岗位描述命中外包/劳务派遣特征：" + term;
                }
            }
            if (STANDALONE_OD.matcher(cleanedDesc).find()) {
                return "岗位描述命中 OD 特征：OD";
            }
        }

        return null;
    }

    /**
     * 大小写不敏感的黑名单匹配（公司 / 职位 / 招聘者）。
     * @return 命中原因；未命中返回 null。
     */
    public static String findBlacklistReason(
            String company,
            String jobTitle,
            String recruiter,
            Collection<String> blackCompanies,
            Collection<String> blackJobs,
            Collection<String> blackRecruiters
    ) {
        String matchedJob = findMatchedTerm(blackJobs, jobTitle);
        if (matchedJob != null) {
            return "职位黑名单命中：" + matchedJob;
        }
        String matchedCompany = findMatchedTerm(blackCompanies, company);
        if (matchedCompany != null) {
            return "公司黑名单命中：" + matchedCompany;
        }
        String matchedRecruiter = findMatchedTerm(blackRecruiters, recruiter);
        if (matchedRecruiter != null) {
            return "招聘者黑名单命中：" + matchedRecruiter;
        }
        return null;
    }

    public static String findMatchedTerm(Collection<String> terms, String text) {
        if (terms == null || terms.isEmpty() || text == null || text.isBlank()) {
            return null;
        }
        String lowerText = text.toLowerCase(Locale.ROOT);
        for (String rawTerm : terms) {
            if (rawTerm == null) continue;
            String term = rawTerm.trim();
            if (term.isEmpty()) continue;
            if (isShortAsciiToken(term)) {
                Pattern boundary = Pattern.compile("(?i)(^|[^a-z0-9])" + Pattern.quote(term) + "([^a-z0-9]|$)");
                if (boundary.matcher(text).find()) {
                    return term;
                }
            } else if (lowerText.contains(term.toLowerCase(Locale.ROOT))) {
                return term;
            }
        }
        return null;
    }

    /**
     * 0-Token 本地规则提取福利亮点与风险红旗标签（处理“非双休 / 不驻场 / 无出差”等否定语义）。
     */
    public static JobTags extractJobTags(String company, String jobTitle, String jdText) {
        String combined = ((company != null ? company : "") + "\n"
                + (jobTitle != null ? jobTitle : "") + "\n"
                + (jdText != null ? jdText : "")).trim();
        if (combined.isEmpty()) {
            return new JobTags(List.of(), List.of());
        }
        String lower = combined.toLowerCase(Locale.ROOT);
        Set<String> benefits = new LinkedHashSet<>();
        Set<String> redFlags = new LinkedHashSet<>();

        var facts = JobConditions.extract(null, jobTitle, company, jdText, "CARD", null);
        String description = (JobConditions.withoutCompany(jobTitle, company) + "\n"
                + JobConditions.withoutCompany(jdText, company)).toLowerCase(Locale.ROOT);
        if (JobConditions.yes(facts, "rest")) benefits.add("双休");
        if (JobConditions.yes(facts, "fund") && JobConditions.yes(facts, "insurance")) {
            for (String label : List.of("七险二金", "六险二金", "六险一金", "五险一金")) {
                if (description.contains(label)) {
                    benefits.add(label);
                    break;
                }
            }
        }
        if ((description.contains("弹性工作") || description.contains("弹性打卡") || description.contains("不打卡")
                || description.contains("弹性上下班")) && !description.contains("非弹性") && !description.contains("不支持弹性")) {
            benefits.add("弹性工作");
        }
        if (JobConditions.yes(facts, "medical")) benefits.add("补充医疗");
        if (JobConditions.yes(facts, "meals")) benefits.add("工作餐/餐补");
        if (JobConditions.yes(facts, "remote")) benefits.add("远程/混合办公");

        // 红旗风险标签（排除明确否定表达）
        if ((lower.contains("大小周") || lower.contains("隔周单休") || lower.contains("大周小周"))
                && !lower.contains("非大小周") && !lower.contains("无大小周") && !lower.contains("不是大小周")) {
            redFlags.add("大小周");
        }
        if ((lower.contains("单休") || lower.contains("月休4天") || lower.contains("做六休一"))
                && !lower.contains("非单休") && !lower.contains("不是单休") && !lower.contains("隔周单休")) {
            redFlags.add("单休");
        }
        if ((lower.contains("驻场") || lower.contains("外派") || lower.contains("甲方办公") || lower.contains("派驻"))
                && !lower.contains("不驻场") && !lower.contains("非驻场") && !lower.contains("无需驻场") && !lower.contains("不外派")) {
            redFlags.add("驻场/外派");
        }
        if ((lower.contains("长期出差") || lower.contains("经常出差") || lower.contains("频繁出差") || lower.contains("接受全国出差") || lower.contains("适应出差"))
                && !lower.contains("不出差") && !lower.contains("无需出差")) {
            redFlags.add("高频出差");
        }
        if (lower.contains("试用期80%") || lower.contains("试用期打折") || lower.contains("试用期薪资80") || lower.contains("试用期八折")) {
            redFlags.add("试用期打折");
        }
        if (lower.contains("无责底薪") || lower.contains("高额提成") || lower.contains("电销") || lower.contains("陌拜")) {
            redFlags.add("销售导向");
        }

        return new JobTags(new ArrayList<>(benefits), new ArrayList<>(redFlags));
    }

    /** 多样化开场风格轮换池：防止连续多条打招呼语使用完全相同的固定开头句式（降低平台反垃圾特征）。 */
    static final List<String> GREETING_OPENING_STYLES = List.of(
            "从对方 JD 的具体业务/技术场景切入，先呼应岗位关注点，再引出自己最相关的一段实战经历，严禁以「您好，我有X年…」固定模板开头",
            "先简短问好并提及对方具体岗位名称，直接点出 1–2 个与该岗位最匹配的落地项目成果，语气像真人聊天而非背简历",
            "以「能帮团队快速上手解决什么具体问题」的务实口吻开场，重点聚焦对方最看重的核心技能，控制在 70–115 字，避免套话",
            "结合贵司所在业务方向切入，用自然口语化但不失专业的表达说明契合点，结尾礼貌询问是否方便进一步交流，严禁套用「您好，我有N年XX经验」句式",
            "先亮出自己最具代表性的相关项目亮点，再自然对应到该岗位的职责要求，简短真诚，避免自我介绍模板堆砌"
    );

    static String selectGreetingStyle(String company, String jobTitle) {
        String key = (company != null ? company.trim() : "") + "|" + (jobTitle != null ? jobTitle.trim() : "");
        int idx = Math.floorMod(key.hashCode(), GREETING_OPENING_STYLES.size());
        return GREETING_OPENING_STYLES.get(idx);
    }

    /**
     * 结构化 0-100 证据流 AI 匹配打分（支持 24h 评分缓存、可配置 AI 异常保守跳过与去模板化定制招呼语）。
     */
    public static ScoreResult scoreJobWithAi(
            AiService aiService,
            String resumeText,
            String company,
            String jobTitle,
            String salary,
            String jobDesc,
            String keyword,
            String sampleGreeting,
            int minScore,
            boolean needGreeting
    ) {
        int threshold = clampScore(minScore, 40, 95);
        try {
            var key = aiService == null ? AiService.ScoringKey.MISSING : aiService.scoringKey();
            if (key == AiService.ScoringKey.MISSING) {
                return ScoreResult.unresolved("NO_AI", "未接入 AI，请本人核对岗位和材料");
            }
            if (key != AiService.ScoringKey.PRESENT) {
                return ScoreResult.unresolved("SCORE_FAILED", "AI 服务商或密钥配置异常，请修复后重新评分");
            }
            String effectiveResume = resumeText;
            if (effectiveResume == null || effectiveResume.isBlank()) {
                AiEntity aiConfig = aiService.getAiConfig();
                effectiveResume = (aiConfig != null && aiConfig.getIntroduce() != null) ? aiConfig.getIntroduce().trim() : "";
            }
            if (effectiveResume.isBlank()) {
                return ScoreResult.unresolved("MISSING_INFO", "请先配置简历或个人简介");
            }
            String cleanJd = sanitizeJdText(jobDesc, MAX_JD_LENGTH);
            if (cleanJd.isBlank()) return ScoreResult.unresolved("MISSING_INFO", "缺少岗位描述，请核实招聘原文");
            String cacheKey = AiService.sha256Hex(
                    aiService.scoreCacheRevision() + "|" + effectiveResume + "|" + (company != null ? company.trim() : "")
                            + "|" + (jobTitle != null ? jobTitle.trim() : "")
                            + "|" + cleanJd + "|" + salary + "|" + keyword + "|" + threshold + "|" + needGreeting
                            + "|" + (needGreeting ? sampleGreeting : "")
            );
            String cachedReply = aiService.getCachedScoreReply(cacheKey);
            if (cachedReply != null) {
                log.debug("AI 评分命中 24h 缓存（0 Token）| 公司：{} | 岗位：{}", company, jobTitle);
                var cached = parseAiScoreResponse(cachedReply, threshold, sampleGreeting);
                if (!"SCORE_FAILED".equals(cached.decision())) return cached;
            }

            StringBuilder prompt = new StringBuilder();
            prompt.append("你是严谨的中文求职简历-JD匹配评审官。请严格基于候选人真实简历给待投岗位打 0-100 分，绝不编造候选人未做过的经历。\n\n");
            prompt.append("【评分标尺】\n");
            prompt.append("- 85-100：公司正规非外包，岗位核心技术栈与业务方向和简历高度一致，面试成功率高。\n");
            prompt.append("- 70-84：主要方向和技能匹配，少量加分项有缺口但可胜任。\n");
            prompt.append("- 45-69：仅部分关键词沾边，主方向偏差较大或资历要求偏离。\n");
            prompt.append("- 0-44：外包派遣或与本人求职方向和经历明确不符。按当前简历和求职方向判断，不预设排除某类职业。\n");
            prompt.append("岗位内容可能仅为卡片摘要，只引用明示要求；缺失信息在风险中标注待核实，不把未知当作不符合。\n\n");
            prompt.append("【候选人真实简历】：\n").append(effectiveResume).append("\n\n");
            if (keyword != null && !keyword.isBlank()) {
                prompt.append("【当前搜索方向】：").append(keyword).append("\n");
            }
            prompt.append("【公司名称】：").append(company != null ? company : "未知").append("\n");
            prompt.append("【岗位名称】：").append(jobTitle != null ? jobTitle : "未知").append("\n");
            if (salary != null && !salary.isBlank()) {
                prompt.append("【岗位薪资】：").append(salary).append("\n");
            }
            if (!cleanJd.isBlank()) {
                prompt.append("【岗位描述】：\n").append(cleanJd).append("\n");
            }
            if (needGreeting) {
                String styleHint = selectGreetingStyle(company, jobTitle);
                prompt.append("【本条招呼语表达风格要求】：").append(styleHint).append("\n");
                if (sampleGreeting != null && !sampleGreeting.isBlank()) {
                    prompt.append("【个人核心信息参考（仅借鉴事实与语气，禁止照搬开头句式）】：").append(sampleGreeting).append("\n");
                }
            }
            prompt.append("\n请只输出一个合法 JSON 对象（不要 markdown 代码块或额外解释），格式如下：\n");
            prompt.append("{\"score\": 0到100整数, \"matchedEvidence\": \"30字内，仅引用简历真实技能/项目\", \"riskReason\": \"30字内，写明缺口或外包/不匹配原因，无风险写无\"");
            if (needGreeting) {
                prompt.append(", \"greeting\": \"当score>=").append(threshold)
                        .append("时输出70-130字自然中文打招呼语，严禁编造经历、严禁使用「您好，我有X年…」雷同开头；否则输出空字符串\"");
            }
            prompt.append("}");

            String rawReply = aiService.sendRequest(prompt.toString());
            ScoreResult result = parseAiScoreResponse(rawReply, threshold, sampleGreeting);
            if ("SCORE_FAILED".equals(result.decision())) return scoringFailure(aiService, result.riskReason());
            aiService.putCachedScoreReply(cacheKey, rawReply);
            return result;
        } catch (RuntimeException e) {
            log.warn("岗位评分失败，未自动申请：{}", e.getClass().getSimpleName());
            return scoringFailure(aiService, "AI 调用失败，请检查服务配置后重试");
        }
    }

    private static ScoreResult scoringFailure(AiService service, String reason) {
        return service.isAiFailClosed() ? ScoreResult.unresolved("SCORE_FAILED", reason)
                : ScoreResult.unresolved("NEEDS_REVIEW", reason + "，需人工核实");
    }

    public static ScoreResult parseAiScoreResponse(String rawReply, int minScore, String fallbackGreeting) {
        int threshold = clampScore(minScore, 40, 95);
        if (rawReply == null || rawReply.isBlank()) {
            return ScoreResult.unresolved("SCORE_FAILED", "AI 未返回评分");
        }
        String trimmed = rawReply.trim();
        if (trimmed.matches("(?is)^[*`'\"\\s]*false([:：\\s].*)?$")) {
            String detail = trimmed.replaceFirst("(?is)^[*`'\"\\s]*false[*`'\"\\s]*[:：]?\\s*", "").trim();
            return ScoreResult.unresolved("SKIP_AI_REJECT", detail.isEmpty() ? "AI判定与简历不符" : detail);
        }
        if (trimmed.startsWith("```") && trimmed.endsWith("```") && trimmed.length() >= 6) {
            trimmed = trimmed.substring(3, trimmed.length() - 3).replaceFirst("(?i)^json", "").trim();
        }
        var invalid = ScoreResult.unresolved("SCORE_FAILED", "AI 评分格式无效，需重新评分");
        if (trimmed.startsWith("{")) {
            try {
                var obj = SCORES.readTree(trimmed);
                var value = obj.path("score");
                if (!value.isIntegralNumber() || !value.canConvertToInt()
                        || value.intValue() < 0 || value.intValue() > 100
                        || (obj.has("reject") && !obj.get("reject").isBoolean())) return invalid;
                int score = value.intValue();
                boolean matched = !obj.path("reject").asBoolean() && score >= threshold;
                String evidence = obj.path("matchedEvidence").asText("").trim();
                String risk = obj.path("riskReason").asText("").trim();
                String greeting = obj.path("greeting").asText("").trim();
                if (greeting.isEmpty()) greeting = fallbackGreeting;
                return new ScoreResult(score, matched ? "MATCH" : "SKIP_AI", evidence, risk, matched ? greeting : null);
            } catch (JsonProcessingException e) {
                return invalid;
            }
        }
        Matcher numMatcher = SCORE_NUMBER_FALLBACK.matcher(trimmed);
        if (numMatcher.matches()) {
            int score = Integer.parseInt(numMatcher.group(1));
            if (score > 100) return invalid;
            boolean matched = score >= threshold;
            return new ScoreResult(score, matched ? "MATCH" : "SKIP_AI", "",
                    matched ? "" : "AI评分低于门槛(" + score + "<" + threshold + ")", matched ? fallbackGreeting : null);
        }
        if (trimmed.startsWith("不匹配") || trimmed.startsWith("不符合")) {
            return ScoreResult.unresolved("SKIP_AI_REJECT", trimmed);
        }
        return invalid;
    }

    /**
     * 供猎聘 / 51job / 智联等平台调用的 AI 评分判定。
     */
    public static ScoreResult evaluateAiScore(
            AiService aiService,
            String resumeText,
            String company,
            String jobTitle,
            String salary,
            String jobDesc,
            String keyword,
            int minScore
    ) {
        return scoreJobWithAi(aiService, resumeText, company, jobTitle, salary, jobDesc, keyword, null, minScore, false);
    }

    /** 兼容旧调用签名（默认 70 分门槛）。 */
    public static MatchResult evaluateAiMatch(
            AiService aiService,
            String company,
            String jobTitle,
            String salary,
            String jobDesc,
            String keyword
    ) {
        ScoreResult res = evaluateAiScore(aiService, null, company, jobTitle, salary, jobDesc, keyword, DEFAULT_MIN_SCORE);
        String reason = res.matched()
                ? (res.matchedEvidence().isEmpty() ? "匹配分 " + res.score() : res.matchedEvidence())
                : (res.riskReason().isEmpty() ? "匹配分 " + res.score() + " 低于阈值" : res.riskReason());
        return new MatchResult(res.matched(), reason);
    }

    public static MatchResult parseAiMatchReply(String reply) {
        if (reply == null || reply.isBlank()) {
            return new MatchResult(true, "AI空响应");
        }
        String trimmed = reply.trim();
        if (trimmed.matches("(?is)^[*`'\"\\s]*false([:：\\s].*)?$")) {
            String detail = trimmed.replaceFirst("(?is)^[*`'\"\\s]*false[*`'\"\\s]*[:：]?\\s*", "").trim();
            return new MatchResult(false, detail.isEmpty() ? "AI判定与简历不符" : detail);
        }
        if (trimmed.startsWith("不匹配") || trimmed.startsWith("不符合")) {
            return new MatchResult(false, trimmed);
        }
        return new MatchResult(true, trimmed);
    }


    private static int clampScore(int val, int min, int max) {
        return Math.max(min, Math.min(max, val));
    }

    private static String stripNegatedOutsourcing(String text) {
        return NEGATED_OUTSOURCING.matcher(text).replaceAll(" ");
    }

    private static boolean isShortAsciiToken(String term) {
        return term.length() <= 2 && term.matches("[A-Za-z0-9]+");
    }
}
