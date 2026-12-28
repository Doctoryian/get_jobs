package com.getjobs.application.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.getjobs.application.controller.ResumeMatchController;
import com.getjobs.application.entity.BossJobDataEntity;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.mapper.BossJobDataMapper;
import com.getjobs.application.mapper.JobMatchCandidateMapper;
import com.getjobs.application.resume.ResumeImportData;
import com.getjobs.application.resume.ResumeImportStore;
import com.getjobs.worker.common.JobConditions;
import com.getjobs.worker.common.JobRelevanceFilter;
import com.getjobs.worker.service.JobStartGate;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
    private BossJobDataMapper observations;
    private ResumeMatchService service;
    private MockMvc http;

    @BeforeEach
    void setUp(@TempDir Path temp) {
        var db = new DriverManagerDataSource("jdbc:sqlite:" + temp.resolve("pool.db"));
        connect(db);
    }

    @Test
    void dailyContactCounterMustNotReportSuccessWhenStorageRejectsAWrittenValue() {
        var settings = mock(ConfigService.class);
        var pool = new ResumeMatchService(mapper, settings, null, null, null, null, null, new ObjectMapper());
        ReflectionTestUtils.setField(pool, "accountRiskService", mock(AccountRiskService.class));
        var row = job("boss", "苏州", "https://www.zhipin.com/job_detail/fixture.html");
        row.setId(1L);
        when(settings.batchUpdateConfigs(anyMap())).thenReturn(4);
        assertThrows(IllegalStateException.class, () -> pool.reserveDelivery("boss", List.of(row)));
        verify(settings).batchUpdateConfigs(argThat(values -> values.size() == 5
                && values.get("DELIVERY_DAILY_ACTIONS").contains("\"bossFirst\":1")
                && "1".equals(values.get(ResumeMatchService.KEY_TODAY_COUNT))));
    }

    private void connect(DriverManagerDataSource db) {
        var config = new MybatisConfiguration();
        config.setEnvironment(new Environment("test", new JdbcTransactionFactory(), db));
        config.addMapper(JobMatchCandidateMapper.class);
        config.addMapper(BossJobDataMapper.class);
        var sessions = new SqlSessionTemplate(new MybatisSqlSessionFactoryBuilder().build(config));
        mapper = sessions.getMapper(JobMatchCandidateMapper.class);
        observations = sessions.getMapper(BossJobDataMapper.class);
        service = new ResumeMatchService(mapper, mock(ConfigService.class), null, null, null, null, null, new ObjectMapper());
        service.ensureCandidateTable();
        assertFalse(observations.describeBossDataColumns().isEmpty(), "空库无需先运行 BOSS 才能查候选池");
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
    void manualModeLetsNoAiRowsBeReviewedButNeverShowsThemAsAiMatched() throws Exception {
        var row = job("liepin", "深圳", "https://www.liepin.com/job/99001.shtml");
        row.setDecision("NO_AI");
        row.setScore(0);
        row.setMatchedEvidence("");
        row.setRiskReason("未接入 AI，请人工核对");
        var saved = service.recordCandidate(row);

        int number = 99002;
        for (String decision : List.of("MATCH", "SKIP_AI", "SCORE_FAILED", "NEEDS_REVIEW", "MISSING_INFO", "SKIP_BLACKLIST")) {
            var other = job("liepin", "苏州", "https://www.liepin.com/job/" + number++ + ".shtml");
            other.setDecision(decision);
            long id = service.recordCandidate(other).getId();
            assertTrue(service.findCandidatesByIds(List.of(id), true).isEmpty(), decision);
        }
        http.perform(get("/api/match/candidates?platform=liepin&manual=true&review=true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].decision").value("NO_AI"))
                .andExpect(jsonPath("$.items[0].score").value(0))
                .andExpect(jsonPath("$.items[0].deliveryReview.revision").isNotEmpty());
        var manual = service.findCandidatesByIds(List.of(saved.getId()), true);
        assertEquals(1, manual.size());
        assertTrue(service.isManualReviewCandidate(manual.getFirst()));
        assertNotNull(manual.getFirst().getDeliveryReview());
        assertTrue(service.findCandidatesByIds(List.of(saved.getId())).isEmpty());

        http.perform(post("/api/match/deliver-selected").contentType("application/json")
                        .content("{\"candidateIds\":[1],\"expectedGreetings\":{\"1\":\"\"},\"expectedReviews\":{\"1\":\"" + "a".repeat(64) + "\"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void manualListAndFinalCheckBothExcludeInactiveAndPreviouslyAttemptedJobs() throws Exception {
        for (String kind : List.of("archived", "excluded", "closed", "stale", "pending", "done")) {
            var row = job("boss", "杭州", "https://www.zhipin.com/job_detail/" + kind + ".html");
            row.setDecision("NO_AI");
            row.setScore(0);
            row.setGreetingDraft("手写问候");
            long id = service.recordCandidate(row).getId();
            var selected = service.findCandidatesByIds(List.of(id), true).getFirst();
            assertTrue(service.isSelectionCurrent(selected), kind);
            switch (kind) {
                case "archived" -> service.saveCare(id, Map.of("revision", 0, "archived", true, "commuteMinutes", 10, "answers", Map.of()));
                case "excluded" -> service.setExclusion(id, Map.of("revision", 0, "excluded", true));
                case "closed" -> {
                    var closed = new BossJobDataEntity();
                    closed.setEncryptId(kind);
                    closed.setRecruitmentStatus("已关闭");
                    observations.insert(closed);
                }
                case "done" -> assertTrue(service.markCandidateAction(row));
                case "pending", "stale" -> {
                    var fact = mapper.lastObservation(id);
                    boolean pending = kind.equals("pending");
                    var time = java.time.LocalDateTime.now().minusDays(pending ? 0 : 31);
                    mapper.saveObservation(new JobMatchCandidateEntity.RadarFact(id, fact.roundId(), "REPEAT",
                            time.toString(), null, null, null, null, null, null, pending));
                }
                default -> fail(kind);
            }
            assertFalse(service.isSelectionCurrent(selected), kind);
            assertTrue(service.findCandidatesByIds(List.of(id), true).isEmpty(), kind);
            http.perform(get("/api/match/candidates?manual=true&review=true"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        }
    }

    @Test
    void reviewedRowsStayInHistoryButNotInManualOrOrdinaryPagesAndTotals() throws Exception {
        var settings = (ConfigService) ReflectionTestUtils.getField(service, "configService");
        var ids = new java.util.ArrayList<Long>();
        for (int i = 0; i < 4; i++) {
            var row = job("liepin", "深圳", "https://www.liepin.com/job/876" + i + ".shtml");
            if (i % 2 == 0) {
                row.setDecision("NO_AI");
                row.setScore(0);
            }
            ids.add(service.recordCandidate(row).getId());
        }
        when(settings.getConfigValue("DELIVERY_AUTOMATIC_REVIEWED")).thenReturn(ids.subList(2, 4).toString());
        for (String filter : List.of("manual=true", "decision=PENDING", "lane=READY")) {
            http.perform(get("/api/match/candidates?size=1&page=2&review=true&" + filter))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                    .andExpect(jsonPath("$.page").value(1))
                    .andExpect(jsonPath("$.items[0].id").value(ids.get(filter.startsWith("manual") ? 0 : 1).intValue()))
                    .andExpect(jsonPath("$.items[0].retryReview").doesNotExist());
        }
        for (long id : ids.subList(2, 4)) {
            http.perform(get("/api/match/candidates?lane=ALL&review=true&candidateId=" + id))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                    .andExpect(jsonPath("$.items[0].retryReview").isNotEmpty())
                    .andExpect(jsonPath("$.items[0].confirmedRetry").doesNotExist())
                    .andExpect(jsonPath("$.items[0].deliveryReview.revision").isNotEmpty());
        }
        http.perform(get("/api/match/candidates?lane=VERIFY&review=true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(3));
        assertEquals(1, service.countPendingMatchedCandidates(),
                "已核实的岗位不能继续占用首页待投数量");
        var beforeObservation = (Map<?, ?>) service.getAnalytics("all").get("totals");
        assertEquals(1, beforeObservation.get("matchPending"),
                "分析页待投数量与候选池保护集保持一致");
        var fact = mapper.lastObservation(ids.get(1));
        mapper.saveObservation(new JobMatchCandidateEntity.RadarFact(ids.get(1), fact.roundId(), "REPEAT",
                fact.observedAt(), null, null, null, null, null, null, true));
        assertTrue(service.findCandidatesByIds(List.of(ids.get(1))).isEmpty());
        http.perform(get("/api/match/candidates?decision=PENDING&review=true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        // 新一轮重见不代表之前的动作消失。核对列表、历史材料和统计必须看全部轮次。
        service.recordCandidate(job("liepin", "深圳", "https://www.liepin.com/job/8761.shtml"));
        assertFalse(mapper.lastObservation(ids.get(1)).actionPending());
        for (int i = 0; i < 22; i++) service.beginRound();
        assertTrue(service.findCandidatesByIds(List.of(ids.get(1))).isEmpty(), "轮次裁剪后仍须拦截定向入口");
        http.perform(get("/api/match/candidates?lane=READY&review=true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        http.perform(get("/api/match/candidates?lane=ALL&review=true&candidateId=" + ids.get(1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].deliveryReview.revision").doesNotExist())
                .andExpect(jsonPath("$.items[0].deliveryReview.blockedReason").isNotEmpty())
                .andExpect(jsonPath("$.items[0].retryReview").doesNotExist());
        assertEquals(0, service.countPendingMatchedCandidates());
        var afterObservation = (Map<?, ?>) service.getAnalytics("all").get("totals");
        assertEquals(0, afterObservation.get("matchPending"),
                "分析页不得把在途观察岗位重新计入待投");
        assertEquals(2, afterObservation.get("matched"), "历史评分和命中统计必须保留");
        assertEquals(88L, afterObservation.get("avgMatchScore"));
        when(settings.getConfigValue("DELIVERY_AUTOMATIC_REVIEWED")).thenReturn("broken");
        var damagedTotals = (Map<?, ?>) service.getAnalytics("all").get("totals");
        assertEquals(0, damagedTotals.get("matchPending"),
                "防重记录损坏时分析页必须保守为不可投，而不是伪报可投");
    }

    @Test
    void bossAnalysisUsesIdenticalFiltersForListAndTotalsAndNeverReportsFailedReadsAsEmpty() {
        var boss = new BossService(null, null, null, null, observations, null);
        for (String position : new String[]{null, "猎头顾问", "資深獵頭", "招聘专员"}) {
            var card = new BossJobDataEntity();
            card.setHrPosition(position);
            card.setHrName(position == null ? "招聘甲" : "招聘乙");
            card.setHrActiveStatus(position == null ? " 今日活跃 " : "今日活跃");
            card.setJobName("合成数据");
            card.setSalary("16-24K");
            card.setDeliveryStatus("未投递");
            observations.insert(card);
        }
        var stats = boss.getBossStats(List.of("未投递"), null, null, null, null, null, "合成", true);
        var list = boss.listBossJobs(List.of("未投递"), null, null, null, null, null, "合成", 1, 20, true);
        assertEquals(2, stats.kpi.total);
        assertEquals(stats.kpi.total, list.total);
        assertEquals(2, list.items.size());
        assertEquals(20.0, stats.kpi.avgMonthlyK);
        assertEquals(1, stats.charts.hrActivity.size());
        assertEquals("今日活跃", stats.charts.hrActivity.getFirst().name);
        assertEquals(2, stats.charts.hrActivity.getFirst().value);
        var allActivity = boss.getBossStats().charts.hrActivity;
        assertEquals(1, allActivity.size());
        assertEquals("今日活跃", allActivity.getFirst().name);
        assertEquals(4, allActivity.getFirst().value);
        assertEquals(4, boss.getBossStats(null, null, null, null, null, null, null, false).kpi.total);
        var unavailable = mock(BossJobDataMapper.class);
        when(unavailable.selectList(any())).thenThrow(new IllegalStateException("合成故障"));
        var missing = new BossService(null, null, null, null, unavailable, null);
        assertThrows(IllegalStateException.class, () -> missing.getBossStats(null, null, null, null, null, null, null, false));
        var job51 = mock(com.getjobs.application.mapper.Job51Mapper.class);
        when(job51.selectList(any())).thenThrow(new IllegalStateException("合成故障"));
        var liepin = mock(com.getjobs.application.mapper.LiepinMapper.class);
        when(liepin.selectList(any())).thenThrow(new IllegalStateException("合成故障"));
        assertThrows(IllegalStateException.class, () -> new Job51Service(null, null, job51)
                .getJob51Stats(null, null, null, null, null, null, null));
        assertThrows(IllegalStateException.class, () -> new LiepinService(null, null, liepin)
                .getLiepinStats(null, null, null, null, null, null, null));
    }

    @Test
    void preferenceEvidenceRejectsFalsePositivesAndFollowsPersonalCorrections() throws Exception {
        var item = job("liepin", "成都", "https://www.liepin.com/job/9811.shtml");
        item.setCompanyName("双休五险一金科技");
        item.setSalary("18-23K·13-15薪");
        item.setBenefitTags("双休,补充医疗");
        item.setJdSummary("不提供周末双休，不支持远程办公，年度体检，公积金按最低基数缴纳，年终奖不保证。");
        var id = service.recordCandidate(item).getId();
        http.perform(get("/api/match/candidates?prefer=rest,month14,insurance,bonus,remote,medical,fullFund"))
                .andExpect(jsonPath("$.items[0].care.matched").value(0))
                .andExpect(jsonPath("$.items[0].care.conditions.month14.state").value("VERIFY"))
                .andExpect(jsonPath("$.items[0].care.conditions.rest.state").value("NO"));
        http.perform(get("/api/match/candidates?onlyDoubleRest=true")).andExpect(jsonPath("$.total").value(0));
        service.saveCare(id, Map.of("revision", 0, "archived", false, "commuteMinutes", 30,
                "answers", Map.of("rest", true, "month14", true, "fund", false)));
        http.perform(get("/api/match/candidates?prefer=rest,month13,month14,fund,fullFund&onlyDoubleRest=true"))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].care.matched").value(3))
                .andExpect(jsonPath("$.items[0].care.conditions.fullFund.state").value("NO"));
        assertTrue(service.markCandidateAction(item));
        assertEquals(0, service.clearCandidates("all"), "清理只影响未操作岗位");
        assertNotNull(mapper.selectById(id).getDeliveryTrace());
    }

    @Test
    void monthlyPayFiltersBucketsAndListShareUnitsOnAllPlatforms() {
        var boss = new BossService(null, null, null, null, observations, null);
        var card = new BossJobDataEntity();
        card.setJobName("合成分析岗");
        card.setSalary("8.5-12.5K·13薪");
        observations.insert(card);
        var bossStats = boss.getBossStats(null, null, null, null, 10.5, 10.5, null, false);
        assertEquals(10.5, bossStats.kpi.avgMonthlyK);
        assertEquals(10.5, boss.getBossStats().kpi.avgMonthlyK);
        assertEquals(1, boss.listBossJobs(null, null, null, null, 10.5, 10.5, null, 1, 20, false).total);

        var jobs = mock(com.getjobs.application.mapper.Job51Mapper.class);
        var job51 = new Job51Service(null, null, jobs);
        var monthly = new com.getjobs.application.entity.Job51Entity();
        monthly.setJobSalaryText("8000-12000元/月");
        var annual = new com.getjobs.application.entity.Job51Entity();
        annual.setJobSalaryText("18-24万/年");
        when(jobs.selectList(any())).thenReturn(List.of(monthly, annual));
        assertEquals(10.0, job51.getJob51Stats(null, null, null, null, null, 12.0, null).kpi.avgMonthlyK);
        assertEquals(17.5, job51.getJob51Stats(null, null, null, null, 15.0, null, null).kpi.avgMonthlyK);
        var page = job51.listJob51(null, null, null, null, 10.0, 10.0, null, 1, 20);
        assertEquals(1, page.total);
        assertEquals(monthly.getJobSalaryText(), page.items.getFirst().salary);

        var liepinMapper = mock(com.getjobs.application.mapper.LiepinMapper.class);
        var liepin = new LiepinService(null, null, liepinMapper);
        var cards = List.of("1.5-2万/月", "12K", "面议", "300元/天", "12-9K", "0K", "1-2").stream().map(raw -> {
            var row = new com.getjobs.application.entity.LiepinEntity();
            row.setJobSalaryText(raw);
            row.setHrName("不能作为活跃度的姓名");
            return row;
        }).toList();
        when(liepinMapper.selectList(any())).thenReturn(cards);
        var all = liepin.getLiepinStats(null, null, null, null, null, null, null);
        assertEquals(cards.size(), all.kpi.total);
        assertEquals(14.75, all.kpi.avgMonthlyK);
        assertTrue(all.charts.hrActivity == null || all.charts.hrActivity.isEmpty());
        assertEquals(2, all.charts.salaryBuckets.stream().mapToLong(AnalyticsSalary.Bucket::value).sum());
        assertEquals(1, all.charts.salaryBuckets.stream().filter(b -> "15-20K".equals(b.bucket())).findFirst().orElseThrow().value());
        assertEquals(1, liepin.getLiepinStats(null, null, null, null, 15.0, null, null).kpi.total);
        assertEquals(List.of(cards.getFirst()), liepin.listLiepinJobs(null, null, null, null, 15.0, null, null, 1, 20).items);

        var zMapper = mock(com.getjobs.application.mapper.ZhilianJobDataMapper.class);
        var zhilian = new ZhilianService(null, null, zMapper);
        var zRow = new com.getjobs.application.entity.ZhilianJobDataEntity();
        zRow.setSalary("8.5千-1.25万/月");
        when(zMapper.selectList(any())).thenReturn(List.of(zRow));
        assertEquals(10.5, zhilian.getZhilianStats(null, null, null, null, 10.5, 10.5, null).kpi.avgMonthlyK);
        assertEquals(1, zhilian.listZhilianJobs(null, null, null, null, 10.5, 10.5, null, 1, 20).total);
    }

    @Test
    void namedPerkValuesDriveStrictFiltersAndOnlyExplicitConfirmationMayOverrideThem() throws Exception {
        var declined = job("51job", "上海", "https://we.51job.com/pc/jobdetail?jobId=9710");
        declined.setJdSummary("年终奖：无；公积金：不缴纳；双休：否；午休: 0分钟；带薪年假:0天");
        declined.setBenefitTags("双休,年终奖,五险一金");
        var id = service.recordCandidate(declined).getId();
        var positive = job("liepin", "上海", "https://www.liepin.com/job/9711.shtml");
        positive.setJdSummary("福利：年终奖: 有；住房公积金：按实际工资缴纳；周末双休：是；午休时间：90分钟；年假：10天");
        var offered = service.recordCandidate(positive).getId();
        var pending = job("zhilian", "上海", "https://www.zhaopin.com/jobdetail/9712.htm");
        pending.setJdSummary("标签：年终奖：待定；公积金: 需确认；双休=看情况；午休：另议；年假：");
        service.recordCandidate(pending);
        var conflict = job("liepin", "上海", "https://www.liepin.com/job/9713.shtml");
        conflict.setJdSummary("双休：是；双休：否；年终奖：有；年终奖：无");
        service.recordCandidate(conflict);

        for (String key : List.of("rest", "bonus", "fund", "annual", "lunch")) {
            String field = "$.items[0].care.conditions." + key;
            http.perform(get("/api/match/candidates?candidateId=" + id))
                    .andExpect(jsonPath(field + ".state").value("NO"))
                    .andExpect(jsonPath(field + ".source").value("CARD"));
            http.perform(get("/api/match/candidates?candidateId=" + pending.getId()))
                    .andExpect(jsonPath(field + ".state").value("VERIFY"));
            http.perform(get("/api/match/candidates?prefer=" + key + "&strict=true"))
                    .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].id").value(offered));
        }
        http.perform(get("/api/match/candidates?prefer=fund,fullFund&strict=true"))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].id").value(offered));
        http.perform(get("/api/match/candidates?candidateId=" + conflict.getId()))
                .andExpect(jsonPath("$.items[0].care.conditions.rest.state").value("CONFLICT"))
                .andExpect(jsonPath("$.items[0].care.conditions.bonus.state").value("CONFLICT"));
        http.perform(get("/api/match/candidates?onlyDoubleRest=true"))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].id").value(offered));

        service.saveCare(id, Map.of("revision", 0, "archived", false, "commuteMinutes", 20, "answers", Map.of("rest", true)));
        http.perform(get("/api/match/candidates?prefer=rest,bonus&candidateId=" + id))
                .andExpect(jsonPath("$.items[0].care.matched").value(1))
                .andExpect(jsonPath("$.items[0].care.conditions.rest.source").value("USER"))
                .andExpect(jsonPath("$.items[0].care.conditions.bonus.evidence").value("年终奖：无"));
        http.perform(get("/api/match/candidates?prefer=rest&strict=true")).andExpect(jsonPath("$.total").value(2));
        service.saveCare(id, Map.of("revision", 1, "archived", false, "commuteMinutes", 20, "answers", Map.of()));
        http.perform(get("/api/match/candidates?prefer=rest&strict=true")).andExpect(jsonPath("$.total").value(1));
    }

    @Test
    void fullContributionDoesNotSwallowNegationsOrAssumeSocialInsuranceImpliesHousingFund() throws Exception {
        record Example(String text, boolean fund, boolean full) {}
        int serial = 9610;
        for (var sample : List.of(
                 new Example("公积金不足额缴纳", true, false),
                 new Example("公积金非足额缴纳", true, false),
                 new Example("公积金不按实际工资缴纳", true, false),
                 new Example("公积金按最低基数缴存", true, false),
                new Example("只缴纳社保，不缴公积金", false, false),
                 new Example("足额缴纳社保以及最低基数的公积金", true, false),
                 new Example("公积金不保证足额缴纳", false, false),
                new Example("公积金足额缴纳", true, true),
                new Example("按实际工资缴纳住房公积金", true, true))) {
            var row = job("liepin", "广州", "https://www.liepin.com/job/" + serial++ + ".shtml");
            row.setJdSummary(sample.text());
            var id = service.recordCandidate(row).getId();
            String query = "/api/match/candidates?candidateId=" + id;
            http.perform(get(query + "&strict=true&prefer=fullFund"))
                    .andExpect(jsonPath("$.total").value(sample.full() ? 1 : 0));
            http.perform(get(query + "&strict=true&prefer=fund"))
                    .andExpect(jsonPath("$.total").value(sample.fund() ? 1 : 0));
        }
        http.perform(get("/api/match/candidates?prefer=fullFund&strict=true"))
                .andExpect(jsonPath("$.total").value(2));
    }

    @Test
    void fieldValuesKeepBaseAndStrongConditionsSeparateAndContinueParsing() throws Exception {
        var row = job("liepin", "广州", "https://www.liepin.com/job/9620.shtml");
        row.setJdSummary("住房公积金：有；足额缴纳公积金：否；公积金：按最低基数缴存；13薪：是；14薪：否；年假：0 天、周末双休、五险一金；福利：年终奖看情况，双休看情况");
        var id = service.recordCandidate(row).getId();
        String query = "/api/match/candidates?candidateId=" + id;
        http.perform(get(query))
                .andExpect(jsonPath("$.items[0].care.conditions.fund.state").value("YES"))
                .andExpect(jsonPath("$.items[0].care.conditions.fullFund.state").value("NO"))
                .andExpect(jsonPath("$.items[0].care.conditions.month13.state").value("YES"))
                .andExpect(jsonPath("$.items[0].care.conditions.month14.state").value("NO"))
                .andExpect(jsonPath("$.items[0].care.conditions.annual.state").value("NO"))
                .andExpect(jsonPath("$.items[0].care.conditions.rest.state").value("VERIFY"))
                .andExpect(jsonPath("$.items[0].care.conditions.insurance.state").value("YES"))
                .andExpect(jsonPath("$.items[0].care.conditions.bonus.state").value("VERIFY"));
        http.perform(get(query + "&strict=true&prefer=fund")).andExpect(jsonPath("$.total").value(1));
        http.perform(get(query + "&strict=true&prefer=fullFund")).andExpect(jsonPath("$.total").value(0));
        http.perform(get(query + "&strict=true&prefer=annual")).andExpect(jsonPath("$.total").value(0));

        var plain = JobConditions.extract("", "", "",
                "公积金不足额缴纳、无加班、周末双休、五险一金、年假 0 天、13薪、无14薪", "SUMMARY", "");
        assertEquals("YES", plain.get("fund").state());
        assertEquals("NO", plain.get("fullFund").state());
        assertEquals("YES", plain.get("overtime").state());
        assertEquals("YES", plain.get("rest").state());
        assertEquals("YES", plain.get("insurance").state());
        assertEquals("NO", plain.get("annual").state());
        assertEquals("YES", plain.get("month13").state());
        assertEquals("NO", plain.get("month14").state());

        var sharedInsuranceFund = JobConditions.extract("", "", "", "无社保和公积金", "SUMMARY", "");
        assertEquals("NO", sharedInsuranceFund.get("insurance").state());
        assertEquals("NO", sharedInsuranceFund.get("fund").state());
        var legacyInsuranceBonus = JobConditions.extract("", "", "", "无五险一金和年终奖", "SUMMARY", "");
        assertEquals("NO", legacyInsuranceBonus.get("insurance").state());
        assertEquals("NO", legacyInsuranceBonus.get("bonus").state());
        var sharedMealsBonus = JobConditions.extract("", "", "", "无餐补和年终奖", "SUMMARY", "");
        assertEquals("NO", sharedMealsBonus.get("bonus").state());
        assertEquals("NO", sharedMealsBonus.get("meals").state());
        var legacyBonusMeals = JobConditions.extract("", "", "", "无年终奖和工作餐", "SUMMARY", "");
        assertEquals("NO", legacyBonusMeals.get("bonus").state());
        assertEquals("NO", legacyBonusMeals.get("meals").state());
        var quantities = JobConditions.extract("", "", "", "年假 0 天、午休 90 分钟、餐补 25 元", "SUMMARY", "");
        assertEquals("NO", quantities.get("annual").state());
        assertEquals("YES", quantities.get("lunch").state());
        assertEquals("YES", quantities.get("meals").state());
    }

    @Test
    void analyticsSalaryAcceptsExplicitCompoundUnitsWithoutInventingPayPeriods() {
        for (String text : List.of("1.5-2万元/月", "18-24万元/年", "年薪18-24万元", "15千元-2万元/月",
                "15-20千元/月", "15K-20K·13薪", "１５～２０Ｋ", "15000-20000元/月")) {
            assertEquals(17.5, AnalyticsSalary.midpoint(text), text);
        }
        for (String text : List.of("10-20", "1万元/周", "1-2万元/天", "年薪18-24万元/月", "13薪", "20K起",
                "8-6K", "0-8K", "工资面议", "-1万元/月")) {
            assertNull(AnalyticsSalary.midpoint(text), text);
        }
    }

    @Test
    void strictPerksNeverTreatMetadataDutiesOrCoordinatedNegationsAsAnOffer() throws Exception {
        var card = job("51job", "深圳", "https://we.51job.com/pc/jobdetail?jobId=9942");
        card.setJobName("社保公积金经办专员");
        card.setCompanyName("双休五险一金集团");
        card.setJdSummary("社保公积金经办专员 10-12K 双休五险一金集团 负责员工社保公积金申报");
        card.setBenefitTags("双休");
        service.recordCandidate(card);
        var hr = job("liepin", "广州", "https://www.liepin.com/job/9943.shtml");
        hr.setJdSummary("行业：社会保险；城市：广州；招聘者：年终奖核算专员；经验：3年；");
        service.recordCandidate(hr);
        var denied = job("zhilian", "成都", "https://www.zhaopin.com/jobdetail/9944.htm");
        denied.setJdSummary("标签：不接受远程办公，不安排午休，不提供五险一金和年终奖，年假待定");
        service.recordCandidate(denied);
        for (String key : List.of("bonus", "rest", "insurance", "fund", "remote", "lunch", "annual")) {
            http.perform(get("/api/match/candidates?strict=true&prefer=" + key))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        }
        http.perform(get("/api/match/candidates?onlyDoubleRest=true")).andExpect(jsonPath("$.total").value(0));
        http.perform(get("/api/match/candidates?candidateId=" + denied.getId()))
                .andExpect(jsonPath("$.items[0].care.conditions.lunch.state").value("NO"))
                .andExpect(jsonPath("$.items[0].care.conditions.remote.state").value("NO"))
                .andExpect(jsonPath("$.items[0].care.conditions.bonus.state").value("NO"))
                .andExpect(jsonPath("$.items[0].care.conditions.annual.source").value("SUMMARY"));
    }

    @Test
    void preferenceEvidenceIsConservativeAndCanRankTheWholePoolBeforePaging() throws Exception {
        var full = job("liepin", "深圳", "https://www.liepin.com/job/9901.shtml");
        full.setScore(77);
        full.setSalary("15-25K·14薪");
        full.setJdSummary("周末双休，五险一金，公积金足额缴纳；午休90分钟，带薪年假10天，年终奖，偶尔出差。");
        var id = service.recordCandidate(full).getId();
        var uncertain = job("liepin", "深圳", "https://www.liepin.com/job/9902.shtml");
        uncertain.setScore(96);
        uncertain.setJdSummary("不是双休，大小周。无年终奖；未提供午休，不缴纳公积金。");
        uncertain.setMatchedEvidence("年终奖和双休仅是模型推测");
        service.recordCandidate(uncertain);
        var conflict = job("liepin", "深圳", "https://www.liepin.com/job/9903.shtml");
        conflict.setJdSummary("招聘简章写周末双休，实际单休。年终奖视业绩而定，弹性上下班。");
        service.recordCandidate(conflict);
        http.perform(get("/api/match/candidates?prefer=rest,month14,bonus,lunch,annual,insurance,fund,fullFund&size=1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items[0].id").value(id))
                .andExpect(jsonPath("$.items[0].score").value(77))
                .andExpect(jsonPath("$.items[0].care.matched").value(8))
                .andExpect(jsonPath("$.items[0].care.conditions.month14.source").value("SALARY"))
                .andExpect(jsonPath("$.items[0].care.conditions.lunch.evidence").value("午休90分钟"));
        http.perform(get("/api/match/candidates?prefer=rest,month13&strict=true"))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].id").value(id));
        http.perform(get("/api/match/candidates?candidateId=" + uncertain.getId() + "&prefer=rest,bonus,fund"))
                .andExpect(jsonPath("$.items[0].care.matched").value(0))
                .andExpect(jsonPath("$.items[0].care.conditions.rest.state").value("NO"))
                .andExpect(jsonPath("$.items[0].care.conditions.fund.state").value("NO"));
        http.perform(get("/api/match/candidates?candidateId=" + conflict.getId()))
                .andExpect(jsonPath("$.items[0].care.conditions.rest.state").value("CONFLICT"))
                .andExpect(jsonPath("$.items[0].care.conditions.bonus.state").value("VERIFY"));
        http.perform(get("/api/match/candidates?prefer=missing")).andExpect(status().isBadRequest());
        http.perform(get("/api/match/candidates?commuteMax=-1")).andExpect(status().isBadRequest());
        http.perform(get("/api/match/candidates?lane=anything")).andExpect(status().isBadRequest());
    }

    @Test
    void manualReviewIsLocalVersionedReversibleAndCannotOverrideClosureOrAnAction() throws Exception {
        var cfg = mock(ConfigService.class);
        when(cfg.getConfigValue(ResumeMatchService.KEY_CROSS_PLATFORM_DEDUP)).thenReturn("false");
        var pool = new ResumeMatchService(mapper, cfg, null, null, null, null, null, new ObjectMapper());
        var schedule = new ScheduledDeliveryService(null, pool, null, null, null, null, null, null, null, new JobStartGate());
        var client = MockMvcBuilders.standaloneSetup(new ResumeMatchController(pool, schedule)).build();
        var item = job("liepin", "广州", "https://www.liepin.com/job/9921.shtml");
        Long id = pool.recordCandidate(item).getId();
        String path = "/api/match/candidates/" + id + "/care";
        String body = """
                {"revision":0,"archived":true,"commuteMinutes":28,"answers":{"rest":true,"bonus":false}}
                """;
        client.perform(put(path).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.care.revision").value(1))
                .andExpect(jsonPath("$.care.archived").value(true));
        client.perform(put("/api/match/candidates/" + id + "/greeting").contentType("application/json")
                        .content("{\"expectedGreetingDraft\":\"\",\"greetingDraft\":\"修改归档话术\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.care.archived").value(true))
                .andExpect(jsonPath("$.data.care.answers.rest").value(true))
                .andExpect(jsonPath("$.data.deliveryReview.revision").doesNotExist());
        client.perform(put(path).contentType("application/json").content(body)).andExpect(status().isConflict());
        client.perform(get("/api/match/candidates?lane=ARCHIVED&review=true"))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].care.commuteMinutes").value(28))
                .andExpect(jsonPath("$.items[0].care.conditions.rest.source").value("USER"))
                .andExpect(jsonPath("$.items[0].deliveryReview.revision").doesNotExist());
        client.perform(get("/api/match/candidates?lane=READY")).andExpect(jsonPath("$.total").value(0));
        assertEquals(0, pool.countPendingMatchedCandidates());
        assertTrue(pool.findCandidatesByIds(List.of(id)).isEmpty());
        assertTrue(pool.recordCandidate(job("liepin", "广州", item.getJobUrl())).isArchivedForDelivery());
        assertThrows(IllegalStateException.class, () -> pool.reserveDelivery("liepin", List.of(item)));
        for (String bad : List.of(body.replace("28", "-5"), body.replace("true,", "\"true\","),
                body.replace("rest", "address"), body.replace("28", "12.5"), body.replace("false}", "\"yes\"}"),
                body.replace("false}", "1}"), body.replace("28", "99999"))) {
            client.perform(put(path).contentType("application/json").content(bad)).andExpect(status().isBadRequest());
        }
        String restored = body.replace("\"revision\":0", "\"revision\":1").replace("\"archived\":true", "\"archived\":false");
        client.perform(put(path).contentType("application/json").content(restored)).andExpect(status().isOk());
        client.perform(get("/api/match/candidates?lane=READY&prefer=rest&commuteMax=30&strict=true&review=true"))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].care.matched").value(2))
                .andExpect(jsonPath("$.items[0].deliveryReview.revision").isNotEmpty());
        client.perform(get("/api/match/candidates?commuteMax=20&strict=true")).andExpect(jsonPath("$.total").value(0));
        assertTrue(pool.markCandidateAction(item));
        client.perform(put(path).contentType("application/json").content(body.replace("\"revision\":0", "\"revision\":2")))
                .andExpect(status().isConflict());
        assertNotNull(mapper.selectById(id).getDeliveryTrace());
        client.perform(get("/api/match/candidates?lane=ACTED")).andExpect(jsonPath("$.total").value(1));
    }

    private MockMvc candidateClient() {
        var schedule = new ScheduledDeliveryService(null, service, null, null, null, null, null, null, null, new JobStartGate());
        return MockMvcBuilders.standaloneSetup(new ResumeMatchController(service, schedule)).build();
    }

    @Test
    void exclusionSkipsExactPostingAcrossRescanClearAndRestartUntilExplicitRestore(@TempDir Path dir) throws Exception {
        var db = new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("rescan.db"));
        connect(db);
        var links = Map.of("boss", "https://www.zhipin.com/job_detail/901.html",
                "liepin", "https://www.liepin.com/job/901.shtml",
                "51job", "https://we.51job.com/pc/jobdetail?jobId=901",
                "zhilian", "https://jobs.zhaopin.com/jobdetail/901.htm");
        for (var platform : links.keySet()) {
            var url = links.get(platform);
            var row = service.recordCandidate(job(platform, "深圳", url));
            long id = row.getId();
            var saved = mapper.selectById(id);
            var last = mapper.lastObservation(id);
            String path = "/api/match/candidates/" + id + "/exclusion";
            var client = candidateClient();
            client.perform(put(path).contentType("application/json").content("{\"revision\":0,\"excluded\":true}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.care.excluded").value(true))
                    .andExpect(jsonPath("$.care.revision").value(1));
            client.perform(get("/api/match/candidates?lane=EXCLUDED&review=true&platform=" + platform))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                    .andExpect(jsonPath("$.items[0].deliveryReview.revision").doesNotExist());
            assertTrue(service.findCandidatesByIds(List.of(id)).isEmpty());
            assertThrows(IllegalStateException.class, () -> service.reserveDelivery(platform, List.of(row)));
            var changed = job(platform, "广州", url + (url.contains("?") ? "&" : "?") + "from=another");
            changed.setSalary("99K");
            changed.setJobName("职位改名");
            CandidateRadar.run(service, () -> assertNull(service.recordCandidate(changed)));
            assertEquals(last, mapper.lastObservation(id));
            assertEquals("深圳", mapper.selectById(id).getLocation());
            assertNotNull(service.recordCandidate(job(platform, "深圳", url.replace("901", "902"))));
            assertEquals(1, service.clearCandidates(platform));
            connect(db);
            assertEquals(java.util.Set.of("901"), service.excludedPostingIds(platform));
            assertNull(service.recordCandidate(changed));
            assertEquals(saved.getUpdatedAt(), mapper.selectById(id).getUpdatedAt());
            client = candidateClient();
            client.perform(put(path).contentType("application/json").content("{\"revision\":0,\"excluded\":false}"))
                    .andExpect(status().isConflict());
            client.perform(put(path).contentType("application/json").content("{\"revision\":1,\"excluded\":false}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.care.excluded").value(false))
                    .andExpect(jsonPath("$.care.archived").value(false));
            assertEquals(id, service.recordCandidate(changed).getId());
            assertEquals("广州", mapper.selectById(id).getLocation());
        }
    }

    @Test
    void exclusionRetainsCareAndRejectsAmbiguousIdsStalePagesAndPriorActions() throws Exception {
        var client = candidateClient();
        var item = service.recordCandidate(job("liepin", "深圳", "https://www.liepin.com/job/708.shtml"));
        String root = "/api/match/candidates/" + item.getId();
        String archive = "{\"revision\":0,\"archived\":true,\"commuteMinutes\":19,\"answers\":{\"rest\":false}}";
        String exclude = "{\"revision\":1,\"excluded\":true}";
        client.perform(put(root + "/care").contentType("application/json").content(archive)).andExpect(status().isOk());
        client.perform(put(root + "/exclusion").contentType("application/json").content(exclude))
                .andExpect(status().isOk()).andExpect(jsonPath("$.care.answers.rest").value(false))
                .andExpect(jsonPath("$.care.commuteMinutes").value(19));
        client.perform(put(root + "/care").contentType("application/json")
                .content(archive.replace(":0,", ":2,").replace("true", "false"))).andExpect(status().isConflict());
        client.perform(put(root + "/exclusion").contentType("application/json")
                .content("{\"revision\":2,\"excluded\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.care.archived").value(true))
                .andExpect(jsonPath("$.care.commuteMinutes").value(19));
        for (String invalid : List.of("{}", "{\"excluded\":true,\"revision\":1,\"platform\":\"boss\"}",
                "{\"revision\":-1,\"excluded\":true}", "{\"revision\":1,\"excluded\":\"true\"}")) {
            client.perform(put(root + "/exclusion").contentType("application/json").content(invalid))
                    .andExpect(status().isBadRequest());
        }
        var ambiguous = service.recordCandidate(job("boss", "深圳", "https://www.zhipin.com/web/geek/job?jobId=500"));
        var acted = service.recordCandidate(job("51job", "武汉", "https://jobs.51job.com/shanghai/342.html"));
        assertTrue(service.markCandidateAction(acted));
        for (var row : List.of(ambiguous, acted)) {
            client.perform(put("/api/match/candidates/" + row.getId() + "/exclusion")
                    .contentType("application/json").content("{\"revision\":0,\"excluded\":true}"))
                    .andExpect(status().isConflict());
        }
        assertNotNull(mapper.selectById(acted.getId()).getDeliveryTrace());
    }

    @Test
    void exclusionDoesNotInterleaveWithAnActiveOrClosingWorker() {
        var gate = new JobStartGate();
        var schedule = new ScheduledDeliveryService(null, service, null, null, null, null, null, null, null, gate);
        var row = service.recordCandidate(job("liepin", "深圳", "https://www.liepin.com/job/877.shtml"));
        var active = gate.reserveQueue();
        assertNotNull(active);
        assertThrows(ScheduledDeliveryService.Rejected.class, () ->
                schedule.setExclusion(row.getId(), Map.of("revision", 0, "excluded", true)));
        gate.release(active);
        assertTrue(schedule.setExclusion(row.getId(), Map.of("revision", 0, "excluded", true)).excluded());
        assertTrue(gate.closeIfIdle(() -> false));
        assertThrows(ScheduledDeliveryService.Rejected.class, () ->
                schedule.setExclusion(row.getId(), Map.of("revision", 1, "excluded", false)));
        assertTrue(service.isPostingExcluded("liepin", "877", null));
    }

    @Test
    void restoringAnAgedExclusionAllowsRescanButNotDeliveryUntilSeenAgain() {
        String url = "https://www.zhipin.com/job_detail/879.html";
        var row = service.recordCandidate(job("boss", "深圳", url));
        long id = row.getId();
        var saved = service.setExclusion(id, Map.of("revision", 0, "excluded", true));
        var fact = mapper.lastObservation(id);
        mapper.saveObservation(new JobMatchCandidateEntity.RadarFact(id, fact.roundId(), "REPEAT",
                java.time.LocalDateTime.now().minusDays(31).toString(), null, null, null,
                row.getSalary(), row.getJdSummary(), null, false));
        assertTrue(mapper.candidateCare(List.of(id)).getFirst().stale());
        assertThrows(IllegalStateException.class,
                () -> service.setExclusion(id, Map.of("revision", 0, "excluded", false)));
        var restored = service.setExclusion(id, Map.of("revision", saved.revision(), "excluded", false));
        assertFalse(restored.excluded());
        assertFalse(restored.archived());
        assertTrue(restored.stale());
        assertFalse(restored.canExclude());
        assertFalse(service.isPostingExcluded("boss", "879", url));
        assertTrue(service.findCandidatesByIds(List.of(id)).isEmpty());
        assertThrows(IllegalStateException.class, () -> service.reserveDelivery("boss", List.of(row)));
        CandidateRadar.run(service, () -> assertEquals(id, service.recordCandidate(job("boss", "深圳", url)).getId()));
        assertFalse(mapper.candidateCare(List.of(id)).getFirst().stale());
    }

    @Test
    void stalePostingCanBeArchivedButCannotBecomePermanentExclusion() {
        var row = service.recordCandidate(job("boss", "深圳", "https://www.zhipin.com/job_detail/878.html"));
        var old = java.time.LocalDateTime.now().minusDays(31).toString();
        var fact = mapper.lastObservation(row.getId());
        mapper.saveObservation(new JobMatchCandidateEntity.RadarFact(row.getId(), fact.roundId(),
                "REPEAT", old, null, null, null, row.getSalary(), row.getJdSummary(), null, false));
        assertTrue(mapper.candidateCare(List.of(row.getId())).getFirst().stale());
        assertThrows(IllegalStateException.class,
                () -> service.setExclusion(row.getId(), Map.of("revision", 0, "excluded", true)));
        assertFalse(service.isPostingExcluded("boss", "878", null));
    }

    @Test
    void exclusionProtectsHistoricalDuplicatesAndRawBossObservationsButNotOtherPlatforms() {
        String url = "https://www.zhipin.com/job_detail/604.html";
        var first = service.recordCandidate(job("boss", "深圳", url));
        var old = job("boss", "深圳", url + "?from=old");
        mapper.insert(old);
        var boss = new BossService(null, null, null, null, observations, null);
        ReflectionTestUtils.setField(boss, "candidateMapper", mapper);
        var snapshot = new BossJobDataEntity();
        snapshot.setEncryptId("604");
        snapshot.setRecruitmentStatus("在招");
        assertFalse(boss.observeBossJob(snapshot));
        var before = mapper.lastObservation(first.getId());

        service.setExclusion(first.getId(), Map.of("revision", 0, "excluded", true));
        assertTrue(mapper.candidateCare(List.of(first.getId(), old.getId())).stream().allMatch(c -> c.excluded()));
        assertNotNull(service.recordCandidate(job("liepin", "深圳", "https://www.liepin.com/job/604.shtml")));
        assertNotNull(service.recordCandidate(job("boss", "深圳", url.replace("604", "6040"))));
        CandidateRadar.run(service, () -> {
            service.noteUnavailableDetail("604");
            snapshot.setRecruitmentStatus("已关闭");
            assertFalse(boss.observeBossJob(snapshot));
        });
        assertFalse(boss.isPostingClosed("604"));
        assertEquals(before, mapper.lastObservation(first.getId()));
        assertNull(mapper.lastObservation(old.getId()));
        service.setExclusion(old.getId(), Map.of("revision", 1, "excluded", false));
        assertFalse(service.isPostingExcluded("boss", "604", null));
        assertTrue(mapper.candidateCare(List.of(first.getId(), old.getId())).stream().noneMatch(c -> c.archived()));
    }

    @Test
    void thirtyDaysWithoutObservationIsNotClosureAndEditingDoesNotRefreshIt() throws Exception {
        var item = service.recordCandidate(job("liepin", "杭州", "https://www.liepin.com/job/9931.shtml"));
        var fact = mapper.lastObservation(item.getId());
        var old = java.time.LocalDateTime.now().minusDays(31).toString();
        mapper.saveObservation(new JobMatchCandidateEntity.RadarFact(item.getId(), fact.roundId(), "REPEAT", old,
                null, null, null, null, null, null, false));
        http.perform(put("/api/match/candidates/" + item.getId() + "/greeting").contentType("application/json")
                        .content("{\"expectedGreetingDraft\":\"\",\"greetingDraft\":\"人工核实\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.care.stale").value(true))
                .andExpect(jsonPath("$.data.deliveryReview.revision").doesNotExist())
                .andExpect(jsonPath("$.data.deliveryReview.blockedReason").value("超过 30 天没有新观察，请重新抓岗核实"));
        http.perform(get("/api/match/candidates?lane=STALE&review=true")).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].decision").value("MATCH"))
                .andExpect(jsonPath("$.items[0].care.stale").value(true))
                .andExpect(jsonPath("$.items[0].deliveryReview.blockedReason").value("超过 30 天没有新观察，请重新抓岗核实"));
        assertTrue(service.findCandidatesByIds(List.of(item.getId())).isEmpty());
        assertEquals(0, service.countPendingMatchedCandidates());
        var totals = (Map<?, ?>) service.getAnalytics("all").get("totals");
        assertEquals(0, totals.get("matchPending"));
        assertEquals(88L, totals.get("avgMatchScore"), "暂停投递不抹去已评分记录");
        service.recordCandidate(job("liepin", "杭州", item.getJobUrl()));
        http.perform(get("/api/match/candidates?lane=STALE")).andExpect(jsonPath("$.total").value(0));
        assertEquals(1, service.countPendingMatchedCandidates());
        assertEquals("人工核实", mapper.selectById(item.getId()).getGreetingDraft());
    }

    @Test
    void radarShowsOnlyObservedChangesNotEditsAndFiltersBeforePagination() throws Exception {
        var row = job("liepin", "上海", "https://www.liepin.com/job/201.shtml");
        row.setSalary("12-16K");
        Long id = service.recordCandidate(row).getId();
        http.perform(get("/api/match/candidates?radar=ROUND"))
                .andExpect(jsonPath("$.round.newCount").value(1))
                .andExpect(jsonPath("$.items[0].radar.kind").value("NEW"))
                .andExpect(jsonPath("$.items[0].radar.observedAt").isNotEmpty());
        service.recordCandidate(row);
        http.perform(get("/api/match/candidates?radar=REPEAT"))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.round.newCount").value(0));
        var cheaper = job("liepin", "上海", row.getJobUrl());
        cheaper.setSalary("11-15K");
        cheaper.setJdSummary("新增渠道分析");
        cheaper.setScore(60);
        service.recordCandidate(cheaper);
        mapper.saveGreeting(id, "人工编辑", "", java.time.LocalDateTime.now().plusDays(1));
        http.perform(get("/api/match/candidates?radar=CHANGED"))
                .andExpect(jsonPath("$.round.changed").value(1))
                .andExpect(jsonPath("$.items[0].radar.recordedJd").value("新增渠道分析"))
                .andExpect(jsonPath("$.items[0].radar.recordedSalary").value("11-15K"))
                .andExpect(jsonPath("$.items[0].radar.previousSalary").value("12-16K"))
                .andExpect(jsonPath("$.items[0].radar.previousJd").value("数据建模与 SQL 分析"));
        service.recordCandidate(job("liepin", "上海", "https://www.liepin.com/job/202.shtml"));
        service.recordCandidate(job("liepin", "杭州", "https://www.liepin.com/job/203.shtml"));
        http.perform(get("/api/match/candidates?radar=ROUND&size=1")).andExpect(jsonPath("$.total").value(1));
        http.perform(get("/api/match/candidates?radar=REPOST")).andExpect(jsonPath("$.total").value(0));
        http.perform(get("/api/match/candidates?radar=INVALID")).andExpect(status().isBadRequest());
        http.perform(get("/api/match/candidates?sort=INVALID")).andExpect(status().isBadRequest());
        assertEquals(3, service.clearCandidates("liepin"));
        http.perform(get("/api/match/candidates")).andExpect(jsonPath("$.round.observed").value(0));
    }

    @Test
    void legacyBossClosureUsesTheUniqueExactDetailIdNotAPartialOrAmbiguousMatch() throws Exception {
        var boss = new BossService(null, null, null, null, observations, null);
        ReflectionTestUtils.setField(boss, "candidateMapper", mapper);
        var onlyUrl = job("boss", "上海", "https://www.zhipin.com/job_detail/p_12.html?source=old");
        mapper.insert(onlyUrl);
        var similar = job("boss", "上海", "https://www.zhipin.com/job_detail/p_123.html");
        mapper.insert(similar);
        var listPage = job("boss", "上海", "https://www.zhipin.com/web/geek/job?jobId=p_12");
        mapper.insert(listPage);
        var closed = new BossJobDataEntity();
        closed.setEncryptId("p_12");
        closed.setRecruitmentStatus("已关闭");
        CandidateRadar.run(service, () -> assertTrue(boss.observeBossJob(closed)));
        http.perform(get("/api/match/candidates?radar=CLOSED"))
                .andExpect(jsonPath("$.round.closed").value(1))
                .andExpect(jsonPath("$.items[0].id").value(onlyUrl.getId()))
                .andExpect(jsonPath("$.items[0].decision").value("SKIP_CLOSED"));
        assertNull(mapper.lastObservation(similar.getId()));
        assertNull(mapper.lastObservation(listPage.getId()));
        assertNull(mapper.selectById(onlyUrl.getId()).getPostingKey(), "观察不得改写旧版材料");
        mapper.insert(job("boss", "上海", onlyUrl.getJobUrl()));
        CandidateRadar.run(service, () -> CandidateRadar.observeBoss(mapper, "p_12", "CLOSED", false));
        assertEquals(0, ((Number) service.roundSummary(null).get("observed")).intValue());
    }

    @Test
    void sameRoundReportsOnlyNetChangesAndDoesNotEraseAnActionWhenValuesRevert() {
        var original = job("liepin", "上海", "https://www.liepin.com/job/505.shtml");
        original.setSalary("12-16K");
        var id = service.recordCandidate(original).getId();
        CandidateRadar.run(service, () -> {
            var changed = job("liepin", "上海", original.getJobUrl());
            changed.setSalary("15-18K");
            changed.setJdSummary("增加 ERP");
            service.recordCandidate(changed);
            changed.setSalary(original.getSalary());
            service.recordCandidate(changed);
            var partial = mapper.lastObservation(id);
            assertEquals("CHANGED", partial.kind());
            assertNull(partial.previousSalary());
            assertNull(partial.recordedSalary());
            assertEquals(original.getJdSummary(), partial.previousJd());
            // 点击关联的材料可以早于最新观察；不得用旧快照覆盖本轮详情的变化。
            assertTrue(service.markCandidateAction(original));
            assertEquals("增加 ERP", mapper.lastObservation(id).recordedJd());
            assertEquals("CHANGED", mapper.lastObservation(id).kind());
            service.recordCandidate(original);
            var reverted = mapper.lastObservation(id);
            assertEquals("REPEAT", reverted.kind());
            assertNull(reverted.previousJd());
            assertNull(reverted.recordedJd());
            assertTrue(reverted.actionPending());
            assertEquals(0, ((Number) service.roundSummary(null).get("changed")).intValue());
        });
    }

    @Test
    void noAiPreviewCountsOnlyObservedRowsFromThisRoundAndSeparatesManualWork() {
        var settings = (ConfigService) ReflectionTestUtils.getField(service, "configService");
        var earlier = job("liepin", "广州", "https://www.liepin.com/job/701.shtml");
        earlier.setDecision("NO_AI");
        earlier.setScore(0);
        service.recordCandidate(earlier);
        assertTrue(service.unscoredPreview(null, null).contains("暂不可用"), "缺少本轮编号时不复用上一轮");
        CandidateRadar.run(service, () -> {
            var id = CandidateRadar.currentId();
            assertEquals("本轮观察 0 岗，待本人核对 0 岗", service.unscoredPreview(id, null));
            for (int i = 0; i < 5; i++) {
                var next = job("liepin", "苏州", "https://www.liepin.com/job/82" + i + ".shtml");
                next.setDecision(i == 4 ? "SCORE_FAILED" : "NO_AI");
                next.setScore(0);
                var saved = service.recordCandidate(next);
                switch (i) {
                    case 0 -> service.recordCandidate(next);
                    case 1 -> service.saveCare(saved.getId(), Map.of("revision", 0, "archived", true,
                            "commuteMinutes", 10, "answers", Map.of()));
                    case 2 -> when(settings.getConfigValue("DELIVERY_AUTOMATIC_REVIEWED")).thenReturn("[" + saved.getId() + "]");
                    case 3 -> assertTrue(service.markCandidateAction(saved));
                    default -> assertEquals("SCORE_FAILED", saved.getDecision());
                }
            }
            var other = job("zhilian", "深圳", "https://www.zhaopin.com/jobdetail/583.htm");
            other.setDecision("NO_AI");
            other.setScore(0);
            service.recordCandidate(other);
            assertTrue(service.markCandidateAction(earlier), "纯操作不算本轮观察");
            assertEquals("本轮观察 5 岗，待本人核对 1 岗", service.unscoredPreview(id, "liepin"));
            assertEquals("本轮观察 1 岗，待本人核对 1 岗", service.unscoredPreview(id, "zhilian"));
            assertEquals("本轮观察 6 岗，待本人核对 2 岗", service.unscoredPreview(id, null));
            assertTrue(service.unscoredPreview(id + 1, null).contains("暂不可用"));
            when(settings.getConfigValue("DELIVERY_AUTOMATIC_REVIEWED")).thenReturn("broken");
            assertTrue(service.unscoredPreview(id, null).contains("暂不可用"));
            var ai = mock(AiService.class);
            when(ai.scoringKey()).thenReturn(AiService.ScoringKey.PRESENT, AiService.ScoringKey.INVALID);
            var withKey = withAi(ai);
            assertNull(withKey.unscoredPreview(id, null));
            assertTrue(withKey.unscoredPreview(id, null).contains("配置异常"));
        });
    }

    @Test
    void observationsAreGroupedAcrossBrowserThreadsAndEmptyRunsNeverRepeatOldResults() throws Exception {
        var data = job("liepin", "广州", "https://www.liepin.com/job/505.shtml");
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            CandidateRadar.run(service, () -> {
                service.recordCandidate(data);
                var browser = CandidateRadar.capture(service, () -> false, () -> {
                    service.recordCandidate(data);
                    service.recordCandidate(data);
                    service.recordCandidate(job("zhilian", "苏州", "https://www.zhaopin.com/jobdetail/135.htm"));
                    return 2;
                });
                assertEquals(2, assertDoesNotThrow(() -> executor.submit(browser).get()));
            });
            assertNull(executor.submit(CandidateRadar::currentId).get());
        }
        http.perform(get("/api/match/candidates?radar=ROUND&sort=SEEN&size=1"))
                .andExpect(jsonPath("$.round.observed").value(2)).andExpect(jsonPath("$.round.newCount").value(2))
                .andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.items.length()").value(1));
        CandidateRadar.run(service, () -> { });
        http.perform(get("/api/match/candidates?radar=ROUND")).andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.round.newCount").value(0));
        http.perform(get("/api/match/candidates?roundId=1&radar=NEW")).andExpect(jsonPath("$.total").value(2));
        var original = mapper.selectById(data.getId());
        original.setCreatedAt(java.time.LocalDateTime.now().minusDays(1));
        mapper.updateById(original);
        service.recordCandidate(job("liepin", "广州", "https://www.liepin.com/job/508.shtml"));
        http.perform(get("/api/match/candidates?radar=REPOST")).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].radar.repostOf").value(data.getId()));
        var action = mapper.lastObservation(data.getId());
        mapper.saveObservation(new JobMatchCandidateEntity.RadarFact(data.getId(), action.roundId(), "REPEAT",
                action.observedAt(), null, null, null, null, null, null, true));
        service.beginRound();
        service.recordCandidate(data);
        for (int i = 0; i < 22; i++) service.beginRound();
        assertEquals(20, mapper.recentRounds().size());
        assertNotNull(mapper.lastObservation(data.getId()));
        assertTrue(mapper.hasAction(data.getId()), "超过 20 轮后仍保留待核实动作证据");
        http.perform(get("/api/match/candidates?roundId=1&radar=ROUND")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false)).andExpect(jsonPath("$.items").doesNotExist());
        http.perform(get("/api/match/candidates?roundId=0")).andExpect(status().isBadRequest());
    }

    @Test
    void selectedRoundKeepsItsOwnOrderingEvenWhenAnEarlierRowIsObservedAgain() throws Exception {
        var first = job("liepin", "上海", "https://www.liepin.com/job/715.shtml");
        var second = job("liepin", "南京", "https://www.liepin.com/job/716.shtml");
        CandidateRadar.run(service, () -> {
            service.recordCandidate(first);
            service.recordCandidate(second);
        });
        service.recordCandidate(first);
        http.perform(get("/api/match/candidates?sort=SEEN&roundId=1&radar=ROUND&size=1"))
                .andExpect(jsonPath("$.total").value(2)).andExpect(jsonPath("$.items[0].id").value(second.getId()));
        http.perform(get("/api/match/candidates?sort=SEEN&size=1"))
                .andExpect(jsonPath("$.items[0].id").value(first.getId()));
        var at = "2026-11-25T13:00:00";
        assertEquals(java.time.LocalDateTime.parse("2026-11-23T00:00:00"), CandidateView.activeSince(
                new JobMatchCandidateEntity.BossFacts("本周活跃", at, null, false, null, null)));
        assertNull(CandidateView.activeSince(new JobMatchCandidateEntity.BossFacts("在线", "未知", null, false, null, null)));
    }

    @Test
    void blindSampleIsIndependentOfScoresContainsRejectedJobsAndOmitsDecisionHints() throws Exception {
        var low = job("liepin", "广州", "https://www.liepin.com/job/703.shtml");
        low.setScore(39);
        low.setDecision("SKIP_AI");
        low.setMatchedEvidence("带有评分的说明");
        service.recordCandidate(low);
        var high = job("liepin", "杭州", "https://www.liepin.com/job/704.shtml");
        service.recordCandidate(high);
        var blocked = job("liepin", "深圳", "https://www.liepin.com/job/705.shtml");
        blocked.setDecision("SKIP_BLACKLIST");
        service.recordCandidate(blocked);
        String uri = "/api/match/blind-sample?page=1";
        var sample = http.perform(get(uri)).andExpect(status().isOk()).andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items[*].score").doesNotExist())
                .andExpect(jsonPath("$.items[*].decision").doesNotExist())
                .andExpect(jsonPath("$.items[*].matchedEvidence").doesNotExist())
                .andExpect(jsonPath("$.items[*].riskReason").doesNotExist())
                .andExpect(jsonPath("$.items[*].greetingDraft").doesNotExist())
                .andExpect(jsonPath("$.items[*].deliveryReview").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        low.setScore(99);
        low.setDecision("MATCH");
        service.recordCandidate(low);
        assertEquals(sample, http.perform(get(uri)).andReturn().getResponse().getContentAsString());
        http.perform(get("/api/match/blind-sample?page=0")).andExpect(status().isBadRequest());
    }

    @Test
    void actionHandoffOnlyProjectsIdentityAndActualClickWithoutClaimingReceipt() throws Exception {
        var row = service.recordCandidate(job("liepin", "成都", "https://www.liepin.com/job/512.shtml"));
        http.perform(get("/api/match/pending-actions")).andExpect(jsonPath("$.items").isEmpty());
        service.markCandidateAction(row);
        http.perform(get("/api/match/pending-actions"))
                .andExpect(jsonPath("$.items[0].id").value(row.getId()))
                .andExpect(jsonPath("$.items[0].kind").value("CONTACT_CLICK"))
                .andExpect(jsonPath("$.items[0].day").isNotEmpty())
                .andExpect(jsonPath("$.items[0].deliveryTrace").doesNotExist())
                .andExpect(jsonPath("$.items[0].greetingDraft").doesNotExist())
                .andExpect(jsonPath("$.items[0].jdSummary").doesNotExist());
        http.perform(get("/api/match/candidates?radar=ACTION"))
                .andExpect(jsonPath("$.round.actions").value(1)).andExpect(jsonPath("$.round.observed").value(0));
        http.perform(get("/api/match/candidates?radar=ROUND"))
                .andExpect(jsonPath("$.total").value(0)).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void recordingAnActionIsNotReversedOrRetriedIfTheSeparateRadarWriteFails() {
        var delegate = mock(JobMatchCandidateMapper.class, org.mockito.AdditionalAnswers.delegatesTo(mapper));
        var pool = new ResumeMatchService(delegate, mock(ConfigService.class), null, null, null, null, null, new ObjectMapper());
        var row = service.recordCandidate(job("liepin", "成都", "https://www.liepin.com/job/517.shtml"));
        doThrow(new IllegalStateException("synthetic write failure")).when(delegate).saveObservation(any());
        CandidateRadar.run(pool, () -> {
            assertTrue(pool.markCandidateAction(row));
            assertTrue(CandidateRadar.actionCountIncomplete());
            assertFalse(pool.markCandidateAction(mapper.selectById(row.getId())));
        });
        assertFalse(CandidateRadar.actionCountIncomplete());
        assertEquals("CONTACT_CLICK", mapper.selectById(row.getId()).getDeliveryTrace().kind());
        verify(delegate, times(1)).recordFirstAction(eq(row.getId()), any(), any());
    }

    @Test
    void newDigestNeverRepeatsInventoryOnAnEmptyRoundOrIncludesPrivateMaterials() {
        var row = job("liepin", "广州", "https://www.liepin.com/job/608.shtml");
        row.setMatchedEvidence("不应外发的个人经历");
        row.setResumeLabel("私有版本名称");
        var scheduler = new ScheduledDeliveryService(null, service, null, null, null, null, null, null, null, new JobStartGate());
        CandidateRadar.run(service, () -> {
            service.recordCandidate(row);
            service.recordCandidate(row);
            String digest = scheduler.buildWeChatDigest("测试", "scan");
            assertTrue(digest.contains("新发现 1"));
            assertFalse(digest.contains("个人经历") || digest.contains("私有版本") || digest.contains("127.0.0.1"));
        });
        CandidateRadar.run(service, () -> {
            String digest = scheduler.buildWeChatDigest("空轮次", "scan");
            assertTrue(digest.contains("新发现 0") && digest.contains("达标待投 1"));
            assertFalse(digest.contains("示例公司") || digest.contains("Top ") || digest.contains("127.0.0.1"));
        });
    }

    @Test
    void reserveOnlyRestrictsPreviewAndRejectsInvalidInputs() throws Exception {
        var cfg = mock(ConfigService.class);
        var risk = mock(AccountRiskService.class);
        var pool = new ResumeMatchService(mapper, cfg, null, null, null, null, null, new ObjectMapper());
        ReflectionTestUtils.setField(pool, "accountRiskService", risk);
        int max = pool.createSafetyGuard(null).getMaxCardClicksPerHour();
        when(risk.getHourlyCardClickCount()).thenReturn(max - 2);
        assertNull(pool.bossStartBlock(true));
        when(cfg.getConfigValue("BOSS_PREVIEW_RESERVE")).thenReturn("2");
        assertNotNull(pool.bossStartBlock(true));
        assertNull(pool.bossStartBlock(false));
        for (String invalid : List.of("-1", "1.5", "null", "10000", "\"3\"")) {
            http.perform(put("/api/match/profile").contentType("application/json")
                    .content("{\"previewReserve\":" + invalid + "}")).andExpect(status().isBadRequest());
        }
    }

    @Test
    void currentThresholdGovernsPendingPagesCountsShortlistAndSelectionButNotHistory() throws Exception {
        var settings = mock(ConfigService.class);
        var pool = new ResumeMatchService(mapper, settings, null, null, null, null, null, new ObjectMapper());
        var api = MockMvcBuilders.standaloneSetup(new ResumeMatchController(pool, null)).build();
        var original = job("51job", "上海", "https://we.51job.com/pc/jobdetail?jobId=123");
        original.setScore(75);
        var id = pool.recordCandidate(original).getId();
        when(settings.getConfigValue(ResumeMatchService.KEY_MIN_SCORE)).thenReturn("75");
        assertEquals(1, pool.findCandidatesByIds(List.of(id)).size());
        when(settings.getConfigValue(ResumeMatchService.KEY_MIN_SCORE)).thenReturn("85");
        api.perform(get("/api/match/candidates?decision=PENDING&minScore=60"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        api.perform(get("/api/match/analytics"))
                .andExpect(jsonPath("$.data.totals.matchPending").value(0))
                .andExpect(jsonPath("$.data.totals.matched").value(1));
        assertTrue(pool.findCandidatesByIds(List.of(id)).isEmpty());
        assertEquals(0, pool.countPendingMatchedCandidates());
        assertTrue(pool.getTopPendingCandidates(8).isEmpty());
        api.perform(get("/api/match/candidates?decision=MATCH"))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].score").value(75));
        when(settings.getConfigValue(ResumeMatchService.KEY_MIN_SCORE)).thenReturn("70");
        assertEquals(1, pool.findCandidatesByIds(List.of(id)).size());
        original.setDecision("SKIP_AI");
        pool.recordCandidate(original);
        assertTrue(pool.findCandidatesByIds(List.of(id)).isEmpty());
    }

    @Test
    void queuedSelectionChecksAllRowsBeforeTheFirstActionThenOnlyTheCurrentRow() {
        var first = service.recordCandidate(job("liepin", "上海", "https://www.liepin.com/job/101.shtml"));
        var second = service.recordCandidate(job("liepin", "北京", "https://www.liepin.com/job/102.shtml"));
        var ids = List.of(first.getId(), second.getId());
        var batch = service.findCandidatesByIds(ids);
        assertEquals(2, batch.size());
        assertTrue(DeliverySelection.readyForItem(service, batch, 0, "liepin"));
        assertFalse(DeliverySelection.readyForItem(service, batch, 0, "51job"));
        assertFalse(DeliverySelection.readyForItem(service, List.of(batch.getFirst(), batch.getFirst()), 0, "liepin"));
        var changed = mapper.selectById(batch.getLast().getId());
        changed.setJdSummary("更新过的职责");
        service.recordCandidate(changed);
        assertFalse(DeliverySelection.readyForItem(service, batch, 0, "liepin"));
        assertFalse(DeliverySelection.readyForItem(service, batch, 1, "liepin"));
        var refreshed = service.findCandidatesByIds(ids);
        assertTrue(DeliverySelection.readyForItem(service, refreshed, 0, "liepin"));
        assertTrue(service.markCandidateAction(refreshed.getFirst()));
        assertTrue(DeliverySelection.readyForItem(service, refreshed, 1, "liepin"));
        assertFalse(DeliverySelection.readyForItem(service, refreshed, 0, "liepin"));
    }

    @Test
    void crossPlatformSelectionChecksTheLastActionOnNonBossPlatformsToo() {
        var first = service.recordCandidate(job("liepin", "北京", "https://www.liepin.com/job/123.shtml"));
        for (String platform : List.of("51job", "zhilian")) {
            String url = platform.equals("51job") ? "https://we.51job.com/pc/jobdetail?jobId=123"
                    : "https://www.zhaopin.com/jobdetail/abc.htm";
            service.recordCandidate(job(platform, "北京", url));
        }
        var ids = mapper.selectList(null).stream().map(JobMatchCandidateEntity::getId).toList();
        assertEquals(3, service.findCandidatesByIds(ids).size());
        assertTrue(service.markCandidateAction(first));
        assertTrue(service.findCandidatesByIds(ids).isEmpty(), "前一平台刚刚操作，后续两平台都应阻止");
    }

    @Test
    void selectionReviewTracksJobAndResumeEvenWithUnchangedGreeting() throws Exception {
        var row = job("51job", "深圳", "https://we.51job.com/pc/jobdetail?jobId=123");
        row.setResumeVersionId("version-one");
        row.setGreetingDraft("相同的草稿");
        service.recordCandidate(row);
        String first = revision();
        row.setResumeVersionId("version-two");
        service.recordCandidate(row);
        String second = revision();
        assertNotEquals(first, second);
        row.setJdSummary("另一份岗位说明");
        service.recordCandidate(row);
        assertNotEquals(second, revision());
    }

    private String revision() throws Exception {
        var result = http.perform(get("/api/match/candidates?review=true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].deliveryReview.revision").isNotEmpty())
                .andReturn().getResponse();
        return new ObjectMapper().readTree(result.getContentAsByteArray()).path("items").path(0)
                .path("deliveryReview").path("revision").asText();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void fiveHttpEntrypointsRequireFreshCompleteReviewsBeforeStartingAnyWorker(boolean manual) throws Exception {
        var settings = (ConfigService) ReflectionTestUtils.getField(service, "configService");
        var queue = new java.util.concurrent.atomic.AtomicReference<String>();
        when(settings.getConfigValue(SelectedDeliveryQueue.KEY)).thenAnswer(inv -> queue.get());
        when(settings.updateConfig(eq(SelectedDeliveryQueue.KEY), anyString())).thenAnswer(inv -> {
            queue.set(inv.getArgument(1));
            return true;
        });
        var browser = mock(com.getjobs.worker.manager.PlaywrightManager.class);
        when(browser.isLoggedIn(anyString())).thenReturn(true);
        var boss = mock(com.getjobs.worker.service.BossJobService.class);
        ReflectionTestUtils.setField(service, "accountRiskService", mock(AccountRiskService.class));
        var liepin = mock(com.getjobs.worker.service.LiepinJobService.class);
        var zhilian = mock(com.getjobs.worker.service.ZhilianJobService.class);
        var jobs = mock(com.getjobs.worker.service.Job51JobService.class);
        for (var worker : List.of(boss, liepin, jobs, zhilian)) {
            when(worker.startAsync(eq(false), isNull(), anyList(), any())).thenReturn(true);
        }
        var scheduler = new ScheduledDeliveryService(mock(ConfigService.class), service, null, null, browser,
                boss, liepin, jobs, zhilian, new com.getjobs.worker.service.JobStartGate());
        var jobsApi = new com.getjobs.application.controller.JobController(null, jobs, browser, null);
        var liepinApi = new com.getjobs.application.controller.LiepinController();
        var zhilianApi = new com.getjobs.application.controller.ZhilianController();
        ReflectionTestUtils.setField(liepinApi, "liepinJobService", liepin);
        ReflectionTestUtils.setField(zhilianApi, "zhilianJobService", zhilian);
        for (Object api : List.of(liepinApi, zhilianApi)) ReflectionTestUtils.setField(api, "playwrightManager", browser);
        for (Object api : List.of(liepinApi, zhilianApi, jobsApi)) ReflectionTestUtils.setField(api, "resumeMatchService", service);
        http = MockMvcBuilders.standaloneSetup(new ResumeMatchController(service, scheduler),
                new com.getjobs.application.controller.BossController(boss, browser, null, service),
                jobsApi, liepinApi, zhilianApi).build();
        var urls = Map.of("boss", "https://www.zhipin.com/job_detail/abc.html",
                "liepin", "https://www.liepin.com/job/222.shtml", "51job", "https://we.51job.com/pc/jobdetail?jobId=333",
                "zhilian", "https://www.zhaopin.com/jobdetail/444.htm");
        var json = new ObjectMapper();
        try (var async = mockStatic(java.util.concurrent.CompletableFuture.class)) {
            for (String platform : List.of("boss", "liepin", "51job", "zhilian", "match")) {
                String target = platform.equals("match") ? "boss" : platform;
                var row = job(target, "苏州", urls.get(target));
                if (manual) {
                    row.setDecision("NO_AI");
                    row.setScore(0);
                }
                row.setGreetingDraft("已核对");
                var recorded = service.recordCandidate(row);
                long id = recorded.getId();
                String key = Long.toString(id);
                String path = "/api/" + platform + "/deliver-selected";
                var data = http.perform(get("/api/match/candidates?review=true&candidateId=" + id + "&manual=" + manual))
                        .andExpect(status().isOk()).andReturn().getResponse();
                var item = json.readTree(data.getContentAsByteArray()).path("items").get(0);
                String revision = item.path("deliveryReview").path("revision").asText();
                assertTrue(revision.matches("[a-f0-9]{64}"));
                var body = Map.<String, Object>of("candidateIds", List.of(id), "sameAccount", true, "manual", manual,
                        "expectedGreetings", Map.of(key, item.path("greetingDraft").asText()),
                        "expectedReviews", Map.of(key, revision));
                var serialized = json.writeValueAsBytes(body);
                var invalid = new java.util.HashMap<>(body);
                invalid.remove("sameAccount");
                http.perform(post(path).contentType("application/json").content(json.writeValueAsBytes(invalid)))
                        .andExpect(status().isBadRequest());
                invalid.put("sameAccount", "true");
                http.perform(post(path).contentType("application/json").content(json.writeValueAsBytes(invalid)))
                        .andExpect(status().isBadRequest());
                invalid.put("sameAccount", true);
                invalid.put("manual", !manual);
                http.perform(post(path).contentType("application/json").content(json.writeValueAsBytes(invalid)))
                        .andExpect(status().isConflict());
                http.perform(post(path).contentType("application/json").content("{\"candidateIds\":[" + id + "]}"))
                        .andExpect(status().is4xxClientError());
                if (!target.equals("boss")) {
                    http.perform(post("/api/boss/deliver-selected").contentType("application/json").content(serialized))
                            .andExpect(status().isConflict());
                }
                row.setJdSummary("补充职责 " + platform);
                service.recordCandidate(row);
                http.perform(post(path).contentType("application/json").content(serialized)).andExpect(status().isConflict());
                assertFalse(scheduler.isQueueRunning());
                assertEquals(0, mapper.selectById(id).getDelivered());
                row.setJdSummary("数据建模与 SQL 分析");
                service.recordCandidate(row);
                when(settings.getConfigValue("DELIVERY_AUTOMATIC_REVIEWED")).thenReturn("[" + id + "]");
                http.perform(post(path).contentType("application/json").content(serialized)).andExpect(status().isConflict());
                var staleRetry = new java.util.HashMap<>(body);
                staleRetry.put("confirmedRetry", "0".repeat(64));
                http.perform(post(path).contentType("application/json").content(json.writeValueAsBytes(staleRetry)))
                        .andExpect(status().isConflict());
                assertFalse(scheduler.isQueueRunning());
                when(settings.getConfigValue("DELIVERY_AUTOMATIC_REVIEWED")).thenReturn(null);
                http.perform(post(path).contentType("application/json").content(serialized))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true));
            }
            async.verify(() -> java.util.concurrent.CompletableFuture.runAsync(any(Runnable.class)), times(1));
            assertEquals("WAITING", json.readTree(queue.get()).at("/items/0/state").asText());
            for (var worker : List.of(boss, liepin, jobs, zhilian)) {
                verify(worker, times(1)).startAsync(eq(false), isNull(), anyList(), any());
            }
            verify(jobs, never()).executeSelectedDelivery(anyList(), any());
            verify(liepin, never()).executeSelectedDelivery(anyList(), any());
            verify(zhilian, never()).executeSelectedDelivery(anyList(), any());
        }
    }

    @Test
    void bossReviewBindsRealGreetingAndSameNameImageAndSurvivesOnlyItsOwnTextClick(@TempDir Path dir) throws Exception {
        var config = new com.getjobs.worker.boss.BossConfig();
        config.setSayHi("平台默认问候");
        config.setAllowRepeatChat(true);
        config.setRepeatChatMessages("  已确认跟进  ");
        var boss = mock(BossService.class);
        when(boss.loadBossConfig()).thenReturn(config);
        var settings = mock(ConfigService.class);
        var pool = new ResumeMatchService(mapper, settings, null, boss, null, null, null, new ObjectMapper());
        Path image = dir.resolve("resume.png");
        var images = spy(new BossResumeImageService());
        doReturn(Optional.of(image)).when(images).getCurrentImagePath();
        ReflectionTestUtils.setField(pool, "bossResumeImageService", images);
        http = MockMvcBuilders.standaloneSetup(new ResumeMatchController(pool, null)).build();
        var row = pool.recordCandidate(job("boss", "深圳", "https://www.zhipin.com/job_detail/fixture.html"));
        var ids = List.of(row.getId());
        http.perform(get("/api/match/candidates")).andExpect(jsonPath("$.items[0].deliveryReview").doesNotExist());
        String noPicture = revision();
        verify(images, never()).snapshot();
        config.setSendImgResume(true);
        http.perform(get("/api/match/candidates?review=true"))
                .andExpect(jsonPath("$.items[0].deliveryReview.blockedReason").isNotEmpty());
        var pixel = new java.awt.image.BufferedImage(2, 1, java.awt.image.BufferedImage.TYPE_INT_RGB);
        assertTrue(javax.imageio.ImageIO.write(pixel, "png", image.toFile()));
        byte[] original = java.nio.file.Files.readAllBytes(image);
        String picture = revision();
        assertNotEquals(noPicture, picture);
        var originalJob = pool.findCandidatesByIds(ids).getFirst();
        assertTrue(pool.isSelectionCurrent(originalJob));
        assertEquals("已确认跟进", originalJob.getDeliveryReview().repeatMessage());
        http.perform(get("/api/match/candidates?review=true")).andExpect(jsonPath("$.items[0].deliveryReview.message").value("平台默认问候"))
                .andExpect(jsonPath("$.items[0].deliveryReview.imageName").value("resume.png"))
                .andExpect(jsonPath("$.items[0].deliveryReview.imageDigest").doesNotExist())
                .andExpect(jsonPath("$.items[0].deliveryReview.bytes").doesNotExist());
        String preview = "/api/match/candidates/" + row.getId() + "/review-image?revision=" + picture;
        assertArrayEquals(original, http.perform(get(preview)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        config.setSayHi("后来换的问候");
        assertFalse(pool.isSelectionCurrent(originalJob));
        config.setSayHi("平台默认问候");
        config.setRepeatChatMessages("另一条跟进");
        assertFalse(pool.isSelectionCurrent(originalJob));
        config.setRepeatChatMessages("已确认跟进");
        pixel.setRGB(0, 0, 0xffffff);
        assertTrue(javax.imageio.ImageIO.write(pixel, "png", image.toFile()));
        assertFalse(pool.isSelectionCurrent(originalJob));
        http.perform(get(preview)).andExpect(status().isConflict());
        java.nio.file.Files.write(image, original);
        assertTrue(pool.isSelectionCurrent(originalJob));
        originalJob.setGreetingDraft(originalJob.getDeliveryReview().message());
        assertTrue(pool.markCandidateAction(originalJob));
        assertFalse(pool.isSelectionCurrent(originalJob));
        assertTrue(pool.isAttachmentCurrent(originalJob));
        var autoJob = job("boss", "深圳", "https://www.zhipin.com/job_detail/auto_greet.html");
        autoJob.setGreetingDraft("未发出的专属稿");
        long autoId = pool.recordCandidate(autoJob).getId();
        var auto = pool.findCandidatesByIds(List.of(autoId)).getFirst();
        assertTrue(pool.isSelectionCurrent(auto));
        auto.setGreetingDraft(null); // 平台代发，留痕不能冒用预览稿；数据库原稿仍属于用户。
        assertTrue(pool.markCandidateAction(auto));
        assertTrue(pool.isAttachmentCurrent(auto));
        var noAi = job("boss", "深圳", "https://www.zhipin.com/job_detail/manual_greet.html");
        noAi.setDecision("NO_AI");
        noAi.setScore(0);
        long manualId = pool.recordCandidate(noAi).getId();
        var manual = pool.findCandidatesByIds(List.of(manualId), true).getFirst();
        var manualReview = manual.getDeliveryReview();
        assertEquals("平台默认问候", manualReview.message());
        assertArrayEquals(original, pool.reviewedImage(manualId, manualReview.revision()).bytes());
        assertTrue(pool.isSelectionCurrent(manual));
        var updated = pool.updateCandidateGreeting(manualId, "本人按岗位写的问候", "");
        assertEquals("本人按岗位写的问候", updated.getDeliveryReview().message());
        assertFalse(pool.isSelectionCurrent(manual), "编辑话术后旧核对单立即失效");
        pool.recordCandidate(noAi);
        manual = pool.findCandidatesByIds(List.of(manualId), true).getFirst();
        assertEquals(updated.getDeliveryReview(), manual.getDeliveryReview(), "再次预览不能覆盖手写问候");
        assertTrue(pool.isSelectionCurrent(manual));
        assertTrue(pool.markCandidateAction(manual));
        assertFalse(pool.isSelectionCurrent(manual));
        assertTrue(pool.isAttachmentCurrent(manual));
        assertEquals("未发出的专属稿", mapper.selectById(autoId).getGreetingDraft());
        assertNotEquals("未发出的专属稿", mapper.selectById(autoId).getDeliveryTrace().greetingDraft());
        config.setSendImgResume(false);
        assertFalse(pool.isAttachmentCurrent(auto));
        assertFalse(pool.isAttachmentCurrent(originalJob));
        var plain = job("boss", "深圳", "https://www.zhipin.com/job_detail/plain_greet.html");
        plain.setGreetingDraft("原稿");
        long plainId = pool.recordCandidate(plain).getId();
        var text = pool.findCandidatesByIds(List.of(plainId)).getFirst();
        assertTrue(pool.markCandidateAction(text));
        assertTrue(pool.isRecordedSelectionCurrent(text));
        assertFalse(pool.isAttachmentCurrent(text));
        pool.updateCandidateGreeting(plainId, "另一窗口的修改", "原稿");
        assertFalse(pool.isRecordedSelectionCurrent(text));
        config.setSendImgResume(true);
        when(settings.getConfigValue(ResumeMatchService.KEY_MIN_SCORE)).thenReturn("95");
        assertFalse(pool.isAttachmentCurrent(originalJob));
        assertEquals(1, mapper.selectById(row.getId()).getDelivered());
    }

    @Test
    void selectedTargetRequiresAnUnambiguousDetailPageNotJustAPlatformUrl() {
        var row = job("51job", "广州", "https://we.51job.com/pc/jobdetail?jobId=111");
        assertTrue(DeliverySelection.matchesTarget(row, "https://jobs.51job.com/guangzhou/111.html?from=demo"));
        assertFalse(DeliverySelection.matchesTarget(row, "https://we.51job.com/pc/search?jobId=111"));
        assertFalse(DeliverySelection.matchesTarget(row, row.getJobUrl() + "&jobId=222"));
        assertFalse(DeliverySelection.matchesTarget(row, "https://www.liepin.com/job/111.shtml"));
        assertFalse(DeliverySelection.matchesTarget(row, "https://jobs.51job.com/guangzhou/222.html"));
    }

    @Test
    void hardPreFilterRevokesEligibilityWithoutErasingReviewedMaterials() {
        var original = job("boss", "深圳", "https://www.zhipin.com/job_detail/filter1.html");
        original.setGreetingDraft("核对过的草稿");
        original.setMatchedEvidence("SQL 实战");
        var id = service.recordCandidate(original).getId();
        for (String decision : List.of("SKIP_SALARY", "SKIP_DUPLICATE", "SKIP_BLACKLIST", "SKIP_OUTSOURCING")) {
            var card = job("boss", "深圳", original.getJobUrl());
            card.setDecision(decision);
            card.setRiskReason("本轮明确拦截");
            card.setScore(0);
            card.setJdSummary("");
            service.recordCandidate(card);
            var saved = mapper.selectById(id);
            assertEquals(decision, saved.getDecision());
            assertEquals("本轮明确拦截", saved.getRiskReason());
            assertEquals(88, saved.getScore());
            assertEquals("SQL 实战", saved.getMatchedEvidence());
            assertEquals("核对过的草稿", saved.getGreetingDraft());
            assertEquals(original.getJdSummary(), saved.getJdSummary());
            assertTrue(service.findCandidatesByIds(List.of(id)).isEmpty());
            service.recordCandidate(original);
            assertEquals(1, service.findCandidatesByIds(List.of(id)).size());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void oneDedupPreferenceReadPerReviewAndFreshReadsOnNextRequest(boolean manual) {
        var settings = mock(ConfigService.class);
        var pool = new ResumeMatchService(mapper, settings, null, null, null, null, null, new ObjectMapper());
        var ids = new java.util.ArrayList<Long>();
        for (int i = 1; i <= 8; i++) {
            var row = job("liepin", "深圳", "https://www.liepin.com/job/9200" + i + ".shtml");
            if (manual) {
                row.setDecision("NO_AI");
                row.setScore(0);
            }
            ids.add(pool.recordCandidate(row).getId());
        }
        when(settings.getConfigValue(ResumeMatchService.KEY_CROSS_PLATFORM_DEDUP)).thenReturn("false", "true");
        var other = pool.recordCandidate(job("boss", "深圳", "https://www.zhipin.com/job_detail/dedup.html"));
        pool.markDeliveredById(other.getId());
        clearInvocations(settings);
        assertEquals(8, pool.findCandidatesByIds(ids, manual).size());
        verify(settings).getConfigValue(ResumeMatchService.KEY_CROSS_PLATFORM_DEDUP);
        assertTrue(pool.findCandidatesByIds(ids, manual).isEmpty());
        verify(settings, times(2)).getConfigValue(ResumeMatchService.KEY_CROSS_PLATFORM_DEDUP);
    }

    @Test
    void selectionChecksEvenALaterCrossPlatformActionAndRespectsTheOptOut() {
        var settings = mock(ConfigService.class);
        var pool = new ResumeMatchService(mapper, settings, null, null, null, null, null, new ObjectMapper());
        var current = pool.recordCandidate(job("boss", "深圳", "https://www.zhipin.com/job_detail/current.html"));
        var ids = List.of(current.getId());
        assertEquals(1, pool.findCandidatesByIds(ids).size());
        var sibling = pool.recordCandidate(job("boss", "深圳", "https://www.zhipin.com/job_detail/previous.html"));
        pool.markDeliveredById(sibling.getId());
        assertEquals(1, pool.findCandidatesByIds(ids).size(), "同平台由平台原规则决定");
        var other = pool.recordCandidate(job("liepin", "深圳", "https://www.liepin.com/job/123.shtml"));
        pool.markDeliveredById(other.getId());
        assertEquals("猎聘", pool.findDeliveredPlatformCrossPlatform("boss", current.getCompanyName(), current.getJobName()));
        assertTrue(pool.findCandidatesByIds(ids).isEmpty(), "同平台的旧记录不能遮住另一个平台的操作");
        when(settings.getConfigValue(ResumeMatchService.KEY_CROSS_PLATFORM_DEDUP)).thenReturn("false");
        assertEquals(1, pool.findCandidatesByIds(ids).size());
        assertEquals(0, mapper.selectById(current.getId()).getDelivered());
    }

    @Test
    void bossRefreshesEvidenceAndOnlyClosesTheExactPosting() throws Exception {
        var boss = new BossService(null, null, null, null, observations, null) {
            @Override public com.getjobs.worker.boss.BossConfig loadBossConfig() {
                return new com.getjobs.worker.boss.BossConfig();
            }
            @Override public java.util.Set<String> getBlacklistByType(String type) {
                return "company".equals(type) ? java.util.Set.of("测试中介") : java.util.Set.of();
            }
        };
        ReflectionTestUtils.setField(boss, "candidateMapper", mapper);
        var pool = new ResumeMatchService(mapper, mock(ConfigService.class), null, boss, null, null, null, new ObjectMapper());
        var api = MockMvcBuilders.standaloneSetup(new ResumeMatchController(pool, null)).build();
        var first = job("boss", "北京", "https://www.zhipin.com/job_detail/live1.html?source=1");
        first.setScore(85);
        first.setEncryptId("live1");
        first.setGreetingDraft("已有的草稿");
        var one = pool.recordCandidate(first);
        var two = pool.recordCandidate(job("boss", "北京", "https://www.zhipin.com/job_detail/live2.html"));
        var original = new BossJobDataEntity();
        original.setEncryptId("live1");
        original.setEncryptUserId("staff");
        original.setDeliveryStatus("已投递");
        original.setHrName("不能进入接口的原始姓名");
        original.setRecruitmentStatus("招聘中");
        original.setHrActiveStatus("本周活跃");
        assertFalse(boss.observeBossJob(original));
        var fresh = new BossJobDataEntity();
        fresh.setEncryptId("live1");
        fresh.setEncryptUserId("staff");
        fresh.setDeliveryStatus("未投递");
        fresh.setHrActiveStatus("刚刚活跃");
        fresh.setJobDescription("重扫后更新的职责");
        fresh.setRecruitmentStatus("招聘中");
        assertFalse(boss.observeBossJob(fresh));
        assertEquals(1, observations.countAllBossData());
        assertEquals("重扫后更新的职责", observations.selectById(original.getId()).getJobDescription());
        assertEquals("已投递", observations.selectById(original.getId()).getDeliveryStatus());
        api.perform(get("/api/match/candidates").param("candidateId", one.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].bossFacts.activity").value("刚刚活跃"))
                .andExpect(jsonPath("$.items[0].bossFacts.observedAt").isNotEmpty())
                .andExpect(jsonPath("$.items[0].bossFacts.hrName").doesNotExist());
        fresh.setRecruitmentStatus("该职位已关闭");
        assertTrue(boss.observeBossJob(fresh));
        api.perform(get("/api/match/candidates?radar=CLOSED")).andExpect(jsonPath("$.total").value(1));
        assertEquals(1, pool.listCandidates("boss", 0, true, "PENDING", null, false, false, 1, 25, null).total());
        assertEquals(List.of(two.getId()), pool.findCandidatesByIds(List.of(one.getId(), two.getId()))
                .stream().map(JobMatchCandidateEntity::getId).toList());
        assertEquals("已有的草稿", mapper.selectById(one.getId()).getGreetingDraft());
        assertEquals(0, mapper.selectById(one.getId()).getDelivered());
        api.perform(get("/api/match/candidates").param("decision", "SKIP_CLOSED"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].bossFacts.closed").value(true));
        fresh.setRecruitmentStatus(null);
        assertTrue(boss.observeBossJob(fresh));
        assertTrue(pool.findCandidatesByIds(List.of(one.getId())).isEmpty(), "未知不等于重新开放");
        fresh.setRecruitmentStatus("招聘中");
        assertFalse(boss.observeBossJob(fresh));
        api.perform(get("/api/match/candidates?radar=REOPENED"))
                .andExpect(jsonPath("$.items[0].radar.lastOpenAt").isNotEmpty());
        pool.noteUnavailableDetail("live1");
        api.perform(get("/api/match/candidates?radar=UNKNOWN"))
                .andExpect(jsonPath("$.items[0].bossFacts.closed").value(false))
                .andExpect(jsonPath("$.items[0].radar.lastOpenAt").isNotEmpty());
        api.perform(get("/api/match/candidates?sort=HR&size=1"))
                .andExpect(jsonPath("$.items[0].id").value(one.getId())).andExpect(jsonPath("$.total").value(2));
        api.perform(get("/api/match/candidates?signal=ACTIVE")).andExpect(jsonPath("$.total").value(1));
        assertEquals(1, pool.findCandidatesByIds(List.of(one.getId())).size());
        fresh.setEncryptUserId("another");
        fresh.setHrActiveStatus("昨天活跃");
        assertFalse(boss.observeBossJob(fresh));
        assertEquals(2, observations.countAllBossData());
        assertEquals("staff", observations.selectById(original.getId()).getEncryptUserId());
        assertEquals("刚刚活跃", observations.selectById(original.getId()).getHrActiveStatus());
        var blocked = job("boss", "厦门", "https://www.zhipin.com/job_detail/agency.html");
        blocked.setCompanyName("测试中介服务公司");
        blocked.setJobName("驻场外包工程师");
        pool.recordCandidate(blocked);
        api.perform(get("/api/match/candidates").param("candidateId", blocked.getId().toString()))
                .andExpect(jsonPath("$.items[0].bossFacts.blacklistReason").isNotEmpty())
                .andExpect(jsonPath("$.items[0].bossFacts.outsourcingReason").isNotEmpty());
        assertTrue(pool.findCandidatesByIds(List.of(blocked.getId())).isEmpty());
        for (var filter : List.of("BLOCKED", "OUTSOURCE")) {
            api.perform(get("/api/match/candidates").param("signal", filter).param("size", "1"))
                    .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].id").value(blocked.getId()));
        }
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
        var settings = mock(ConfigService.class);
        when(settings.getConfigValue(ResumeMatchService.KEY_MIN_SCORE)).thenReturn("80");
        return new ResumeMatchService(mapper, settings, ai, null, null, null, null, new ObjectMapper()) {
            @Override public SelectedResume selectBestResumeForJob(String title, String jd, String keyword) {
                return new SelectedResume("v1", "核对版", "合成的分析项目经验");
            }
        };
    }

    @Test
    void bulkGreetingFillIsExplicitAndOnlyWritesAnEmptyReviewedBossDraft() throws Exception {
        var ai = mock(AiService.class);
        var pool = withAi(ai);
        var settings = new com.getjobs.worker.boss.BossConfig();
        settings.setSayHi("默认问候");
        settings.setEnableAI(true);
        var boss = mock(BossService.class);
        when(boss.loadBossConfig()).thenReturn(settings);
        ReflectionTestUtils.setField(pool, "bossService", boss);
        var form = MockMvcBuilders.standaloneSetup(new ResumeMatchController(pool, null)).build();
        var job = job("boss", "深圳", "https://www.zhipin.com/job_detail/greeting.html");
        job.setMissingSkills("已核对的差距");
        job.setInterviewTips("已有面试准备");
        var id = service.recordCandidate(job).getId();
        var before = mapper.selectById(id);
        var preview = pool.findCandidatesByIds(List.of(id)).getFirst();
        String revision = preview.getDeliveryReview().revision();
        String path = "/api/match/candidates/" + id + "/greeting/fill";
        String body = "{\"confirmed\":true,\"revision\":\"" + revision + "\"}";
        form.perform(post(path).contentType("application/json").content("{}")).andExpect(status().isBadRequest());
        form.perform(post(path).contentType("application/json").content(body.replace(revision, "a".repeat(64))))
                .andExpect(status().isConflict());
        settings.setEnableAI(false);
        form.perform(post(path).contentType("application/json").content(body)).andExpect(status().isBadRequest());
        settings.setEnableAI(true);
        verifyNoInteractions(ai);
        when(ai.sendOnce(anyString())).thenAnswer(call -> {
            String prompt = call.getArgument(0);
            assertTrue(prompt.contains("数据建模与 SQL 分析") && prompt.contains("合成的分析项目经验"));
            return "{\"greetingDraft\":\"我做过相关分析项目，想了解贵团队的建模需求。\"}";
        });
        form.perform(post(path).contentType("application/json").content(body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(id)).andExpect(jsonPath("$.data.deliveryReview.message")
                        .value("我做过相关分析项目，想了解贵团队的建模需求。"));
        var after = mapper.selectById(id);
        assertEquals(before.getMissingSkills(), after.getMissingSkills());
        assertEquals(before.getInterviewTips(), after.getInterviewTips());
        assertEquals(before.getResumeVersionId(), after.getResumeVersionId());
        assertEquals(before.getScore(), after.getScore());
        assertEquals(0, after.getDelivered());
        var updated = pool.findCandidatesByIds(List.of(id)).getFirst();
        assertNotEquals(revision, updated.getDeliveryReview().revision());
        form.perform(post(path).contentType("application/json").content(body.replace(revision,
                updated.getDeliveryReview().revision()))).andExpect(status().isConflict());
        verify(ai, times(1)).sendOnce(anyString());
    }

    @Test
    void concurrentBulkGreetingForTheSameJobIsRefusedBeforeItCanBillTwice() throws Exception {
        var ai = mock(AiService.class);
        var pool = withAi(ai);
        var settings = new com.getjobs.worker.boss.BossConfig();
        settings.setSayHi("默认问候");
        settings.setEnableAI(true);
        var boss = mock(BossService.class);
        when(boss.loadBossConfig()).thenReturn(settings);
        ReflectionTestUtils.setField(pool, "bossService", boss);
        long id = service.recordCandidate(job("boss", "深圳", "https://www.zhipin.com/job_detail/parallel.html")).getId();
        String revision = pool.findCandidatesByIds(List.of(id)).getFirst().getDeliveryReview().revision();
        var started = new java.util.concurrent.CountDownLatch(1);
        var finish = new java.util.concurrent.CountDownLatch(1);
        when(ai.sendOnce(anyString())).thenAnswer(call -> {
            if (started.getCount() > 0) {
                started.countDown();
                assertTrue(finish.await(10, java.util.concurrent.TimeUnit.SECONDS));
            }
            return "{\"greetingDraft\":\"唯一授权的问候\"}";
        });
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> pool.fillCandidateGreeting(id, revision));
            try {
                assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
                assertNull(pool.pendingDelivery(), "等待模型不占用投递锁");
                assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                        () -> pool.fillCandidateGreeting(id, revision));
                verify(ai, times(1)).sendOnce(anyString());
            } finally {
                finish.countDown();
            }
            assertEquals("唯一授权的问候", first.get(5, java.util.concurrent.TimeUnit.SECONDS).getGreetingDraft());
            assertEquals("唯一授权的问候", mapper.selectById(id).getGreetingDraft());
        }
    }

    @Test
    void bulkGreetingMakesOnlyOneHttpRequestEvenOnRetryableOrProtocolErrors() throws Exception {
        var stub = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var statusCode = new java.util.concurrent.atomic.AtomicInteger(503);
        stub.createContext("/", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                byte[] body = "reasoning.summary".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(statusCode.get(), body.length);
                exchange.getResponseBody().write(body);
            }
        });
        stub.start();
        var store = mock(ConfigService.class);
        when(store.getAiConfigs()).thenReturn(Map.of("BASE_URL", "http://127.0.0.1:" + stub.getAddress().getPort(),
                "MODEL", "fixture", "API_KEY", "synthetic"));
        var ai = new AiService(store, null);
        try {
            var pool = withAi(ai);
            var settings = new com.getjobs.worker.boss.BossConfig();
            settings.setSayHi("合成问候");
            settings.setEnableAI(true);
            var boss = mock(BossService.class);
            when(boss.loadBossConfig()).thenReturn(settings);
            ReflectionTestUtils.setField(pool, "bossService", boss);
            long id = service.recordCandidate(job("boss", "深圳", "https://www.zhipin.com/job_detail/once.html")).getId();
            String revision = pool.findCandidatesByIds(List.of(id)).getFirst().getDeliveryReview().revision();
            for (int status : new int[]{503, 400}) {
                statusCode.set(status);
                calls.set(0);
                assertThrows(IllegalArgumentException.class, () -> pool.fillCandidateGreeting(id, revision));
                assertEquals(1, calls.get(), "每次确认每岗最多一次模型请求，不切协议、不自动重试");
                assertEquals("", mapper.selectById(id).getGreetingDraft());
            }
            assertEquals(0L, ai.getRuntimeStats().get("totalRetries"));
        } finally {
            ai.closeHttpClient();
            stub.stop(0);
        }
    }

    @Test
    void bulkGreetingRejectsMalformedAiAndCannotOverwriteAnEditDuringGeneration() throws Exception {
        var ai = mock(AiService.class);
        var pool = withAi(ai);
        var settings = new com.getjobs.worker.boss.BossConfig();
        settings.setSayHi("默认问候");
        settings.setEnableAI(true);
        var boss = mock(BossService.class);
        when(boss.loadBossConfig()).thenReturn(settings);
        ReflectionTestUtils.setField(pool, "bossService", boss);
        var form = MockMvcBuilders.standaloneSetup(new ResumeMatchController(pool, null)).build();
        Long id = service.recordCandidate(job("boss", "深圳", "https://www.zhipin.com/job_detail/second.html")).getId();
        var revision = pool.findCandidatesByIds(List.of(id)).getFirst().getDeliveryReview().revision();
        var body = "{\"confirmed\":true,\"revision\":\"" + revision + "\"}";
        var path = "/api/match/candidates/" + id + "/greeting/fill";
        when(ai.sendOnce(anyString())).thenReturn("{\"greetingDraft\":\"false\"}", "invalid")
                .thenAnswer(call -> {
                    service.updateCandidateGreeting(id, "人工修改", "");
                    return "{\"greetingDraft\":\"延迟返回的话术\"}";
                });
        for (int i = 0; i < 2; i++) {
            form.perform(post(path).contentType("application/json").content(body)).andExpect(status().isBadRequest());
            assertEquals("", mapper.selectById(id).getGreetingDraft());
        }
        form.perform(post(path).contentType("application/json").content(body)).andExpect(status().isConflict());
        assertEquals("人工修改", mapper.selectById(id).getGreetingDraft());
        verify(ai, times(3)).sendOnce(anyString());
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

    @Test void clearingCandidatesOnlyRemovesReviewedProtectionForActuallyDeletedRows() {
        var config = (ConfigService) ReflectionTestUtils.getField(service, "configService");
        var values = new java.util.HashMap<String, String>();
        when(config.getConfigValue(SelectedDeliveryQueue.KEY)).thenAnswer(inv -> values.get(SelectedDeliveryQueue.KEY));
        when(config.updateConfig(eq(SelectedDeliveryQueue.KEY), anyString())).thenAnswer(inv -> {
            values.put(SelectedDeliveryQueue.KEY, inv.getArgument(1));
            return true;
        });
        var queue = new SelectedDeliveryQueue(config, new ObjectMapper());
        var first = service.recordCandidate(job("liepin", "深圳", "https://www.liepin.com/job/111.shtml"));
        var second = service.recordCandidate(job("51job", "上海", "https://jobs.51job.com/shanghai/123.html"));
        for (var item : List.of(first, second)) {
            service.attachDeliveryReviews(List.of(item), 70);
            service.beginSelection(List.of(item));
            String hold = java.util.UUID.randomUUID().toString();
            queue.reserve(List.of(item), hold, values);
            var pending = new ResumeMatchService.PendingDelivery(hold, item.getPlatform(), List.of(item.getId()),
                    "2026-01-01T10:00", item.getSelectedBatchId());
            values.putAll(queue.complete(pending, SelectedDeliveryQueue.State.REVIEWED, SelectedDeliveryQueue.Reason.NONE));
        }
        assertEquals(java.util.Set.of(first.getId(), second.getId()), queue.load().reviewedIds());
        String key = "DELIVERY_AUTOMATIC_REVIEWED";
        values.put(key, "[" + first.getId() + "," + second.getId() + "]");
        when(config.getConfigValue(key)).thenAnswer(inv -> values.get(key));
        when(config.batchUpdateConfigs(anyMap())).thenAnswer(inv -> {
            Map<String, String> changes = inv.getArgument(0);
            values.putAll(changes);
            return changes.size();
        });
        assertEquals(1, service.clearCandidates("liepin"));
        assertEquals(java.util.Set.of(second.getId()), queue.load().reviewedIds());
        assertEquals("[" + second.getId() + "]", values.get(key));
        assertTrue(service.protectedFromAutomaticDelivery(second.getId()));
        assertEquals(1, service.clearCandidates("all"));
        assertTrue(queue.load().reviewedIds().isEmpty());
        assertEquals("[]", values.get(key));
    }

    @Test
    void refusalGuidanceIsLocalBoundedAndScopedToPlatformAndJobFamily() throws Exception {
        var ai = mock(AiService.class);
        when(ai.sendRequest(anyString())).thenReturn(
                "{\"greetingDraft\":\"合成草稿\",\"missingSkills\":\"SQL\",\"interviewTips\":\"准备项目\"}");
        var match = withAi(ai);
        var config = (ConfigService) ReflectionTestUtils.getField(match, "configService");
        var saved = new java.util.concurrent.atomic.AtomicReference<String>();
        when(config.getConfigValue(SelectedDeliveryQueue.KEY)).thenAnswer(inv -> saved.get());
        when(config.updateConfig(eq(SelectedDeliveryQueue.KEY), anyString())).thenAnswer(inv -> {
            saved.set(inv.getArgument(1));
            return true;
        });
        var original = job("liepin", "合成城市", "https://www.liepin.com/job/111.shtml");
        original.setCompanyName("拒绝历史公司不得外发");
        var old = match.recordCandidate(original);
        match.attachDeliveryReviews(List.of(old), 80);
        match.beginSelection(List.of(old));
        match.skipSelected(old, SelectedDeliveryQueue.Reason.EXPERIENCE);
        assertEquals(original.getCompanyName(), match.selectedBatch().items().getFirst().companyName());
        assertEquals(original.getJobName(), match.selectedBatch().items().getFirst().jobName());
        assertFalse(saved.get().contains(original.getCompanyName()));
        assertFalse(saved.get().contains(original.getJobName()));
        var next = match.recordCandidate(job("liepin", "新城市", "https://www.liepin.com/job/222.shtml"));
        match.attachDeliveryReviews(List.of(next), 80);
        match.beginSelection(List.of(next));
        verifyNoInteractions(ai);
        var queue = new SelectedDeliveryQueue(config, new ObjectMapper());
        assertTrue(queue.advice(next).contains("工作经历"));
        var unrelated = job("liepin", "合成城市", null);
        unrelated.setJobName("人力资源总监");
        assertNull(queue.advice(unrelated));
        assertNull(queue.advice(job("boss", "合成城市", null)));
        match.generateCandidateInsights(next.getId(), "");
        var prompt = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(ai).sendRequest(prompt.capture());
        assertTrue(prompt.getValue().contains("核对方向：工作经历"));
        assertFalse(prompt.getValue().contains(original.getCompanyName()));
        assertEquals(88, mapper.selectById(next.getId()).getScore());
        var json = new ObjectMapper();
        var record = json.readTree(saved.get());
        ((com.fasterxml.jackson.databind.node.ObjectNode) record.at("/hints/0"))
                .put("day", java.time.LocalDate.now().minusDays(30).toString());
        saved.set(record.toString());
        assertNull(queue.advice(next));
        saved.set("{损坏的队列");
        var stored = match.findCandidateById(next.getId());
        var edited = match.updateCandidateGreeting(next.getId(), "本人核实后的草稿", stored.getGreetingDraft());
        assertEquals("本人核实后的草稿", edited.getGreetingDraft());
        assertEquals("本人核实后的草稿", mapper.selectById(next.getId()).getGreetingDraft());
        assertThrows(IllegalStateException.class, () -> match.protectedFromAutomaticDelivery(next.getId()));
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
        when(ai.scoringKey()).thenReturn(AiService.ScoringKey.PRESENT);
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
        when(ai.sendRequest(anyString())).thenReturn("{}", "{}", "{\"replies\":[{\"content\":\"合成回复\"}]}");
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
        assertEquals("合成草稿", first.getDeliveryReview().message());
        assertTrue(insights.isSelectionCurrent(first));
        assertTrue(service.markCandidateAction(first));
        assertFalse(insights.isSelectionCurrent(first));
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
