package com.getjobs.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.getjobs.worker.common.DeliverySafetyGuard;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ResumeMatchServiceTest {

    @Test
    void manualSelectionIsExplicitAndNoAiRowsAreNotTreatedAsAiMatches() {
        String revision = "a".repeat(64);
        Map<String, Object> body = new HashMap<>();
        body.put("manual", true);
        body.put("candidateIds", List.of(7L));
        body.put("expectedGreetings", Map.of("7", ""));
        body.put("expectedReviews", Map.of("7", revision));
        assertDoesNotThrow(() -> DeliverySelection.parse(body));

        var service = new ResumeMatchService(null, null, null, null, null, null, null, new ObjectMapper());
        var noAi = new com.getjobs.application.entity.JobMatchCandidateEntity();
        noAi.setDelivered(0);
        noAi.setDecision("NO_AI");
        assertTrue(service.isManualReviewCandidate(noAi));
        for (String state : List.of("SKIP_AI", "MATCH", "SKIP_CLOSED", "SCORE_FAILED", "MISSING_INFO", "NEEDS_REVIEW")) {
            noAi.setDecision(state);
            assertFalse(service.isManualReviewCandidate(noAi), state);
        }
        for (Object invalid : List.of("true", "false", 1, 0)) {
            body.put("manual", invalid);
            assertThrows(IllegalArgumentException.class, () -> DeliverySelection.parse(body));
        }
        body.put("manual", null);
        assertThrows(IllegalArgumentException.class, () -> DeliverySelection.parse(body));
    }

    @Test
    void pacePresetsApplyExpectedDelaysAndCaps() {
        DeliverySafetyGuard safe = DeliverySafetyGuard.fromPreset("conservative", null);
        assertEquals(15, safe.getMaxPerRun());
        assertEquals(12, safe.getMaxPerHour());
        assertEquals(14, safe.getMinDelaySeconds());
        assertEquals(28, safe.getMaxDelaySeconds());
        assertEquals(2, safe.getMaxConsecutiveErrors());

        DeliverySafetyGuard balanced = DeliverySafetyGuard.fromPreset("unknown", null);
        assertEquals(30, balanced.getMaxPerRun());
        assertEquals(20, balanced.getMaxPerHour());
        assertEquals(8, balanced.getMinDelaySeconds());

        DeliverySafetyGuard fastCapped = DeliverySafetyGuard.fromPreset("fast", 10);
        assertEquals(10, fastCapped.getMaxPerRun());
        assertEquals(10, fastCapped.getMaxPerHour());
        assertEquals(4, fastCapped.getMinDelaySeconds());
        assertEquals(10, fastCapped.getMaxDelaySeconds());
    }

    @Test
    void multiResumeOverlapRoutesToBestMatchingTrack() {
        String medResume = "目标岗位：医疗信息化实施工程师。熟悉医院 HIS、LIS、EMR 电子病历接口对接，HL7/WebService，SQL Server 数据迁移与驻场交付。";
        String pyResume = "目标岗位：Python 后端与 AI 应用开发。熟悉 Python、FastAPI、PostgreSQL、Docker、RAG、LangChain、DeepSeek API 与自动化 RPA。";

        String medJd = "招聘医疗信息化实施顾问，负责三甲医院 HIS/EMR 系统上线、SQL 接口调试与临床培训。";
        String pyJd = "招聘 Python 后端开发工程师，负责 FastAPI 微服务与 RAG 大模型 Agent 应用落地，熟悉 Docker。";

        int medOnMed = ResumeMatchService.computeOverlapScore(medResume, "医疗信息化实施", medJd);
        int pyOnMed = ResumeMatchService.computeOverlapScore(pyResume, "Python后端", medJd);
        assertTrue(medOnMed > pyOnMed, "医疗岗位应优先命中医疗实施简历: med=" + medOnMed + " py=" + pyOnMed);

        int pyOnPy = ResumeMatchService.computeOverlapScore(pyResume, "Python后端", pyJd);
        int medOnPy = ResumeMatchService.computeOverlapScore(medResume, "医疗信息化实施", pyJd);
        assertTrue(pyOnPy > medOnPy, "FastAPI/AI岗位应优先命中Python简历: py=" + pyOnPy + " med=" + medOnPy);
    }

    @Test
    void platformJobUrlAllowlistBlocksUnsafeOrCrossDomainLinks() {
        assertTrue(ResumeMatchService.isAllowedPlatformJobUrl("boss", "https://www.zhipin.com/job_detail/abc.html"));
        assertTrue(ResumeMatchService.isAllowedPlatformJobUrl("liepin", "https://www.liepin.com/job/123456.shtml"));
        assertTrue(ResumeMatchService.isAllowedPlatformJobUrl("51job", "https://jobs.51job.com/shanghai/999.html"));
        assertTrue(ResumeMatchService.isAllowedPlatformJobUrl("zhilian", "https://www.zhaopin.com/jobdetail/xyz.htm"));

        assertFalse(ResumeMatchService.isAllowedPlatformJobUrl("boss", "http://www.zhipin.com/job_detail/abc.html"));
        assertFalse(ResumeMatchService.isAllowedPlatformJobUrl("boss", "https://www.liepin.com/job/123456.shtml"));
        assertFalse(ResumeMatchService.isAllowedPlatformJobUrl("liepin", "https://evil.com/?u=liepin.com"));
        assertFalse(ResumeMatchService.isAllowedPlatformJobUrl("51job", "file:///etc/passwd"));
        assertFalse(ResumeMatchService.isAllowedPlatformJobUrl("zhilian", ""));
    }

    @Test
    void parseInsightsJsonSupportsFencedJsonAndTextArrays() {
        String raw = """
                ```json
                {
                  "greetingDraft": "您好，我有3年Python/FastAPI业务系统开发与医疗数据接口落地经验，期待沟通。",
                  "missingSkills": ["高并发Kafka经验偏弱，可重点讲异步队列实践"],
                  "interviewTips": ["1. FastAPI 异步性能优化", "2. 数据库慢查询排查", "3. 线上稳定性复盘"]
                }
                ```
                """;
        Map<String, String> ok = ResumeMatchService.parseInsightsJson(raw, new ObjectMapper());
        assertTrue(ok.get("greetingDraft").contains("FastAPI"));
        assertTrue(ok.get("missingSkills").contains("Kafka"));
        assertTrue(ok.get("interviewTips").contains("1. FastAPI"));
        assertTrue(ok.get("interviewTips").contains("3. 线上稳定性复盘"));
    }

    @Test
    void invalidInsightsCannotFabricateAGreetingOrErasePreviousAdvice() {
        var mapper = new ObjectMapper();
        String valid = "{\"greetingDraft\":\"问候\",\"missingSkills\":\"待核实\",\"interviewTips\":\"项目\"}";
        for (String invalid : new String[] {null, "", "not-json", "{}", "{\"greetingDraft\":\"仅话术\"}",
                valid + " trailing", valid + valid, valid.replace("问候", " "),
                valid.replace("问候", "\u00a0"), valid.replace("待核实", "\ufeff"),
                valid.replace("\"项目\"", "[\"项目\",\"\u200b\"]"),
                valid.replace("{", "{\"greetingDraft\":\"冲突\","),
                valid.replace("\"项目\"", "[]"), valid.replace("\"待核实\"", "[\"   \"]"),
                valid.replace("\"问候\"", "null"), valid.replace("\"问候\"", "{}"),
                valid.replace("\"项目\"", "[\"项目\",12]"), valid.replace("问候", "长".repeat(601)),
                valid.replace("待核实", "长".repeat(601)), valid.replace("项目", "长".repeat(801))}) {
            assertThrows(IllegalStateException.class, () -> ResumeMatchService.parseInsightsJson(invalid, mapper));
        }
    }
}
