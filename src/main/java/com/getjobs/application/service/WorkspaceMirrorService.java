package com.getjobs.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.getjobs.application.mapper.WorkspaceMirrorMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 个人工作台浏览器记录的本机 SQLite 镜像备份服务：
 * 解决换浏览器/换端口/清缓存后工作台进度丢失问题，且完全由用户主动触发或显式开启自动镜像。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceMirrorService {

    private static final int MAX_PAYLOAD_BYTES = 4 * 1024 * 1024; // 4 MB 安全上限

    private final WorkspaceMirrorMapper mirrorMapper;
    private final ObjectMapper objectMapper;

    @PostConstruct
    public void ensureTable() {
        try {
            mirrorMapper.createTableIfNotExists();
        } catch (Exception e) {
            log.warn("初始化 gj_workspace_mirror 表失败: {}", e.getMessage());
        }
    }

    public Map<String, Object> getMeta() {
        Map<String, Object> row = mirrorMapper.findMirrorMeta();
        Map<String, Object> res = new LinkedHashMap<>();
        if (row == null) {
            res.put("exists", false);
            return res;
        }
        res.put("exists", true);
        res.put("jobsCount", row.get("jobs_count"));
        res.put("resumesCount", row.get("resumes_count"));
        res.put("bytesSize", row.get("bytes_size"));
        res.put("updatedAt", row.get("updated_at"));
        return res;
    }

    public Map<String, Object> getMirror() {
        Map<String, Object> row = mirrorMapper.findMirror();
        Map<String, Object> res = new LinkedHashMap<>();
        if (row == null) {
            res.put("exists", false);
            return res;
        }
        res.put("exists", true);
        res.put("payload", row.get("payload_json"));
        res.put("jobsCount", row.get("jobs_count"));
        res.put("resumesCount", row.get("resumes_count"));
        res.put("bytesSize", row.get("bytes_size"));
        res.put("updatedAt", row.get("updated_at"));
        return res;
    }

    public Map<String, Object> saveMirror(String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) {
            throw new IllegalArgumentException("工作台镜像内容不能为空");
        }
        byte[] bytes = payloadJson.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("工作台镜像体积超出上限（最大 4 MB）");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(payloadJson);
        } catch (Exception e) {
            throw new IllegalArgumentException("工作台镜像 JSON 格式无效");
        }
        if (root == null || !root.isObject() || !root.has("jobs") || !root.path("jobs").isArray()
                || !root.has("resumes") || !root.path("resumes").isArray()) {
            throw new IllegalArgumentException("工作台镜像缺少 jobs 或 resumes 结构");
        }
        int jobsCount = root.path("jobs").size();
        int resumesCount = root.path("resumes").size();
        String now = LocalDateTime.now().toString();
        mirrorMapper.upsertMirror(payloadJson, jobsCount, resumesCount, bytes.length, now);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("exists", true);
        res.put("jobsCount", jobsCount);
        res.put("resumesCount", resumesCount);
        res.put("bytesSize", bytes.length);
        res.put("updatedAt", now);
        return res;
    }
}
