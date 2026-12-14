package com.getjobs.application.service;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.worker.common.JobRelevanceFilter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 交互式 AI 求职助理核心服务（v2.4.0）：
 * 1. 单岗定向改简历（强零编造护栏：仅重组与量化真实简历事实，绝不虚构项目或年限）；
 * 2. HR 高情商 3 风格回复起草器（务实稳重 / 突出技术亮点 / 高情商谈薪推进）；
 * 3. AI 模拟面试官（针对 JD 与薄弱项生成 5 道追问题 + STAR 法则回答评分与示范改进）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CareerCopilotService {

    private final AiService aiService;
    private final ResumeMatchService resumeMatchService;

    private record JobContext(String company, String jobTitle, String salary, String jdText, String resumeLabel, String resumeText) {}

    /** 模式 1：单岗定向改简历（零编造护栏）。 */
    public Map<String, Object> tailorResume(Long candidateId, String company, String jobTitle, String jdText) {
        JobContext ctx = resolveContext(candidateId, company, jobTitle, jdText, true);
        String prompt = """
                你是严谨的中文技术简历顾问。请严格依据【候选人真实简历】与【目标岗位 JD】，做单岗定向优化建议。
                【绝对铁律】：严禁编造任何简历中不存在的公司、项目、技术栈、头衔或数据指标！只能重排重点、对齐 JD 术语、提醒候选人补齐自己做过的量化数据（用【请补充实际指标】占位）。

                【候选人真实简历（版本：%s）】：
                %s

                【目标岗位】：
                公司：%s | 岗位：%s | 薪资：%s
                岗位描述：
                %s

                请只输出一个合法 JSON 对象（不要 markdown 代码块），结构如下：
                {
                  "matchedHighlights": ["3-4条真实经历中与该JD最契合的硬核亮点"],
                  "tailoredBullets": [
                    {"section": "项目/经历模块名", "beforeHint": "原简历侧重点", "rewritten": "针对该JD重写后的1-2句STAR表述（绝不编造）"}
                  ],
                  "honestGaps": ["2-3条真实存在的技能/背景差距及诚实应对建议"],
                  "atsKeywords": ["6-10个建议在简历中自然呼应的JD核心关键词（仅限简历已涉及或强相关方向）"],
                  "cautionNote": "1句核对提醒，提示投递前人工复核所有数据真实性"
                }
                """.formatted(
                ctx.resumeLabel(),
                truncate(ctx.resumeText(), 2400),
                safe(ctx.company(), "目标公司"),
                safe(ctx.jobTitle(), "目标岗位"),
                safe(ctx.salary(), "面议"),
                truncate(JobRelevanceFilter.sanitizeJdText(ctx.jdText(), 1800), 1800)
        );

        String raw = aiService.sendRequest(prompt);
        Map<String, Object> result = parseTailorResponse(raw, ctx);
        result.put("targetCompany", ctx.company());
        result.put("targetTitle", ctx.jobTitle());
        result.put("resumeLabel", ctx.resumeLabel());
        JobRelevanceFilter.JobTags tags = JobRelevanceFilter.extractJobTags(ctx.company(), ctx.jobTitle(), ctx.jdText());
        result.put("benefitTags", tags.benefitTags());
        result.put("redFlagTags", tags.redFlagTags());
        return result;
    }

    /** 模式 2：HR 高情商 3 风格回复起草器。 */
    public Map<String, Object> draftHrReplies(Long candidateId, String company, String jobTitle, String jdText, String hrMessage, String intent) {
        if (hrMessage == null || hrMessage.isBlank()) {
            throw new IllegalArgumentException("请粘贴 HR 发来的消息内容");
        }
        JobContext ctx = resolveContext(candidateId, company, jobTitle, jdText, false);
        String prompt = """
                你是懂国内招聘语境的高情商求职沟通顾问。候选人刚收到 HR / 招聘负责人的消息，请结合真实简历与岗位上下文，起草 3 种不同风格、可直接复制发送的中文回复。
                【原则】：真诚自然不油腻、不卑不亢、每条控制在 60-140 字、严禁编造简历里没有的经历或薪资承诺。

                【候选人真实简历】：
                %s

                【目标岗位】：公司：%s | 岗位：%s | 薪资：%s
                【补充背景/诉求】：%s
                【HR 发来的原话】：
                %s

                请只输出一个合法 JSON 对象（不要 markdown 代码块），结构如下：
                {
                  "replies": [
                    {"style": "务实稳重", "tag": "通用稳妥", "content": "...", "tip": "适用场景与注意点（25字内）"},
                    {"style": "突出技术亮点", "tag": "强背书拉好感", "content": "...", "tip": "适用场景与注意点（25字内）"},
                    {"style": "高情商谈薪/推进", "tag": "掌握主动权", "content": "...", "tip": "适用场景与注意点（25字内）"}
                  ]
                }
                """.formatted(
                truncate(ctx.resumeText(), 1800),
                safe(ctx.company(), "目标公司"),
                safe(ctx.jobTitle(), "目标岗位"),
                safe(ctx.salary(), "未标注"),
                safe(intent, "正常推进面试沟通"),
                truncate(hrMessage.trim(), 1000)
        );

        String raw = aiService.sendRequest(prompt);
        Map<String, Object> result = parseHrReplyResponse(raw, hrMessage);
        result.put("targetCompany", ctx.company());
        result.put("targetTitle", ctx.jobTitle());
        return result;
    }

    /** 模式 3A：基于 JD 与真实简历生成 5 道针对性模拟面试题。 */
    public Map<String, Object> generateMockInterviewQuestions(Long candidateId, String company, String jobTitle, String jdText) {
        JobContext ctx = resolveContext(candidateId, company, jobTitle, jdText, true);
        String prompt = """
                你是该岗位的资深技术面试官。请对照【候选人真实简历】与【目标岗位 JD】，设计 5 道最有区分度的真实面试题（覆盖：1道项目深挖、2道核心技术/架构题、1道薄弱点/场景排查题、1道业务协作/反问沟通题）。

                【候选人真实简历】：
                %s

                【目标岗位】：公司：%s | 岗位：%s
                【岗位描述】：
                %s

                请只输出一个合法 JSON 对象（不要 markdown 代码块），结构如下：
                {
                  "questions": [
                    {"id": 1, "category": "项目深挖", "question": "具体面试问题", "intent": "面试官考察意图（25字内）", "keyPoints": ["答题关键点1", "答题关键点2"]}
                  ]
                }
                """.formatted(
                truncate(ctx.resumeText(), 2200),
                safe(ctx.company(), "目标公司"),
                safe(ctx.jobTitle(), "目标岗位"),
                truncate(JobRelevanceFilter.sanitizeJdText(ctx.jdText(), 1600), 1600)
        );

        String raw = aiService.sendRequest(prompt);
        Map<String, Object> result = parseInterviewQuestionsResponse(raw, ctx);
        result.put("targetCompany", ctx.company());
        result.put("targetTitle", ctx.jobTitle());
        result.put("resumeLabel", ctx.resumeLabel());
        return result;
    }

    /** 模式 3B：对用户的模拟面试回答按 STAR 法则评分与示范改进。 */
    public Map<String, Object> evaluateMockAnswer(Long candidateId, String company, String jobTitle, String question, String answer) {
        if (question == null || question.isBlank() || answer == null || answer.isBlank()) {
            throw new IllegalArgumentException("面试题目与你的回答均不能为空");
        }
        JobContext ctx = resolveContext(candidateId, company, jobTitle, "", false);
        String prompt = """
                你是严格的资深技术面试官。请按 STAR 法则（情境/任务/行动/结果）与岗位匹配度，客观评价候选人的面试回答，并给出更清晰有力的示范改进版（严禁编造候选人未提及的虚构项目数据）。

                【目标岗位】：公司：%s | 岗位：%s
                【面试题目】：%s
                【候选人回答】：%s

                请只输出一个合法 JSON 对象（不要 markdown 代码块），结构如下：
                {
                  "score": 0到100整数,
                  "level": "优秀 / 良好 / 待提升 / 需重构",
                  "strengths": ["回答亮点1", "回答亮点2"],
                  "weaknesses": ["扣分点或逻辑漏洞1", "扣分点2"],
                  "starCheck": {"situation": true, "task": true, "action": true, "result": false},
                  "improvedAnswer": "150-240字结构更清晰、突出个人主导贡献与量化结果的示范回答"
                }
                """.formatted(
                safe(ctx.company(), "目标公司"),
                safe(ctx.jobTitle(), "目标岗位"),
                truncate(question.trim(), 500),
                truncate(answer.trim(), 2000)
        );

        String raw = aiService.sendRequest(prompt);
        return parseEvaluateAnswerResponse(raw);
    }

    // ==================== 上下文加载与容错 JSON 解析 ====================

    private JobContext resolveContext(Long candidateId, String company, String jobTitle, String jdText, boolean requireJdOrCandidate) {
        String c = company != null ? company.trim() : "";
        String t = jobTitle != null ? jobTitle.trim() : "";
        String s = "";
        String jd = jdText != null ? jdText.trim() : "";
        String keyword = "";

        if (candidateId != null) {
            JobMatchCandidateEntity entity = resumeMatchService.findCandidateById(candidateId);
            if (entity != null) {
                if (c.isEmpty()) c = safe(entity.getCompanyName(), "");
                if (t.isEmpty()) t = safe(entity.getJobName(), "");
                s = safe(entity.getSalary(), "");
                if (jd.isEmpty()) jd = safe(entity.getJdSummary(), "");
                keyword = safe(entity.getKeyword(), "");
            }
        }
        if (requireJdOrCandidate && t.isEmpty() && jd.isEmpty()) {
            throw new IllegalArgumentException("请先选择一个候选岗位，或输入目标岗位名称与 JD 描述");
        }
        ResumeMatchService.SelectedResume selected = resumeMatchService.selectBestResumeForJob(
                t, jd, keyword, ResumeMatchService.ResumeUse.GENERAL);
        String resumeText = selected.text();
        if (resumeText == null || resumeText.isBlank()) {
            throw new IllegalStateException("请先在「简历导入与核对」导入简历，或在「AI 与微信通知」填写个人简介。");
        }
        return new JobContext(c, t, s, jd, selected.label(), resumeText);
    }

    public static Map<String, Object> parseTailorResponse(String raw, JobContext ctx) {
        Map<String, Object> out = new LinkedHashMap<>();
        JSONObject obj = extractJson(raw);
        if (obj != null) {
            out.put("matchedHighlights", readStringList(obj.optJSONArray("matchedHighlights")));
            List<Map<String, String>> bullets = new ArrayList<>();
            JSONArray arr = obj.optJSONArray("tailoredBullets");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject b = arr.optJSONObject(i);
                    if (b == null) continue;
                    Map<String, String> item = new LinkedHashMap<>();
                    item.put("section", b.optString("section", "核心项目经历"));
                    item.put("beforeHint", b.optString("beforeHint", ""));
                    item.put("rewritten", b.optString("rewritten", ""));
                    if (!item.get("rewritten").isBlank()) bullets.add(item);
                }
            }
            out.put("tailoredBullets", bullets);
            out.put("honestGaps", readStringList(obj.optJSONArray("honestGaps")));
            out.put("atsKeywords", readStringList(obj.optJSONArray("atsKeywords")));
            out.put("cautionNote", obj.optString("cautionNote", "投递前请逐条核对重写内容中的时间、角色与量化指标，确保 100% 真实可经面试深挖。"));
            return out;
        }
        out.put("matchedHighlights", List.of("已结合简历与「" + safe(ctx != null ? ctx.jobTitle() : "", "目标岗位") + "」完成对比，建议将最相关项目置顶。"));
        out.put("tailoredBullets", List.of(Map.of(
                "section", "建议优化方向",
                "beforeHint", "原始经历描述",
                "rewritten", raw != null && !raw.isBlank() ? truncate(raw.trim(), 500) : "请围绕 JD 高频核心技能重组项目成果，补充真实可验证的性能/效率指标。"
        )));
        out.put("honestGaps", List.of("请逐条核对 JD 任职要求中的必备项，对暂缺方向提前准备迁移学习思路。"));
        out.put("atsKeywords", List.of());
        out.put("cautionNote", "严禁虚构经历，所有指标请以本人真实项目记录为准。");
        return out;
    }

    public static Map<String, Object> parseHrReplyResponse(String raw, String hrMessage) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, String>> replies = new ArrayList<>();
        JSONObject obj = extractJson(raw);
        if (obj != null && obj.optJSONArray("replies") != null) {
            JSONArray arr = obj.optJSONArray("replies");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject r = arr.optJSONObject(i);
                if (r == null) continue;
                String content = r.optString("content", "").trim();
                if (content.isEmpty()) continue;
                Map<String, String> item = new LinkedHashMap<>();
                item.put("style", r.optString("style", "推荐回复 " + (i + 1)));
                item.put("tag", r.optString("tag", "可直接发送"));
                item.put("content", content);
                item.put("tip", r.optString("tip", ""));
                replies.add(item);
            }
        }
        if (replies.isEmpty()) {
            replies.add(Map.of(
                    "style", "务实稳重",
                    "tag", "通用稳妥",
                    "content", raw != null && !raw.isBlank()
                            ? truncate(raw.trim(), 220)
                            : "您好！感谢您的消息，我对这个岗位很感兴趣，我的履历与岗位核心职责较匹配，方便的话随时可以约时间详细交流。",
                    "tip", "真诚简洁，适合首次回应 HR"
            ));
        }
        out.put("replies", replies);
        return out;
    }

    public static Map<String, Object> parseInterviewQuestionsResponse(String raw, JobContext ctx) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> questions = new ArrayList<>();
        JSONObject obj = extractJson(raw);
        if (obj != null && obj.optJSONArray("questions") != null) {
            JSONArray arr = obj.optJSONArray("questions");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject q = arr.optJSONObject(i);
                if (q == null) continue;
                String text = q.optString("question", "").trim();
                if (text.isEmpty()) continue;
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", q.optInt("id", i + 1));
                item.put("category", q.optString("category", "综合考察"));
                item.put("question", text);
                item.put("intent", q.optString("intent", "考察实战落地能力"));
                item.put("keyPoints", readStringList(q.optJSONArray("keyPoints")));
                questions.add(item);
            }
        }
        if (questions.isEmpty()) {
            String job = safe(ctx != null ? ctx.jobTitle() : "", "该岗位");
            questions.add(Map.of(
                    "id", 1,
                    "category", "项目深挖",
                    "question", "请挑一个你最有代表性的项目，讲讲你在其中的核心架构决策、遇到的最大瓶颈以及最终如何量化验证结果？",
                    "intent", "考察 " + job + " 的真实落地深度",
                    "keyPoints", List.of("交代背景与个人职责", "说明技术方案权衡", "给出可验证结果")
            ));
        }
        out.put("questions", questions);
        return out;
    }

    public static Map<String, Object> parseEvaluateAnswerResponse(String raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        JSONObject obj = extractJson(raw);
        if (obj != null) {
            int score = Math.max(0, Math.min(100, obj.optInt("score", 72)));
            out.put("score", score);
            out.put("level", obj.optString("level", score >= 85 ? "优秀" : (score >= 70 ? "良好" : "待提升")));
            out.put("strengths", readStringList(obj.optJSONArray("strengths")));
            out.put("weaknesses", readStringList(obj.optJSONArray("weaknesses")));
            JSONObject star = obj.optJSONObject("starCheck");
            Map<String, Boolean> starMap = new LinkedHashMap<>();
            starMap.put("situation", star != null && star.optBoolean("situation", true));
            starMap.put("task", star != null && star.optBoolean("task", true));
            starMap.put("action", star != null && star.optBoolean("action", true));
            starMap.put("result", star != null && star.optBoolean("result", false));
            out.put("starCheck", starMap);
            out.put("improvedAnswer", obj.optString("improvedAnswer", ""));
            return out;
        }
        out.put("score", 72);
        out.put("level", "良好");
        out.put("strengths", List.of("回答切题，表达清晰"));
        out.put("weaknesses", List.of("建议补充更明确的个人核心动作与量化业务结果"));
        out.put("starCheck", Map.of("situation", true, "task", true, "action", true, "result", false));
        out.put("improvedAnswer", raw != null ? truncate(raw.trim(), 400) : "");
        return out;
    }

    private static JSONObject extractJson(String raw) {
        if (raw == null || raw.isBlank()) return null;
        int s = raw.indexOf('{');
        int e = raw.lastIndexOf('}');
        if (s >= 0 && e > s) {
            try {
                return new JSONObject(raw.substring(s, e + 1));
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    private static List<String> readStringList(JSONArray arr) {
        List<String> list = new ArrayList<>();
        if (arr == null) return list;
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "").trim();
            if (!s.isEmpty()) list.add(s);
        }
        return list;
    }

    private static String safe(String v, String fallback) {
        return (v == null || v.isBlank()) ? fallback : v.trim();
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }
}
