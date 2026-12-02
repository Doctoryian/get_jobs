package com.getjobs.application.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.getjobs.application.entity.CookieEntity;
import org.apache.ibatis.annotations.Update;

/**
 * Cookie Mapper接口
 */
public interface CookieMapper extends BaseMapper<CookieEntity> {

    @Update("""
            CREATE TABLE IF NOT EXISTS cookie (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                platform VARCHAR(50) NOT NULL,
                cookie_value TEXT NOT NULL,
                remark TEXT,
                created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
                updated_at DATETIME DEFAULT CURRENT_TIMESTAMP
            )
            """)
    void createCookieTableIfNotExists();

    @Update("CREATE UNIQUE INDEX IF NOT EXISTS idx_cookie_platform ON cookie(platform)")
    void createCookiePlatformIndexIfNotExists();
}
