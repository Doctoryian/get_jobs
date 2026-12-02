package com.getjobs.application.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.getjobs.application.entity.Job51Entity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface Job51Mapper extends BaseMapper<Job51Entity> {

    @Update("""
            CREATE TABLE IF NOT EXISTS job51_option (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                type VARCHAR(50),
                name VARCHAR(100),
                code VARCHAR(100),
                sort_order INTEGER,
                created_at DATETIME,
                updated_at DATETIME
            )
            """)
    void createJob51OptionTableIfNotExists();

    @Update("""
            CREATE TABLE IF NOT EXISTS job51_data (
                job_id            BIGINT PRIMARY KEY,
                job_title         VARCHAR(200),
                job_link          VARCHAR(300),
                job_salary_text   VARCHAR(100),
                job_area          VARCHAR(100),
                job_edu_req       VARCHAR(50),
                job_exp_req       VARCHAR(50),
                job_publish_time  VARCHAR(50),
                comp_id           BIGINT,
                comp_name         VARCHAR(200),
                comp_industry     VARCHAR(100),
                comp_scale        VARCHAR(50),
                hr_id             VARCHAR(64),
                hr_name           VARCHAR(50),
                hr_title          VARCHAR(100),
                delivered         INTEGER DEFAULT 0,
                create_time       TEXT,
                update_time       TEXT
            )
            """)
    void createJob51DataTableIfNotExists();

    @Update("ALTER TABLE job51_data ADD COLUMN delivered INTEGER DEFAULT 0")
    void addDeliveredColumnIfMissing();

    @Update("ALTER TABLE job51_data DROP COLUMN account_id")
    void dropAccountIdColumnIfPresent();

    @Insert("""
            INSERT OR IGNORE INTO job51_data (
                job_id, job_title, job_link, job_salary_text, job_area, job_edu_req, job_exp_req, job_publish_time,
                comp_id, comp_name, comp_industry, comp_scale,
                hr_id, hr_name, hr_title, delivered, create_time, update_time
            ) VALUES (
                #{jobId}, #{jobTitle}, #{jobLink}, #{jobSalaryText}, #{jobArea}, #{jobEduReq}, #{jobExpReq}, #{jobPublishTime},
                #{compId}, #{compName}, #{compIndustry}, #{compScale},
                #{hrId}, #{hrName}, #{hrTitle}, #{delivered}, #{createTime}, #{updateTime}
            )
            """)
    int insertIgnore(Job51Entity entity);

    @Update("UPDATE job51_data SET delivered = 1, update_time = #{updateTime} WHERE job_id = #{jobId}")
    int markDelivered(@Param("jobId") Long jobId, @Param("updateTime") String updateTime);

    @Update("PRAGMA wal_checkpoint(TRUNCATE)")
    void walCheckpoint();

    @Update("VACUUM")
    void vacuum();
}
