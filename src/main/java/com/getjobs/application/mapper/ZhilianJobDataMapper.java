package com.getjobs.application.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.getjobs.application.entity.ZhilianJobDataEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface ZhilianJobDataMapper extends BaseMapper<ZhilianJobDataEntity> {

    @Update("""
            CREATE TABLE IF NOT EXISTS zhilian_data (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                job_id VARCHAR(64),
                job_title VARCHAR(200),
                job_link VARCHAR(300),
                salary VARCHAR(100),
                location VARCHAR(100),
                experience VARCHAR(100),
                degree VARCHAR(100),
                company_name VARCHAR(200),
                delivery_status VARCHAR(20) DEFAULT '未投递',
                create_time DATETIME,
                update_time DATETIME
            )
            """)
    void createZhilianDataTableIfNotExists();
}