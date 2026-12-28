package com.getjobs.application.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.getjobs.application.entity.BossJobDataEntity;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Mapper
public interface JobMatchCandidateMapper extends BaseMapper<JobMatchCandidateEntity>, CandidateObservationQueries {
    record BatchLabel(Long id, String platform, String jobName, String companyName) {}

    @Select("""
            <script>SELECT id, platform, job_name, company_name FROM gj_job_match_candidate
            WHERE id IN <foreach item="id" collection="ids" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<BatchLabel> batchLabels(@Param("ids") List<Long> ids);

    // 旧版曾在评分出错时用门槛分放行。只识别旧版的固定文案，不凭分数猜测，不改写原始记录。
    String LEGACY_FAILURE = """
            (posting_key IS NULL AND (
              (decision = 'MATCH' AND matched_evidence IN ('AI空响应','AI调用异常降级放行',
                 '未注入 AI 服务，按基础规则放行','未配置个人简历/简介，按基础规则放行'))
              OR (decision = 'SKIP_AI' AND risk_reason LIKE 'AI调用异常已保守跳过：%')
            ))
            """;
    // 只用固定状态常量和平台编号关联。列表、分页、统计、定向操作共用同一判定，不抹去历史评分。
    String CLOSED_BOSS = """
            (platform = 'boss' AND coalesce(nullif(encrypt_id, ''),
                CASE WHEN posting_key LIKE 'id:%' THEN substr(posting_key, 4)
                     WHEN job_url LIKE 'https://www.zhipin.com/job_detail/%.html%'
                     THEN substr(job_url, length('https://www.zhipin.com/job_detail/') + 1,
                          instr(job_url, '.html') - length('https://www.zhipin.com/job_detail/') - 1) END)
             IN (SELECT encrypt_id FROM boss_data WHERE encrypt_id <> '' AND trim(recruitment_status) IN ('"""
            + String.join("','", BossJobDataEntity.CLOSED_LABELS) + "')))";
    String READ_DECISION = "(CASE WHEN " + CLOSED_BOSS + " THEN 'SKIP_CLOSED' WHEN "
            + LEGACY_FAILURE + " THEN 'SCORE_FAILED' ELSE decision END)";
    // 旧过滤记录用 10、15 等内部值排序，闭岗后也不能把它们标成历史匹配分。
    String READ_SCORE = "(CASE WHEN " + LEGACY_FAILURE + " OR (" + CLOSED_BOSS
            + " AND decision NOT IN ('MATCH', 'SKIP_AI')) THEN 0 ELSE score END)";
    String RECORDED_ACTION = "(delivery_trace IS NOT NULL OR id IN "
            + "(SELECT candidate_id FROM gj_candidate_observation WHERE action_pending=1))";

    static void selectPoolFields(QueryWrapper<JobMatchCandidateEntity> view) {
        var info = TableInfoHelper.getTableInfo(JobMatchCandidateEntity.class);
        String original = info.chooseSelect(field -> !List.of("decision", "score", "matched_evidence", "risk_reason")
                .contains(field.getColumn()));
        view.select(original, READ_DECISION + " AS decision", READ_SCORE + " AS score", RECORDED_ACTION + " AS recordedAction",
                "CASE WHEN " + LEGACY_FAILURE + " THEN '' ELSE matched_evidence END AS matched_evidence",
                "CASE WHEN " + LEGACY_FAILURE + " THEN '旧版评分异常，请重新评分' ELSE risk_reason END AS risk_reason");
    }

    static LambdaQueryWrapper<JobMatchCandidateEntity> analyticsFields() {
        return new QueryWrapper<JobMatchCandidateEntity>().select("id", "platform", "keyword", "delivered",
                "CASE WHEN " + READ_DECISION + "='MATCH' AND (" + HELD + " OR " + RECORDED_ACTION
                        + ") THEN 'MATCH_HELD' ELSE "
                        + READ_DECISION + " END AS decision", READ_SCORE + " AS score").lambda();
    }

    static void filterLane(LambdaQueryWrapper<JobMatchCandidateEntity> query, String lane) {
        if ("ACTED".equals(lane)) query.eq(JobMatchCandidateEntity::getDelivered, 1);
        else if (!"ALL".equals(lane)) {
            query.eq(JobMatchCandidateEntity::getDelivered, 0);
            String archived = "(" + ARCHIVED + " OR " + READ_DECISION + "='SKIP_CLOSED')";
            if ("EXCLUDED".equals(lane)) query.apply(EXCLUDED);
            else if ("ARCHIVED".equals(lane)) query.apply(archived);
            else {
                query.apply("NOT " + archived);
                query.apply(("STALE".equals(lane) ? "" : "NOT ") + STALE);
            }
        }
    }

    static void filterClearable(LambdaQueryWrapper<JobMatchCandidateEntity> query) {
        filterUnacted(query);
        query.apply("NOT " + EXCLUDED);
    }

    private static void filterUnacted(LambdaQueryWrapper<JobMatchCandidateEntity> query) {
        query.eq(JobMatchCandidateEntity::getDelivered, 0).apply("NOT " + RECORDED_ACTION);
    }

    static void filterManual(LambdaQueryWrapper<JobMatchCandidateEntity> query) {
        filterUnacted(query);
        filterDecision(query.apply("NOT " + HELD), "NO_AI");
    }

    static void filterDecision(LambdaQueryWrapper<JobMatchCandidateEntity> q, String decision) {
        q.apply(READ_DECISION + " = {0}", decision);
    }

    static void filterPending(LambdaQueryWrapper<JobMatchCandidateEntity> q, int minimum) {
        filterUnacted(q);
        filterDecision(q, "MATCH");
        q.between(JobMatchCandidateEntity::getScore, minimum, 100).apply("NOT " + HELD);
    }

    static void filterScored(LambdaQueryWrapper<JobMatchCandidateEntity> q, int minimum) {
        q.apply(READ_DECISION + " IN ('MATCH', 'SKIP_AI') AND score >= {0}", minimum);
    }

    static void filterUnscored(LambdaQueryWrapper<JobMatchCandidateEntity> q, boolean unscored) {
        String choices = "('SCORE_FAILED','NEEDS_REVIEW','MISSING_INFO','NO_AI')";
        if (unscored) q.apply(READ_DECISION + " IN " + choices);
        else q.apply(READ_DECISION + " NOT IN ('MATCH','SCORE_FAILED','NEEDS_REVIEW','MISSING_INFO','NO_AI')");
    }

    static void filterTags(LambdaQueryWrapper<JobMatchCandidateEntity> query, boolean hideRedFlags) {
        if (hideRedFlags) {
            query.apply("trim(coalesce(red_flag_tags, ''), ' ,，') = ''");
        }
    }

    // 候选查询引用观察表；从空库启动、尚未配置 BOSS 时也必须能读取其他平台。
    @Update("CREATE TABLE IF NOT EXISTS boss_data " + BossJobDataMapper.BOSS_DATA_COLUMNS)
    void ensureBossObservationTable();

    @Update("""
            CREATE TABLE IF NOT EXISTS gj_job_match_candidate (
                id                INTEGER PRIMARY KEY AUTOINCREMENT,
                platform          VARCHAR(32) NOT NULL,
                keyword           VARCHAR(100),
                company_name      VARCHAR(200) NOT NULL,
                job_name          VARCHAR(200) NOT NULL,
                salary            VARCHAR(100),
                location          VARCHAR(200),
                job_url           VARCHAR(500),
                encrypt_id        VARCHAR(128),
                posting_key       TEXT,
                jd_source         TEXT,
                delivery_trace    TEXT,
                jd_summary        TEXT,
                score             INTEGER NOT NULL DEFAULT 0,
                decision          VARCHAR(40) NOT NULL,
                matched_evidence  TEXT,
                risk_reason       TEXT,
                greeting_draft    TEXT,
                resume_version_id VARCHAR(128),
                resume_label      VARCHAR(120),
                missing_skills    TEXT,
                interview_tips    TEXT,
                benefit_tags      TEXT,
                red_flag_tags     TEXT,
                delivered         INTEGER NOT NULL DEFAULT 0,
                created_at        DATETIME DEFAULT CURRENT_TIMESTAMP,
                updated_at        DATETIME DEFAULT CURRENT_TIMESTAMP
            )
            """)
    void createTableIfNotExists();

    @Select("PRAGMA table_info(gj_job_match_candidate)")
    List<Map<String, Object>> listTableColumns();

    @Update("ALTER TABLE gj_job_match_candidate ADD COLUMN resume_version_id VARCHAR(128)")
    void addResumeVersionIdColumn();

    @Update("ALTER TABLE gj_job_match_candidate ADD COLUMN resume_label VARCHAR(120)")
    void addResumeLabelColumn();

    @Update("ALTER TABLE gj_job_match_candidate ADD COLUMN missing_skills TEXT")
    void addMissingSkillsColumn();

    @Update("ALTER TABLE gj_job_match_candidate ADD COLUMN interview_tips TEXT")
    void addInterviewTipsColumn();

    @Update("ALTER TABLE gj_job_match_candidate ADD COLUMN benefit_tags TEXT")
    void addBenefitTagsColumn();

    @Update("ALTER TABLE gj_job_match_candidate ADD COLUMN red_flag_tags TEXT")
    void addRedFlagTagsColumn();

    @Update("ALTER TABLE gj_job_match_candidate ADD COLUMN posting_key TEXT")
    void addPostingKeyColumn();

    @Update("ALTER TABLE gj_job_match_candidate ADD COLUMN jd_source TEXT")
    void addJdSourceColumn();

    @Update("ALTER TABLE gj_job_match_candidate ADD COLUMN delivery_trace TEXT")
    void addDeliveryTraceColumn();

    @Update("""
            CREATE UNIQUE INDEX IF NOT EXISTS gj_candidate_posting
            ON gj_job_match_candidate(platform, posting_key) WHERE posting_key IS NOT NULL
            """)
    void createPostingIndex();

    @Update("""
            UPDATE gj_job_match_candidate SET delivered = 1, updated_at = #{now},
            delivery_trace = #{trace,typeHandler=com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler}
            WHERE id = #{id} AND delivered = 0
            """)
    int recordFirstAction(@Param("id") long id, @Param("now") LocalDateTime now,
                          @Param("trace") JobMatchCandidateEntity.DeliveryTrace trace);

    @Update("""
            UPDATE gj_job_match_candidate
            SET delivery_trace = #{reported,typeHandler=com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler}
            WHERE id = #{id} AND platform = '51job' AND posting_key = #{postingKey} AND delivered = 1
            AND delivery_trace = #{clicked,typeHandler=com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler}
            """)
    int confirmBatchReceipt(@Param("id") long id, @Param("postingKey") String postingKey,
                            @Param("clicked") JobMatchCandidateEntity.DeliveryTrace clicked,
                            @Param("reported") JobMatchCandidateEntity.DeliveryTrace reported);

    @Update("""
            UPDATE gj_job_match_candidate SET greeting_draft = #{draft}, updated_at = #{now}
            WHERE id = #{id} AND COALESCE(greeting_draft, '') = #{expected}
            """)
    int saveGreeting(@Param("id") long id, @Param("draft") String draft,
                     @Param("expected") String expected, @Param("now") LocalDateTime now);

    // 补空稿不能回写评分、选用的简历或诊断。等待模型时发生的重扫、编辑或操作一律拒绝覆盖。
    @Update("""
            UPDATE gj_job_match_candidate SET greeting_draft = #{draft}, updated_at = #{now}
            WHERE id = #{before.id} AND platform = 'boss' AND delivered = 0 AND decision = 'MATCH'
              AND COALESCE(greeting_draft, '') = '' AND updated_at IS #{before.updatedAt}
              AND job_url IS #{before.jobUrl} AND posting_key IS #{before.postingKey}
              AND job_name IS #{before.jobName} AND company_name IS #{before.companyName}
              AND jd_summary IS #{before.jdSummary} AND resume_version_id IS #{before.resumeVersionId}
            """)
    int fillEmptyGreeting(@Param("before") JobMatchCandidateEntity before, @Param("draft") String draft,
                          @Param("now") LocalDateTime now);

    // 生成诊断期间可能发生重扫、换简历或用户手改草稿，不能用旧对象整行回写。
    @Update("""
            UPDATE gj_job_match_candidate
            SET greeting_draft = #{edit.greetingDraft}, missing_skills = #{edit.missingSkills},
                interview_tips = #{edit.interviewTips}, resume_version_id = #{edit.resumeVersionId},
                resume_label = #{edit.resumeLabel}, updated_at = #{edit.updatedAt}
            WHERE id = #{before.id} AND job_name IS #{before.jobName} AND company_name IS #{before.companyName}
              AND jd_summary IS #{before.jdSummary} AND resume_version_id IS #{before.resumeVersionId}
              AND greeting_draft IS #{before.greetingDraft} AND delivered = #{before.delivered}
            """)
    int saveInsightsIfCurrent(@Param("before") JobMatchCandidateEntity before,
                              @Param("edit") JobMatchCandidateEntity edit);

    @Select("SELECT platform, company_name AS companyName, job_name AS jobName FROM gj_job_match_candidate WHERE delivered = 1")
    List<Map<String, Object>> listDeliveredFromCandidates();

    @Select("SELECT 'boss' AS platform, company_name AS companyName, job_name AS jobName FROM boss_data WHERE delivery_status IN ('已投递','投递成功','DELIVERED')")
    List<Map<String, Object>> listDeliveredFromBoss();

    @Select("SELECT 'liepin' AS platform, comp_name AS companyName, job_title AS jobName FROM liepin_data WHERE delivered = 1")
    List<Map<String, Object>> listDeliveredFromLiepin();

    @Select("SELECT '51job' AS platform, comp_name AS companyName, job_title AS jobName FROM job51_data WHERE delivered = 1")
    List<Map<String, Object>> listDeliveredFromJob51();

    @Select("SELECT 'zhilian' AS platform, company_name AS companyName, job_title AS jobName FROM zhilian_data WHERE delivery_status IN ('已投递','投递成功','DELIVERED')")
    List<Map<String, Object>> listDeliveredFromZhilian();
}
