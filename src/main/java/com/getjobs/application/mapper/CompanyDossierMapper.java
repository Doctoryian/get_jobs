package com.getjobs.application.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.getjobs.application.entity.CompanyDossierEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

/**
 * 本机企业档案与多平台已有企业字段聚合 Mapper（全参数化查询，无 ${} 拼接）。
 */
@Mapper
public interface CompanyDossierMapper extends BaseMapper<CompanyDossierEntity> {

    @Update("""
            CREATE TABLE IF NOT EXISTS gj_company_dossier (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                company_key TEXT NOT NULL UNIQUE,
                company_name TEXT NOT NULL,
                stance TEXT DEFAULT 'NONE',
                user_note TEXT DEFAULT '',
                established_date TEXT DEFAULT '',
                registered_capital TEXT DEFAULT '',
                insured_count TEXT DEFAULT '',
                operating_status TEXT DEFAULT '',
                legal_rep TEXT DEFAULT '',
                litigation_summary TEXT DEFAULT '',
                registry_source TEXT DEFAULT '',
                registry_updated_at TEXT DEFAULT '',
                ai_review_json TEXT DEFAULT '',
                ai_reviewed_at TEXT DEFAULT '',
                created_at TEXT DEFAULT (datetime('now','localtime')),
                updated_at TEXT DEFAULT (datetime('now','localtime'))
            )
            """)
    void createTableIfNotExists();

    @Update("CREATE UNIQUE INDEX IF NOT EXISTS idx_gj_company_dossier_key ON gj_company_dossier(company_key)")
    void createKeyIndexIfNotExists();

    @Select("SELECT * FROM gj_company_dossier WHERE company_key = #{companyKey} LIMIT 1")
    CompanyDossierEntity findByCompanyKey(@Param("companyKey") String companyKey);

    @Select("SELECT * FROM gj_company_dossier ORDER BY updated_at DESC")
    List<CompanyDossierEntity> listAllDossiers();

    @Select("""
            SELECT company_name, industry, company_scale, financing_stage, company_address,
                   introduce, hr_position, hr_active_status, updated_at
            FROM boss_data
            WHERE trim(company_name) = #{companyName}
            ORDER BY id DESC
            LIMIT 5
            """)
    List<Map<String, Object>> findBossCompanyFacts(@Param("companyName") String companyName);

    @Select("""
            SELECT company_name, industry, company_scale, financing_stage, company_address,
                   hr_position, hr_active_status
            FROM boss_data
            WHERE company_name IS NOT NULL AND trim(company_name) <> ''
            ORDER BY id DESC
            LIMIT 2000
            """)
    List<Map<String, Object>> listRecentBossCompanyFacts();

    @Select("""
            SELECT comp_name, comp_industry, comp_scale, hr_title
            FROM liepin_data
            WHERE trim(comp_name) = #{companyName}
            ORDER BY job_id DESC
            LIMIT 5
            """)
    List<Map<String, Object>> findLiepinCompanyFacts(@Param("companyName") String companyName);

    @Select("""
            SELECT comp_name, comp_industry, comp_scale, hr_title
            FROM job51_data
            WHERE trim(comp_name) = #{companyName}
            ORDER BY job_id DESC
            LIMIT 5
            """)
    List<Map<String, Object>> findJob51CompanyFacts(@Param("companyName") String companyName);

    @Select("""
            SELECT id, platform, job_name, salary, location, decision, score, delivered,
                   risk_reason, benefit_tags, red_flag_tags, jd_summary, job_url, created_at, updated_at
            FROM gj_job_match_candidate
            WHERE trim(company_name) = #{companyName}
            ORDER BY updated_at DESC, id DESC
            LIMIT 50
            """)
    List<Map<String, Object>> findCandidatePostingsByCompany(@Param("companyName") String companyName);

    @Select("""
            SELECT COUNT(*) FROM gj_candidate_observation o
            JOIN gj_job_match_candidate c ON c.id = o.candidate_id
            WHERE trim(c.company_name) = #{companyName}
              AND o.repost_of IS NOT NULL
            """)
    Integer countRepostsForCompany(@Param("companyName") String companyName);

    @Select("""
            SELECT COUNT(*) FROM gj_candidate_observation o
            JOIN gj_job_match_candidate c ON c.id = o.candidate_id
            WHERE trim(c.company_name) = #{companyName}
              AND o.previous_salary IS NOT NULL
              AND trim(o.previous_salary) <> ''
            """)
    Integer countSalaryChangesForCompany(@Param("companyName") String companyName);

    @Select("""
            SELECT c.company_name,
                   COUNT(DISTINCT c.id) AS posting_count,
                   SUM(CASE WHEN EXISTS (
                       SELECT 1 FROM gj_candidate_observation o
                       WHERE o.candidate_id = c.id AND o.repost_of IS NOT NULL
                   ) THEN 1 ELSE 0 END) AS repost_count
            FROM gj_job_match_candidate c
            WHERE c.company_name IS NOT NULL AND trim(c.company_name) <> ''
            GROUP BY trim(c.company_name)
            """)
    List<Map<String, Object>> listCompanyPostingCounts();

    @Select("SELECT name FROM sqlite_master WHERE type = 'table' AND name = #{tableName} LIMIT 1")
    String findTableName(@Param("tableName") String tableName);
}
