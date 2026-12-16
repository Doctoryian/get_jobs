package com.getjobs.application.controller;

import com.getjobs.application.service.WorkspaceMirrorService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 浏览器个人工作台记录的本机 SQLite 镜像备份接口（受 LocalAccessConfiguration 保护）。
 */
@Slf4j
@RestController
@RequestMapping("/api/workspace/mirror")
@RequiredArgsConstructor
public class WorkspaceMirrorController {

    private final WorkspaceMirrorService mirrorService;

    @GetMapping("/meta")
    public ResponseEntity<Map<String, Object>> getMeta() {
        return ResponseEntity.ok(Map.of("success", true, "data", mirrorService.getMeta()));
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> getMirror() {
        return ResponseEntity.ok(Map.of("success", true, "data", mirrorService.getMirror()));
    }

    @PutMapping
    public ResponseEntity<Map<String, Object>> saveMirror(@RequestBody Map<String, Object> body) {
        try {
            String payload = body.get("payload") != null ? String.valueOf(body.get("payload")) : "";
            Map<String, Object> saved = mirrorService.saveMirror(payload);
            return ResponseEntity.ok(Map.of("success", true, "data", saved));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.warn("保存工作台本机镜像失败: {}", e.getMessage());
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "保存本机镜像失败"));
        }
    }
}
