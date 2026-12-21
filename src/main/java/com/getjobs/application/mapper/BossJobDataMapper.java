package com.getjobs.application.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.getjobs.application.entity.BossJobDataEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

@Mapper
public interface BossJobDataMapper extends BaseMapper<BossJobDataEntity> {

    record NameCount(String name, long cnt) {}

    @Select("PRAGMA table_info('boss_config')")
    List<Map<String, Object>> describeBossConfigColumns();

    @Update("ALTER TABLE boss_config ADD COLUMN allow_repeat_chat INTEGER NOT NULL DEFAULT 0")
    void addAllowRepeatChatColumn();

    @Update("ALTER TABLE boss_config ADD COLUMN repeat_chat_messages TEXT")
    void addRepeatChatMessagesColumn();

    @Select("PRAGMA table_info('boss_data')")
    List<Map<String, Object>> describeBossDataColumns();

    String BOSS_DATA_COLUMNS = """
            (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                encrypt_id TEXT,
                encrypt_user_id TEXT,
                company_name TEXT,
                job_name TEXT,
                salary TEXT,
                location TEXT,
                experience TEXT,
                degree TEXT,
                hr_name TEXT,
                hr_position TEXT,
                hr_active_status TEXT,
                delivery_status TEXT,
                job_description TEXT,
                job_url TEXT,
                recruitment_status TEXT,
                company_address TEXT,
                industry TEXT,
                introduce TEXT,
                financing_stage TEXT,
                company_scale TEXT,
                created_at TEXT,
                updated_at TEXT
            )
            """;

    @Update("CREATE TABLE boss_data_new " + BOSS_DATA_COLUMNS)
    void createBossDataNewTable();

    @Update("""
            INSERT INTO boss_data_new (
                id, encrypt_id, encrypt_user_id, company_name, job_name, salary, location, experience, degree,
                hr_name, hr_position, hr_active_status, delivery_status, job_description, job_url, recruitment_status,
                company_address, industry, introduce, financing_stage, company_scale, created_at, updated_at
            ) SELECT
                id, encrypt_id, encrypt_user_id, company_name, job_name, salary, location, experience, degree,
                hr_name, hr_position, hr_active_status, delivery_status, job_description, job_url, recruitment_status,
                company_address, industry, introduce, financing_stage, company_scale, created_at, updated_at
            FROM boss_data
            """)
    void copyBossDataToNewTable();

    @Update("DROP TABLE boss_data")
    void dropBossDataTable();

    @Update("ALTER TABLE boss_data_new RENAME TO boss_data")
    void renameBossDataNewTable();

    @Select("SELECT COUNT(*) FROM boss_data")
    long countAllBossData();

    @Select("SELECT COUNT(*) FROM boss_data WHERE delivery_status = #{status}")
    long countByDeliveryStatusValue(@Param("status") String status);

    @Select("SELECT salary FROM boss_data WHERE salary IS NOT NULL")
    List<String> listNonNullSalaries();

    @Select("SELECT delivery_status AS name, COUNT(*) AS cnt FROM boss_data GROUP BY delivery_status")
    List<NameCount> groupByDeliveryStatus();

    @Select("SELECT location AS name, COUNT(*) AS cnt FROM boss_data GROUP BY location ORDER BY cnt DESC LIMIT 10")
    List<NameCount> topLocations();

    @Select("SELECT industry AS name, COUNT(*) AS cnt FROM boss_data GROUP BY industry ORDER BY cnt DESC LIMIT 10")
    List<NameCount> topIndustries();

    @Select("SELECT company_name AS name, COUNT(*) AS cnt FROM boss_data GROUP BY company_name ORDER BY cnt DESC LIMIT 10")
    List<NameCount> topCompanies();

    @Select("SELECT experience AS name, COUNT(*) AS cnt FROM boss_data GROUP BY experience")
    List<NameCount> groupByExperience();

    @Select("SELECT degree AS name, COUNT(*) AS cnt FROM boss_data GROUP BY degree")
    List<NameCount> groupByDegree();

    @Select("SELECT substr(created_at, 1, 10) AS name, COUNT(*) AS cnt FROM boss_data GROUP BY name ORDER BY name")
    List<NameCount> groupByDailyTrend();

    @Select("SELECT TRIM(hr_active_status) AS name, COUNT(*) AS cnt FROM boss_data WHERE hr_active_status IS NOT NULL AND TRIM(hr_active_status) <> '' GROUP BY TRIM(hr_active_status)")
    List<NameCount> groupByHrActivity();

    @Update("PRAGMA wal_checkpoint(TRUNCATE)")
    void walCheckpoint();

    @Update("VACUUM")
    void vacuum();
}
