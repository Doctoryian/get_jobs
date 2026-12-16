package com.getjobs.application.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Map;

/**
 * 浏览器个人工作台数据本机 SQLite 镜像备份 Mapper（全参数化，无 ${} 拼接）。
 */
@Mapper
public interface WorkspaceMirrorMapper {

    @Update("""
            CREATE TABLE IF NOT EXISTS gj_workspace_mirror (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                payload_json TEXT NOT NULL,
                jobs_count INTEGER DEFAULT 0,
                resumes_count INTEGER DEFAULT 0,
                bytes_size INTEGER DEFAULT 0,
                updated_at TEXT NOT NULL
            )
            """)
    void createTableIfNotExists();

    @Select("SELECT payload_json, jobs_count, resumes_count, bytes_size, updated_at FROM gj_workspace_mirror WHERE id = 1 LIMIT 1")
    Map<String, Object> findMirror();

    @Select("SELECT jobs_count, resumes_count, bytes_size, updated_at FROM gj_workspace_mirror WHERE id = 1 LIMIT 1")
    Map<String, Object> findMirrorMeta();

    @Insert("""
            INSERT INTO gj_workspace_mirror (id, payload_json, jobs_count, resumes_count, bytes_size, updated_at)
            VALUES (1, #{payloadJson}, #{jobsCount}, #{resumesCount}, #{bytesSize}, #{updatedAt})
            ON CONFLICT(id) DO UPDATE SET
                payload_json = excluded.payload_json,
                jobs_count = excluded.jobs_count,
                resumes_count = excluded.resumes_count,
                bytes_size = excluded.bytes_size,
                updated_at = excluded.updated_at
            """)
    void upsertMirror(
            @Param("payloadJson") String payloadJson,
            @Param("jobsCount") int jobsCount,
            @Param("resumesCount") int resumesCount,
            @Param("bytesSize") int bytesSize,
            @Param("updatedAt") String updatedAt
    );
}
