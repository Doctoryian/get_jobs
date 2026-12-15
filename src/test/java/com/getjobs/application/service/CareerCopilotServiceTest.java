package com.getjobs.application.service;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CareerCopilotServiceTest {

    private static class StubConfigStore implements AppConfigStore {
        private final Map<String, String> kv = new HashMap<>();
        @Override public String getConfigValue(String key) { return kv.get(key); }
        @Override public boolean updateConfig(String key, String value) { kv.put(key, value); return true; }
        @Override public Map<String, String> getAiConfigs() { return Map.of(); }
        @Override public String getActiveAiProvider() { return "deepseek"; }
        @Override public Map<String, String> readScopedAiConfig(String providerKey) { return Map.of(); }
    }

    @Test
    @SuppressWarnings("unchecked")
    void parsesStructuredTailorAndHrRepliesAndInterviewEvaluation() {
        String tailorJson = """
                ```json
                {
                  "matchedHighlights": ["4年医疗信息化与FastAPI开发经验"],
                  "tailoredBullets": [{"section": "HIS接口平台", "beforeHint": "负责接口开发", "rewritten": "主导医院HIS与LIS数据互通网关落地"}],
                  "honestGaps": ["大型K8s集群运维经验偏弱"],
                  "atsKeywords": ["FastAPI", "PostgreSQL", "HL7"],
                  "cautionNote": "投递前请核对所有指标真实性"
                }
                ```
                """;
        Map<String, Object> tailor = CareerCopilotService.parseTailorResponse(tailorJson, null);
        assertEquals(List.of("4年医疗信息化与FastAPI开发经验"), tailor.get("matchedHighlights"));
        assertEquals(1, ((List<?>) tailor.get("tailoredBullets")).size());
        assertEquals(List.of("FastAPI", "PostgreSQL", "HL7"), tailor.get("atsKeywords"));

        String hrJson = """
                {
                  "replies": [
                    {"style": "务实稳重", "tag": "通用", "content": "您好，期望薪资在22-26K区间，具体可结合岗位职责与福利综合沟通。", "tip": "留有弹性空间"},
                    {"style": "突出技术亮点", "tag": "强背书", "content": "您好，我有4年核心业务系统落地经验，很看重团队技术方向，方便约面详聊。", "tip": "把话题引向技术匹配"}
                  ]
                }
                """;
        Map<String, Object> hr = CareerCopilotService.parseHrReplyResponse(hrJson, "期望薪资多少？");
        List<Map<String, String>> replies = (List<Map<String, String>>) hr.get("replies");
        assertEquals(2, replies.size());
        assertEquals("务实稳重", replies.get(0).get("style"));

        String evalJson = """
                {
                  "score": 84,
                  "level": "良好",
                  "strengths": ["背景清晰"],
                  "weaknesses": ["缺少量化结果"],
                  "starCheck": {"situation": true, "task": true, "action": true, "result": false},
                  "improvedAnswer": "在项目中我主导完成了接口重构，将平均响应时间降低了40%。"
                }
                """;
        Map<String, Object> eval = CareerCopilotService.parseEvaluateAnswerResponse(evalJson);
        assertEquals(84, eval.get("score"));
        Map<String, Boolean> star = (Map<String, Boolean>) eval.get("starCheck");
        assertTrue(star.get("situation"));
        assertFalse(star.get("result"));
    }

    @Test
    void invalidProviderOutputCannotBecomeARealAnswerOrScore() {
        for (String raw : List.of("not-json", "{}", "{\"error\":\"mock failure\"}", "  ")) {
            assertThrows(IllegalStateException.class, () -> CareerCopilotService.parseEvaluateAnswerResponse(raw));
            assertThrows(IllegalStateException.class, () -> CareerCopilotService.parseHrReplyResponse(raw, "问候"));
            assertThrows(IllegalStateException.class, () -> CareerCopilotService.parseInterviewQuestionsResponse(raw, null));
            assertThrows(IllegalStateException.class, () -> CareerCopilotService.parseTailorResponse(raw, null));
        }
        for (String score : List.of("null", "true", "\"72\"", "90.5", "-1", "101")) {
            assertThrows(IllegalStateException.class,
                    () -> CareerCopilotService.parseEvaluateAnswerResponse("{\"score\":" + score + "}"));
        }
        for (int score : List.of(0, 100)) {
            var actual = CareerCopilotService.parseEvaluateAnswerResponse("{\"score\":" + score + ",\"starCheck\":{}}");
            assertEquals(score, actual.get("score"));
            assertEquals(Map.of(), actual.get("starCheck"), "没有证据的 STAR 项不表示已通过或未通过");
        }
        assertThrows(IllegalStateException.class,
                () -> CareerCopilotService.parseHrReplyResponse("{\"replies\":[{\"content\":false}]}", "问候"));
        assertThrows(IllegalStateException.class,
                () -> CareerCopilotService.parseInterviewQuestionsResponse("{\"questions\":[{\"question\":{}}]}", null));
    }

    @Test
    void aiServiceRetryableStatusAndScoreCacheAndFailClosedDefault() {
        assertTrue(AiService.isRetryableStatus(429));
        assertTrue(AiService.isRetryableStatus(500));
        assertTrue(AiService.isRetryableStatus(502));
        assertTrue(AiService.isRetryableStatus(503));
        assertTrue(AiService.isRetryableStatus(504));
        assertFalse(AiService.isRetryableStatus(200));
        assertFalse(AiService.isRetryableStatus(400));
        assertFalse(AiService.isRetryableStatus(401));
        assertFalse(AiService.isRetryableStatus(404));

        StubConfigStore store = new StubConfigStore();
        AiService ai = new AiService(store, null);
        // 默认开启保守跳过
        assertTrue(ai.isAiFailClosed());
        store.updateConfig(AccountRiskService.KEY_AI_FAIL_CLOSED, "false");
        assertFalse(ai.isAiFailClosed());

        String key = AiService.sha256Hex("resume|comp|title");
        assertNull(ai.getCachedScoreReply(key));
        ai.putCachedScoreReply(key, "{\"score\":88}");
        assertEquals("{\"score\":88}", ai.getCachedScoreReply(key));

        Map<String, Object> stats = ai.getRuntimeStats();
        assertEquals(1L, stats.get("scoreCacheHits"));
        assertEquals(1L, stats.get("scoreCacheMisses"));
        assertEquals(50.0, stats.get("scoreCacheHitRate"));
    }
}
