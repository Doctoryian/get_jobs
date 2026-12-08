package com.getjobs.application.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

@Mapper
public interface JobMatchCandidateMapper extends BaseMapper<JobMatchCandidateEntity> {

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
