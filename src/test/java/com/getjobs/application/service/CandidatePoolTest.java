package com.getjobs.application.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.getjobs.application.controller.ResumeMatchController;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.mapper.JobMatchCandidateMapper;
import com.getjobs.application.resume.ResumeImportData;
import com.getjobs.application.resume.ResumeImportStore;
import com.getjobs.worker.common.JobRelevanceFilter;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CandidatePoolTest {
    private JobMatchCandidateMapper mapper;
    private ResumeMatchService service;
    private MockMvc http;

    @BeforeEach
    void setUp(@TempDir Path temp) {
        var db = new DriverManagerDataSource("jdbc:sqlite:" + temp.resolve("pool.db"));
        connect(db);
    }

    private void connect(DriverManagerDataSource db) {
        var config = new MybatisConfiguration();
        config.setEnvironment(new Environment("test", new JdbcTransactionFactory(), db));
        config.addMapper(JobMatchCandidateMapper.class);
        var sessions = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(config));
        mapper = sessions.getMapper(JobMatchCandidateMapper.class);
        service = new ResumeMatchService(mapper, null, null, null, null, null, null, new ObjectMapper());
        service.ensureCandidateTable();
        http = MockMvcBuilders.standaloneSetup(new ResumeMatchController(service, null)).build();
    }

    private static JobMatchCandidateEntity job(String platform, String city, String url) {
        var job = new JobMatchCandidateEntity();
        job.setPlatform(platform);
        job.setCompanyName("示例公司");
        job.setJobName("数据分析师");
        job.setLocation(city);
        job.setJobUrl(url);
        job.setScore(88);
        job.setDecision("MATCH");
        job.setDelivered(0);
        job.setBenefitTags("");
        job.setRedFlagTags("");
        job.setJdSummary("数据建模与 SQL 分析");
        return job;
    }

    @Test
    void separatesLocationsAndNeverTransfersAnApplicationByTitle() {
        var sh = service.recordCandidate(job("liepin", "上海", null));
        assertNotNull(sh);
        var bj = service.recordCandidate(job("liepin", "北京", null));
        assertNotEquals(sh.getId(), bj.getId());
        assertEquals(bj.getId(), service.recordCandidate(job("liepin", "北京", null)).getId());
        service.markDeliveredById(sh.getId());
        assertEquals(0, mapper.selectById(bj.getId()).getDelivered());
        assertEquals("上海", mapper.selectById(sh.getId()).getLocation());
    }

    @Test
    void postingIdsBeatNamesAndTrackingParametersAcrossFourPlatforms() {
        var urls = Map.of("boss", "https://www.zhipin.com/job_detail/a.html?from=1",
                "liepin", "https://www.liepin.com/job/123.shtml?from=1",
                "51job", "https://we.51job.com/pc/jobdetail?jobId=123&from=1",
                "zhilian", "https://www.zhaopin.com/jobdetail/abc.htm?from=1");
        urls.forEach((platform, url) -> {
            var original = service.recordCandidate(job(platform, "上海", url));
            var changed = job(platform, "上海", url.replace("from=1", "from=2"));
            changed.setJobName("资深数据分析师");
            assertEquals(original.getId(), service.recordCandidate(changed).getId(), platform);
            String other = url.replace("123", "456").replace("/a.", "/b.").replace("abc.", "xyz.");
            assertNotEquals(original.getId(), service.recordCandidate(job(platform, "上海", other)).getId(), platform);
        });
        assertEquals(8, mapper.selectCount(null));
    }

    @Test
    void preservesBodyAndTheOriginalTraceAfterLaterRescoring() throws Exception {
        var first = job("boss", "上海", "https://www.zhipin.com/job_detail/a.html");
        first.setJdSummary("职责".repeat(450) + "需要 SQL");
        first.setResumeVersionId("v1");
        first.setResumeLabel("数据方向");
        first.setGreetingDraft("沟通草稿");
        Long id = service.recordCandidate(first).getId();
        assertEquals(first.getJdSummary(), mapper.selectById(id).getJdSummary());
        assertTrue(mapper.selectById(id).getJdSummary().endsWith("需要 SQL"));
        service.markDeliveredById(id);
        var update = job("boss", "上海", first.getJobUrl());
        update.setResumeVersionId("v2");
        update.setGreetingDraft("后续草稿");
        service.recordCandidate(update);
        service.markDeliveredById(id);
        http.perform(get("/api/match/candidates"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].deliveryTrace.day").isNotEmpty())
                .andExpect(jsonPath("$.items[0].deliveryTrace.resumeVersionId").value("v1"))
                .andExpect(jsonPath("$.items[0].deliveryTrace.greetingDraft").value("沟通草稿"))
                .andExpect(jsonPath("$.items[0].deliveryTrace.jdSummary").value(first.getJdSummary()));
    }

    @Test
    void rescoringKeepsTheSavedDraftSeparateFromTheCurrentAction() {
        var first = job("boss", "上海", "https://www.zhipin.com/job_detail/save.html");
        first.setGreetingDraft("初始话术");
        var stale = service.recordCandidate(first);
        Long id = stale.getId();
        var insights = withAi(new AiService(null, null) {
            @Override public String sendRequest(String prompt) {
                return "{\"greetingDraft\":\"诊断稿\",\"missingSkills\":\"差距\",\"interviewTips\":\"追问\"}";
            }
        });
        insights.generateCandidateInsights(id, "初始话术");
        service.updateCandidateGreeting(id, "手写稿", "诊断稿");
        var scan = job("boss", "上海", first.getJobUrl());
        scan.setScore(92);
        scan.setGreetingDraft("本次扫描的话术");
        var current = service.recordCandidate(scan);
        assertEquals(id, current.getId());
        assertTrue(service.markCandidateAction(current));
        var saved = mapper.selectById(id);
        assertEquals(92, saved.getScore());
        assertEquals("手写稿", saved.getGreetingDraft());
        assertEquals("本次扫描的话术", saved.getDeliveryTrace().greetingDraft());
        service.updateCandidateGreeting(id, "", "手写稿");
        service.recordCandidate(scan);
        assertEquals("", mapper.selectById(id).getGreetingDraft());
        assertEquals(1, mapper.updateById(stale));
        var after = mapper.selectById(id);
        assertEquals("", after.getGreetingDraft());
        assertEquals("差距", after.getMissingSkills());
        assertEquals("追问", after.getInterviewTips());
        assertEquals(saved.getDeliveryTrace(), after.getDeliveryTrace());
    }

    @Test
    void upgradesLegacyRowsIdempotentlyWithoutInventingActionDates(@TempDir Path temp) {
        var db = new DriverManagerDataSource("jdbc:sqlite:" + temp.resolve("legacy.db"));
        var sql = new JdbcTemplate(db);
        sql.execute("""
                CREATE TABLE gj_job_match_candidate (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, platform TEXT, keyword TEXT,
                    company_name TEXT, job_name TEXT, salary TEXT, location TEXT,
                    job_url TEXT, encrypt_id TEXT, jd_summary TEXT, score INTEGER,
                    decision TEXT, matched_evidence TEXT, risk_reason TEXT, greeting_draft TEXT,
                    delivered INTEGER, created_at DATETIME, updated_at DATETIME)
                """);
        sql.update("""
                INSERT INTO gj_job_match_candidate
                (id, platform, company_name, job_name, location, job_url, delivered, score, decision, updated_at)
                VALUES (81, 'liepin', '示例公司', '数据分析师', '上海', 'https://www.liepin.com/job/123.shtml',
                    1, 86, 'MATCH', '2025-12-01 10:20:00')
                """);
        connect(db);
        service.ensureCandidateTable();
        var legacy = mapper.selectById(81);
        assertEquals(1, legacy.getDelivered());
        assertNull(legacy.getDeliveryTrace());
        assertEquals("2025-12-01", legacy.getUpdatedAt().toLocalDate().toString());
        var other = service.recordCandidate(job("liepin", "杭州", "https://www.liepin.com/job/124.shtml"));
        assertNotEquals(81L, other.getId());
        assertEquals(0, other.getDelivered());
        var renamed = job("liepin", "上海", legacy.getJobUrl() + "?from=abc");
        renamed.setJobName("数据分析师（高级）");
        var original = service.recordCandidate(renamed);
        assertEquals(81L, original.getId());
        assertEquals("id:123", original.getPostingKey());
        assertFalse(service.markCandidateAction(original));
        assertNull(mapper.selectById(81).getDeliveryTrace());
        assertEquals(2, mapper.selectCount(null));
    }

    @Test
    void doesNotUseUntrustedUrlsOrPartialIdsToClaimAnotherPosting() {
        var old = job("liepin", "厦门", "https://www.liepin.com/job/1234.shtml");
        old.setDelivered(1);
        mapper.insert(old);
        var fresh = service.recordCandidate(job("liepin", "厦门", "https://www.liepin.com/job/123.shtml?jobId=1234"));
        assertEquals("id:123", fresh.getPostingKey());
        assertNotEquals(old.getId(), fresh.getId());
        assertEquals(0, fresh.getDelivered());
        for (String link : List.of("http://www.liepin.com/job/123.shtml", "https://user@www.liepin.com/job/123.shtml",
                "https://www.liepin.com.invalid/job/123.shtml", "https://jobs.51job.com/shanghai/123.html")) {
            assertFalse(ResumeMatchService.isAllowedPlatformJobUrl("liepin", link));
            assertNull(CandidateIdentity.key(job("liepin", null, link), null));
        }
    }

    @Test
    void distinguishesMissingCardSummaryDetailAndTruncation() {
        var row = job("boss", "广州", null);
        row.setJdSummary("");
        assertEquals("MISSING", service.recordCandidate(row).getJdSource());
        var detail = service.recordCandidate(job("boss", "广州", null));
        assertEquals("DETAIL", detail.getJdSource());
        var later = job("boss", "广州", null);
        later.setJdSummary(null);
        assertEquals(detail.getJdSummary(), service.recordCandidate(later).getJdSummary());
        assertEquals("SUMMARY", service.recordCandidate(job("zhilian", "广州", null)).getJdSource());
        assertEquals("CARD", service.recordCandidate(job("51job", "广州", null)).getJdSource());
        var longJob = job("liepin", "广州", null);
        longJob.setJdSummary("数".repeat(4001));
        var clipped = service.recordCandidate(longJob);
        assertEquals("TRUNCATED", clipped.getJdSource());
        assertEquals(4000, clipped.getJdSummary().length());
    }

    @Test
    void upgradesOnlyTheMatchingBatchClickWithoutLosingSnapshot() {
        var first = service.recordCandidate(job("51job", "杭州", "https://jobs.51job.com/hangzhou/123.html"));
        assertFalse(service.confirm51JobReceipt(first));
        assertTrue(service.markCandidateAction(first));
        assertFalse(service.markCandidateAction(first));
        var clicked = first.getDeliveryTrace();
        assertEquals("APPLICATION_CLICK", clicked.kind());
        assertTrue(service.findCandidatesByIds(List.of(first.getId())).isEmpty());
        var update = job("51job", "杭州", first.getJobUrl());
        update.setJdSummary("后续岗位说明");
        update.setResumeLabel("后续材料");
        service.recordCandidate(update);
        first.setPostingKey("id:999");
        assertFalse(service.confirm51JobReceipt(first));
        first.setPostingKey("id:123");
        assertTrue(service.confirm51JobReceipt(first));
        assertFalse(service.confirm51JobReceipt(first));
        var after = mapper.selectById(first.getId()).getDeliveryTrace();
        assertEquals("BATCH_REPORTED", after.kind());
        assertEquals(clicked.day(), after.day());
        assertEquals(clicked.jdSummary(), after.jdSummary());
        assertEquals("", after.resumeLabel());
    }

    @Test
    void filtersBeforeLimitingAndReturnsStablePages() throws Exception {
        var rows = new java.util.ArrayList<JobMatchCandidateEntity>();
        for (int i = 0; i < 301; i++) {
            var row = job("51job", "上海", null);
            row.setCompanyName("示例" + i);
            row.setScore(i < 300 ? 92 : 80);
            row.setBenefitTags(i == 300 ? "五险一金,双休" : "非双休");
            rows.add(row);
        }
        rows.get(299).setRedFlagTags("单休");
        rows.forEach(mapper::insert);
        http.perform(get("/api/match/candidates?onlyDoubleRest=true&hideRedFlags=true&size=25"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.count").value(1))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].companyName").value("示例300"));
        http.perform(get("/api/match/candidates?hideRedFlags=true&page=2&size=25"))
                .andExpect(jsonPath("$.total").value(300)).andExpect(jsonPath("$.count").value(25))
                .andExpect(jsonPath("$.items[0].companyName").value("示例273"));
        http.perform(get("/api/match/candidates?size=0")).andExpect(status().isBadRequest());
        http.perform(get("/api/match/candidates?page=-1")).andExpect(status().isBadRequest());
    }

    @Test
    void legacyFallbackScoresAreReadOnlyAndCannotReenterDelivery() throws Exception {
        var invalid = job("boss", "北京", null);
        invalid.setMatchedEvidence("AI调用异常降级放行");
        invalid.setRiskReason("旧的异常详情");
        invalid.setScore(88);
        mapper.insert(invalid);
        var skipped = job("liepin", "深圳", null);
        skipped.setDecision("SKIP_AI");
        skipped.setScore(0);
        skipped.setRiskReason("AI调用异常已保守跳过：旧的异常详情");
        mapper.insert(skipped);
        var actual = job("boss", "杭州", null);
        actual.setScore(70);
        mapper.insert(actual);
        http.perform(get("/api/match/candidates?decision=UNSCORED"))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].decision").value("SCORE_FAILED"))
                .andExpect(jsonPath("$.items[0].riskReason").value("旧版评分异常，请重新评分"));
        http.perform(get("/api/match/candidates?decision=INTERCEPTED")).andExpect(jsonPath("$.total").value(0));
        http.perform(get("/api/match/candidates?minScore=71")).andExpect(jsonPath("$.count").value(0));
        http.perform(get("/api/match/candidates?candidateId=" + invalid.getId()))
                .andExpect(jsonPath("$.items[0].matchedEvidence").value(""))
                .andExpect(jsonPath("$.items[0].score").value(0));
        assertEquals(1, service.countPendingMatchedCandidates());
        assertEquals(1, service.getTopPendingCandidates(8).size());
        assertEquals(actual.getId(), service.getTopPendingCandidates(8).getFirst().getId());
        assertTrue(service.findCandidatesByIds(List.of(invalid.getId(), skipped.getId())).isEmpty());
        var totals = (Map<?, ?>) service.getAnalytics("all").get("totals");
        assertEquals(2, totals.get("scoreFailed"));
        assertEquals(70L, totals.get("avgScore"));
        var edited = service.updateCandidateGreeting(invalid.getId(), "新的草稿", "");
        assertEquals("SCORE_FAILED", edited.getDecision());
        assertEquals("新的草稿", edited.getGreetingDraft());
        assertEquals("旧版评分异常，请重新评分", edited.getRiskReason());
        assertEquals("MATCH", mapper.selectById(invalid.getId()).getDecision());
        assertEquals(88, mapper.selectById(invalid.getId()).getScore());
    }

    private ResumeMatchService withAi(AiService ai) {
        return new ResumeMatchService(mapper, null, ai, null, null, null, null, new ObjectMapper()) {
            @Override public SelectedResume selectBestResumeForJob(String title, String jd, String keyword) {
                return new SelectedResume("v1", "核对版", "合成的分析项目经验");
            }
        };
    }

    @Test
    void staleWindowsCannotOverwriteTheSavedGreetingOrTriggerPaidRegeneration() throws Exception {
        var first = job("boss", "上海", null);
        first.setGreetingDraft("旧稿");
        var id = service.recordCandidate(first).getId();
        var path = "/api/match/candidates/" + id;
        http.perform(put(path + "/greeting").contentType("application/json")
                        .content("{\"expectedGreetingDraft\":\"旧稿\",\"greetingDraft\":\" 新稿 \"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.greetingDraft").value(" 新稿 "));
        var saved = mapper.selectById(id);
        for (String stale : List.of("旧稿", "新稿", "")) {
            http.perform(put(path + "/greeting").contentType("application/json")
                            .content("{\"expectedGreetingDraft\":\"" + stale + "\",\"greetingDraft\":\"覆盖\"}"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.success").value(false));
        }
        http.perform(put(path + "/greeting").contentType("application/json").content("{\"greetingDraft\":\"覆盖\"}"))
                .andExpect(status().isBadRequest());
        http.perform(post(path + "/insights").contentType("application/json").content("{\"expectedGreetingDraft\":\"旧稿\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.success").value(false));
        assertEquals(saved, mapper.selectById(id));
    }

    @Test
    void greetingRejectsOversizeOrMalformedInputWithoutReplacingTheText() throws Exception {
        var row = service.recordCandidate(job("liepin", "杭州", null));
        String path = "/api/match/candidates/" + row.getId() + "/greeting";
        String exact = "文".repeat(598) + "🌱";
        http.perform(put(path).contentType("application/json").content("{\"expectedGreetingDraft\":\"\",\"greetingDraft\":\"" + exact + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.greetingDraft").value(exact));
        var original = mapper.selectById(row.getId());
        String before = "{\"expectedGreetingDraft\":\"" + exact + "\"";
        for (String bad : List.of(",\"greetingDraft\":\"" + "长".repeat(599) + "🌱\"",
                "", ",\"greetingDraft\":null", ",\"greetingDraft\":42", ",\"greetingDraft\":[\"误传\"]")) {
            http.perform(put(path).contentType("application/json").content(before + bad + "}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.success").value(false));
            var saved = mapper.selectById(row.getId());
            assertEquals(exact, saved.getGreetingDraft());
            assertEquals(original.getUpdatedAt(), saved.getUpdatedAt());
        }
        assertThrows(IllegalArgumentException.class, () -> service.updateCandidateGreeting(row.getId(), "长".repeat(601), exact));
        assertThrows(IllegalArgumentException.class, () -> service.updateCandidateGreeting(row.getId(), null, exact));
        http.perform(put(path).contentType("application/json").content(before + ",\"greetingDraft\":\"\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.greetingDraft").value(""));
        assertEquals("", mapper.selectById(row.getId()).getGreetingDraft());
    }

    @Test
    void invalidInsightsNeverBecomeSuccessOrOverwriteTheDraftAndSnapshot() throws Exception {
        var input = job("boss", "上海", null);
        input.setGreetingDraft("原始话术");
        input.setMissingSkills("原始差距");
        input.setInterviewTips("原始追问");
        input.setResumeVersionId("original");
        var row = service.recordCandidate(input);
        service.markCandidateAction(row);
        var before = mapper.selectById(row.getId());
        var insights = withAi(new AiService(null, null) {
            @Override public String sendRequest(String prompt) { return "合成异常内容-不应展示"; }
        });
        var client = MockMvcBuilders.standaloneSetup(new ResumeMatchController(insights, null)).build();
        var response = client.perform(post("/api/match/candidates/{id}/insights", row.getId())
                        .contentType("application/json").content("{\"expectedGreetingDraft\":\"原始话术\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.success").value(false))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(response.contains("合成异常内容"));
        assertTrue(response.contains("保留"));
        var saved = mapper.selectById(row.getId());
        assertEquals("原始话术", saved.getGreetingDraft());
        assertEquals("原始差距", saved.getMissingSkills());
        assertEquals("原始追问", saved.getInterviewTips());
        assertEquals("original", saved.getResumeVersionId());
        assertEquals(before.getDeliveryTrace(), saved.getDeliveryTrace());
        assertEquals(before.getUpdatedAt(), saved.getUpdatedAt());
    }

    @Test
    void invisibleInsightsLeaveTheEntireSavedCandidateUnchanged() {
        var input = job("boss", "上海", null);
        input.setGreetingDraft("手写稿");
        input.setMissingSkills("原差距");
        input.setInterviewTips("原追问");
        var id = service.recordCandidate(input).getId();
        var before = mapper.selectById(id);
        var insights = withAi(new AiService(null, null) {
            @Override public String sendRequest(String prompt) {
                return "{\"greetingDraft\":\"\u00a0\ufeff\",\"missingSkills\":\"差距\",\"interviewTips\":\"追问\"}";
            }
        });
        assertThrows(IllegalStateException.class, () -> insights.generateCandidateInsights(id, "手写稿"));
        assertEquals(before, mapper.selectById(id));
    }

    @Test
    void providerErrorsKeepTheEditAndDoNotExposeProviderDetails() throws Exception {
        var row = service.recordCandidate(job("51job", "苏州", null));
        service.updateCandidateGreeting(row.getId(), "手写稿", "");
        var insights = withAi(new AiService(null, null) {
            @Override public String sendRequest(String prompt) { throw new IllegalStateException("合成上游异常详情"); }
        });
        var client = MockMvcBuilders.standaloneSetup(new ResumeMatchController(insights, null)).build();
        client.perform(post("/api/match/candidates/{id}/insights", row.getId())
                        .contentType("application/json").content("{\"expectedGreetingDraft\":\"手写稿\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("AI 诊断请求失败，已保留原稿。请检查模型配置后重试。"));
        assertEquals("手写稿", mapper.selectById(row.getId()).getGreetingDraft());
    }

    @Test
    void matchingAndInsightsUseAllThreeResumeSectionsButNotContactFields() {
        var version = new ResumeImportData.Version("v1", "数据方向", Map.of(
                "fullName", "合成求职者", "email", "test@example.invalid", "phone", "合成号码",
                "summary", "概".repeat(1200), "skills", "技".repeat(400),
                "evidence", "项目核验" + "项".repeat(3596), "experience", "工作核验" + "工".repeat(3596),
                "education", "教育核验" + "教".repeat(996)), 1L);
        var store = mock(ResumeImportStore.class);
        when(store.findConfirmedVersionById("v1")).thenReturn(Optional.of(version));
        var config = mock(ConfigService.class);
        when(config.getConfigValue(ResumeMatchService.KEY_RESUME_VERSION_ID)).thenReturn("v1");
        var ai = mock(AiService.class);
        when(ai.sendRequest(anyString())).thenReturn(
                "{\"score\":90,\"matchedEvidence\":\"项目\",\"riskReason\":\"无\"}",
                "{\"greetingDraft\":\"合成草稿\",\"missingSkills\":\"SQL\",\"interviewTips\":\"准备项目\"}");
        var match = new ResumeMatchService(mapper, config, ai, null, null, null, null, new ObjectMapper());
        ReflectionTestUtils.setField(match, "resumeImportStore", store);
        String text = match.getEffectiveResumeText();
        for (var key : List.of("evidence", "experience", "education")) assertTrue(text.contains(version.fields().get(key)));
        assertEquals(90, JobRelevanceFilter.evaluateAiScore(ai, text, "合成企业", "数据分析师", "",
                "面向业务团队进行数据分析与 SQL 建模", "数据分析", 70).score());
        var job = job("boss", "合成城市", null);
        job.setResumeVersionId("v1");
        match.generateCandidateInsights(service.recordCandidate(job).getId(), "");
        var prompts = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(ai, times(2)).sendRequest(prompts.capture());
        for (String prompt : prompts.getAllValues()) {
            for (var marker : List.of("工作核验", "项目核验", "教育核验")) assertTrue(prompt.contains(marker), marker);
            for (var key : List.of("fullName", "email", "phone")) assertFalse(prompt.contains(version.fields().get(key)));
        }
        var diagnosis = prompts.getValue();
        String excerpt = diagnosis.substring(diagnosis.indexOf("目标岗位版本："), diagnosis.indexOf("【目标岗位】")).strip();
        assertTrue(excerpt.length() <= 2200, "诊断仍须遵守原有简历篇幅预算");
    }

    @Test
    void workHistoryIsNotCopiedToTheSharedIntroductionOrUnrelatedAiTools() {
        var version = new ResumeImportData.Version("v1", "分析方向",
                Map.of("evidence", "公开项目", "experience", "仅匹配与诊断使用", "fullName", "合成姓名"), 1L);
        var store = mock(ResumeImportStore.class);
        when(store.recentConfirmedVersions()).thenReturn(List.of(new ResumeImportStore.VersionReference(
                "source", "v1", "分析方向", 1L)));
        when(store.findConfirmedVersionById("v1")).thenReturn(Optional.of(version));
        var config = mock(ConfigService.class);
        when(config.getConfigValue(ResumeMatchService.KEY_RESUME_VERSION_ID)).thenReturn("v1");
        var ai = mock(AiService.class);
        when(ai.sendRequest(anyString())).thenReturn("{}");
        var match = new ResumeMatchService(mapper, config, ai, null, null, null, null, new ObjectMapper());
        ReflectionTestUtils.setField(match, "resumeImportStore", store);
        assertTrue(match.selectBestResumeForJob("分析师", "SQL", "").text().contains("仅匹配与诊断使用"));
        match.updateProfile("v1", null);
        match.recommendFilters("v1");
        match.recommendFilters(null);
        new CareerCopilotService(ai, match).draftHrReplies(null, "示例公司", "分析师", "", "何时面试？", "");
        var texts = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(ai).saveOrUpdateAiConfig(texts.capture(), isNull());
        verify(ai, times(3)).sendRequest(texts.capture());
        for (var text : texts.getAllValues()) {
            assertTrue(text.contains("公开项目"));
            assertFalse(text.contains("仅匹配与诊断使用"));
            assertFalse(text.contains("合成姓名"));
        }
    }

    @Test
    void longRoutedWorkHistoryCanUseTheBudgetLeftByShortSections() {
        var version = new ResumeImportData.Version("v1", "分析方向", Map.of("education", "合成学历",
                "experience", "工".repeat(1800) + "关键工作成果" + "续".repeat(1200)), 1L);
        var store = mock(ResumeImportStore.class);
        when(store.recentConfirmedVersions()).thenReturn(List.of(new ResumeImportStore.VersionReference(
                "source", "v1", "分析方向", 1L)));
        when(store.findConfirmedVersionById("v1")).thenReturn(Optional.of(version));
        var ai = mock(AiService.class);
        when(ai.sendRequest(anyString())).thenReturn(
                "{\"greetingDraft\":\"合成草稿\",\"missingSkills\":\"SQL\",\"interviewTips\":\"准备项目\"}");
        var match = new ResumeMatchService(mapper, mock(ConfigService.class), ai, null, null, null, null, new ObjectMapper());
        ReflectionTestUtils.setField(match, "resumeImportStore", store);
        var row = service.recordCandidate(job("51job", "南京", null));
        assertEquals("v1", match.generateCandidateInsights(row.getId(), "").getResumeVersionId());
        verify(ai).sendRequest(argThat(prompt -> prompt.contains("关键工作成果") && prompt.contains("合成学历")
                && !prompt.contains("续".repeat(1200))));
    }

    @Test
    void newerDraftWrittenBeforeTheInsightResponseIsNotReportedAsOurGeneration() throws Exception {
        Long id = service.recordCandidate(job("boss", "深圳", null)).getId();
        var ai = mock(AiService.class);
        when(ai.sendRequest(anyString())).thenReturn(
                "{\"greetingDraft\":\"模型原稿\",\"missingSkills\":\"SQL\",\"interviewTips\":\"准备项目\"}");
        var insights = spy(withAi(ai));
        doCallRealMethod().doAnswer(call -> {
            service.updateCandidateGreeting(id, "另一窗口更新", "模型原稿");
            return call.callRealMethod();
        }).when(insights).findCandidateById(id);
        MockMvcBuilders.standaloneSetup(new ResumeMatchController(insights, null)).build()
                .perform(post("/api/match/candidates/{id}/insights", id).contentType("application/json")
                        .content("{\"expectedGreetingDraft\":\"\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.success").value(false));
        assertEquals("另一窗口更新", mapper.selectById(id).getGreetingDraft());
    }

    @Test
    void delayedInsightsCannotReplaceAUserEditOrChangeTheActionSnapshot() throws Exception {
        var row = service.recordCandidate(job("boss", "深圳", "https://www.zhipin.com/job_detail/321.html"));
        Long id = row.getId();
        var ai = new AiService(null, null) {
            private int calls;
            @Override public String sendRequest(String prompt) {
                if (++calls == 2) service.updateCandidateGreeting(id, "人工修订", "合成草稿");
                return "{\"greetingDraft\":\"合成草稿\",\"missingSkills\":\"SQL\",\"interviewTips\":\"准备项目\"}";
            }
        };
        var insights = withAi(ai);
        var first = insights.generateCandidateInsights(id, "");
        assertEquals("合成草稿", first.getGreetingDraft());
        assertEquals("v1", first.getResumeVersionId());
        service.markCandidateAction(first);
        MockMvcBuilders.standaloneSetup(new ResumeMatchController(insights, null)).build()
                .perform(post("/api/match/candidates/{id}/insights", id).contentType("application/json")
                        .content("{\"expectedGreetingDraft\":\"合成草稿\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.success").value(false));
        var saved = mapper.selectById(id);
        assertEquals("人工修订", saved.getGreetingDraft());
        assertEquals("合成草稿", saved.getDeliveryTrace().greetingDraft());
        assertEquals("v1", saved.getDeliveryTrace().resumeVersionId());
        assertEquals(88, saved.getScore());
    }

    @Test
    void unscoredIsNeitherRejectedNorEligibleForDelivery() throws Exception {
        var failed = job("boss", "杭州", null);
        failed.setDecision("SCORE_FAILED");
        failed.setScore(0);
        mapper.insert(failed);
        mapper.insert(job("boss", "上海", null));
        var stats = service.getAnalytics("all");
        assertEquals(0, ((Map<?, ?>) stats.get("totals")).get("intercepted"));
        assertEquals(88, ((Number) ((Map<?, ?>) ((List<?>) stats.get("byKeyword")).getFirst()).get("avgScore")).intValue());
        assertTrue(service.findCandidatesByIds(List.of(failed.getId())).isEmpty());
        http.perform(get("/api/match/candidates?decision=INTERCEPTED")).andExpect(jsonPath("$.count").value(0));
        http.perform(get("/api/match/candidates?decision=UNSCORED")).andExpect(jsonPath("$.count").value(1));
    }
}
