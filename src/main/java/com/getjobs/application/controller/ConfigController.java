package com.getjobs.application.controller;

import com.getjobs.application.service.AiService;
import com.getjobs.application.service.ConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.Set;

@Slf4j
@RestController
@RequestMapping("/api/config")
@RequiredArgsConstructor
public class ConfigController {
    private static final Set<String> EDITABLE = Set.of("BASE_URL", "API_KEY", "MODEL", "HOOK_URL", "BOT_IS_SEND");
    private final ConfigService configService;
    private final AiService aiService;

    @GetMapping
    public ResponseEntity<Map<String, Object>> getAllConfigs() {
        try {
            return ResponseEntity.ok(Map.of("success", true, "data", Map.of(
                    "baseUrlConfigured", hasValue("BASE_URL"),
                    "apiKeyConfigured", hasValue("API_KEY"),
                    "modelConfigured", hasValue("MODEL"),
                    "hookUrlConfigured", hasValue("HOOK_URL"),
                    "botEnabled", enabled(configService.getConfigValue("BOT_IS_SEND")))));
        } catch (Exception e) {
            return failed(e);
        }
    }

    @GetMapping("/{key}")
    public ResponseEntity<Map<String, Object>> getConfigByKey(@PathVariable String key) {
        if (!EDITABLE.contains(key)) {
            return ResponseEntity.notFound().build();
        }
        try {
            boolean status = "BOT_IS_SEND".equals(key)
                    ? enabled(configService.getConfigValue(key)) : hasValue(key);
            return ResponseEntity.ok(Map.of("success", true, "data", Map.of("key", key, "configured", status)));
        } catch (Exception e) {
            return failed(e);
        }
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> batchUpdateConfigs(@RequestBody Map<String, String> configs) {
        if (configs.isEmpty() || !EDITABLE.containsAll(configs.keySet()) || configs.containsValue(null)) {
            return badRequest();
        }
        try {
            int count = save(configs);
            return ResponseEntity.ok(Map.of("success", true, "message", "配置更新成功", "updateCount", count));
        } catch (IllegalArgumentException e) {
            return invalidAiSettings();
        } catch (Exception e) {
            return failed(e);
        }
    }

    @PutMapping("/{key}")
    public ResponseEntity<Map<String, Object>> updateConfig(
            @PathVariable String key, @RequestBody Map<String, String> body) {
        String value = body.get("value");
        if (!EDITABLE.contains(key) || value == null) {
            return badRequest();
        }
        try {
            save(Map.of(key, value));
            return ResponseEntity.ok(Map.of("success", true, "message", "配置更新成功"));
        } catch (IllegalArgumentException e) {
            return invalidAiSettings();
        } catch (Exception e) {
            return failed(e);
        }
    }

    private int save(Map<String, String> values) {
        boolean legacyAi = values.keySet().stream().anyMatch(Set.of("BASE_URL", "MODEL", "API_KEY")::contains)
                && configService.getActiveAiProvider().isEmpty();
        int count = configService.batchUpdateConfigs(values);
        if (legacyAi) aiService.clearScoreCache();
        return count;
    }

    private static ResponseEntity<Map<String, Object>> invalidAiSettings() {
        return ResponseEntity.badRequest().body(Map.of("success", false, "message",
                "请检查 AI 地址和密钥格式。更换地址时需同时重新输入或清除原密钥。"));
    }

    @GetMapping("/health")
    public Map<String, Object> healthCheck() {
        return Map.of("success", true, "service", "ConfigController", "status", "healthy",
                "timestamp", System.currentTimeMillis());
    }

    private boolean hasValue(String key) {
        String value = configService.getConfigValue(key);
        return value != null && !value.isBlank();
    }

    private static boolean enabled(String value) {
        return "true".equalsIgnoreCase(value) || "1".equals(value);
    }

    private static ResponseEntity<Map<String, Object>> badRequest() {
        return ResponseEntity.badRequest().body(Map.of("success", false, "message", "配置字段不支持或缺少值"));
    }

    private static ResponseEntity<Map<String, Object>> failed(Exception e) {
        log.error("环境配置读写失败 ({})", e.getClass().getSimpleName());
        return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "环境配置读写失败"));
    }
}
