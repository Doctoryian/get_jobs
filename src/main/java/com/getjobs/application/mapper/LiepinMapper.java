package com.getjobs.application.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.getjobs.application.entity.LiepinEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface LiepinMapper extends BaseMapper<LiepinEntity> {

    @Update("""
            CREATE TABLE IF NOT EXISTS liepin_data (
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
                hr_im_id          VARCHAR(64),
                delivered         INTEGER DEFAULT 0,
                create_time       DATETIME,
                update_time       DATETIME
            )
            """)
    void createLiepinDataTableIfNotExists();

    @Update("ALTER TABLE liepin_data ADD COLUMN delivered INTEGER DEFAULT 0")
    void addDeliveredColumnIfMissing();

    @Update("ALTER TABLE liepin_data DROP COLUMN job_function")
    void dropJobFunctionColumnIfPresent();

    @Update("ALTER TABLE liepin_data DROP COLUMN job_city")
    void dropJobCityColumnIfPresent();

    @Update("ALTER TABLE liepin_data DROP COLUMN comp_full_name")
    void dropCompFullNameColumnIfPresent();

    @Update("ALTER TABLE liepin_data DROP COLUMN comp_kind")
    void dropCompKindColumnIfPresent();

    @Insert("""
            INSERT OR IGNORE INTO liepin_data (
                job_id, job_title, job_link, job_salary_text, job_area, job_edu_req, job_exp_req, job_publish_time,
                comp_id, comp_name, comp_industry, comp_scale,
                hr_id, hr_name, hr_title, hr_im_id, delivered, create_time, update_time
            ) VALUES (
                #{jobId}, #{jobTitle}, #{jobLink}, #{jobSalaryText}, #{jobArea}, #{jobEduReq}, #{jobExpReq}, #{jobPublishTime},
                #{compId}, #{compName}, #{compIndustry}, #{compScale},
                #{hrId}, #{hrName}, #{hrTitle}, #{hrImId}, #{delivered}, #{createTime}, #{updateTime}
            )
            """)
    int insertIgnore(LiepinEntity entity);
}
