package com.getjobs.application.controller;

import com.getjobs.application.entity.AiEntity;
import com.getjobs.application.service.AiProviderCatalog;
import com.getjobs.application.service.AiService;
import com.getjobs.application.service.AppConfigStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * AI配置控制器
 * 提供AI配置管理的REST API接口
 */
@RestController
@RequestMapping("/api/ai")
@Slf4j
public class AiConfigController {


    @Autowired
    private AiService aiService;

    @Autowired
    private AppConfigStore configService;

    /**
     * 获取AI配置
     * @return AI配置信息
     */
    @GetMapping("/config")
    public ResponseEntity<Map<String, Object>> getAiConfig() {
        Map<String, Object> response = new HashMap<>();

        try {
            AiEntity aiEntity = aiService.getAiConfig();

            response.put("success", true);
            response.put("data", aiEntity);
            response.put("message", "获取AI配置成功");

            return ResponseEntity.ok(response);

        } catch (Exception e) {
            log.error("获取AI配置失败 ({})", e.getClass().getSimpleName());
            response.put("success", false);
            response.put("message", "获取AI配置失败");
            return ResponseEntity.internalServerError().body(response);
        }
    }

    /**
     * 保存或更新AI配置
     * @param requestBody 请求体包含introduce和prompt
     * @return 保存结果
     */
    @PostMapping("/config")
    public ResponseEntity<Map<String, Object>> saveAiConfig(@RequestBody Map<String, String> requestBody) {
        Map<String, Object> response = new HashMap<>();

        try {
            String introduce = requestBody.get("introduce");
            String prompt = requestBody.get("prompt");

            if (introduce == null || prompt == null) {
                response.put("success", false);
                response.put("message", "参数不完整，introduce和prompt不能为空");
                return ResponseEntity.badRequest().body(response);
            }

            AiEntity aiEntity = aiService.saveOrUpdateAiConfig(introduce, prompt);

            response.put("success", true);
            response.put("data", aiEntity);
            response.put("message", "保存AI配置成功");

            log.info("保存AI配置成功，ID: {}", aiEntity.getId());
            return ResponseEntity.ok(response);

        } catch (Exception e) {
            log.error("保存AI配置失败 ({})", e.getClass().getSimpleName());
            response.put("success", false);
            response.put("message", "保存AI配置失败");
            return ResponseEntity.internalServerError().body(response);
        }
    }

    /**
     * AI 运行统计与 24h 评分缓存命中情况（v2.4.0）
     */
    @GetMapping("/stats")
    public ResponseEntity<Map<String, Object>> stats() {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("success", true);
        response.put("data", aiService.getRuntimeStats());
        return ResponseEntity.ok(response);
    }

    /**
     * 健康检查接口
     * @return 服务状态
     */
    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> healthCheck() {
        Map<String, Object> response = new HashMap<>();
        response.put("success", true);
        response.put("service", "AiConfigController");
        response.put("status", "healthy");
        response.put("timestamp", System.currentTimeMillis());

        return ResponseEntity.ok(response);
    }

    /**
     * AI 文本生成测试接口（GET）
     * 示例：/api/ai/chat?content=你好，帮我写一句简洁的问候语
     */
    @GetMapping("/chat")
    public ResponseEntity<Map<String, Object>> chat(@RequestParam(name = "content") String content) {
        Map<String, Object> response = new HashMap<>();
        try {
            if (content == null || content.trim().isEmpty()) {
                response.put("success", false);
                response.put("message", "content 参数不能为空");
                return ResponseEntity.badRequest().body(response);
            }

            String reply = aiService.sendRequest(content.trim());
            response.put("success", true);
            response.put("data", reply);
            response.put("message", "AI 请求成功");
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("AI 请求失败 ({})", e.getClass().getSimpleName());
            response.put("success", false);
            response.put("message", "AI 请求失败，请检查供应商配置");
            return ResponseEntity.internalServerError().body(response);
        }
    }

    // ------------------------------------------------------------------
    // 多供应商：预设清单与切换
    // ------------------------------------------------------------------

    /**
     * 列出所有内置供应商预设、当前启用项，以及每个供应商的配置状态。
     * 自定义地址、模型和密钥只暴露配置状态。
     */
    @GetMapping("/providers")
    public ResponseEntity<Map<String, Object>> listProviders() {
        Map<String, Object> response = new HashMap<>();
        response.put("success", true);
        response.putAll(providerSnapshot());
        response.put("message", "获取AI供应商列表成功");
        return ResponseEntity.ok(response);
    }

    /**
     * 保存某个供应商的 baseUrl/model/apiKey，并可同时把它设为当前启用项。
     * <p>
     * 未传或留空的字段保持原值；兼容旧页面提交的打码值，不将其写回。
     */
    @PutMapping("/providers")
    public ResponseEntity<Map<String, Object>> saveProvider(@RequestBody Map<String, String> body) {
        Map<String, Object> response = new HashMap<>();
        try {
            String provider = body == null ? null : body.get("provider");
            AiProviderCatalog.Preset preset = AiProviderCatalog.byKey(provider);
            if (preset == null) {
                response.put("success", false);
                response.put("message", "未知的供应商");
                return ResponseEntity.badRequest().body(response);
            }
            String prefix = AiProviderCatalog.keyPrefix(preset.key());

            String baseUrl = trim(body.get("baseUrl"));
            if (!baseUrl.isEmpty()) {
                if (!AiService.isSafeBaseUrl(baseUrl)) {
                    response.put("success", false);
                    response.put("message", "Base URL 格式无效或指向受限地址");
                    return ResponseEntity.badRequest().body(response);
                }
                configService.updateConfig(prefix + "BASE_URL", baseUrl);
            }
            String model = trim(body.get("model"));
            if (!model.isEmpty()) {
                configService.updateConfig(prefix + "MODEL", model);
            }
            String apiKey = trim(body.get("apiKey"));
            if (!apiKey.isEmpty() && !apiKey.startsWith("****")) {
                configService.updateConfig(prefix + "API_KEY", apiKey);
            }

            boolean activate = "true".equalsIgnoreCase(trim(body.get("activate"))) || "1".equals(trim(body.get("activate")));
            if (activate) {
                configService.updateConfig("AI_PROVIDER", preset.key());
            }

            response.put("success", true);
            response.putAll(providerSnapshot());
            response.put("message", activate ? ("已切换到 " + preset.label()) : ("已保存 " + preset.label() + " 的配置"));
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("保存AI供应商配置失败 ({})", e.getClass().getSimpleName());
            response.put("success", false);
            response.put("message", "保存AI供应商配置失败");
            return ResponseEntity.internalServerError().body(response);
        }
    }

    private Map<String, Object> providerSnapshot() {
        Map<String, Object> out = new LinkedHashMap<>();
        AiProviderCatalog.Preset selection = AiProviderCatalog.byKey(configService.getActiveAiProvider());
        String active = selection == null ? "" : selection.key();
        List<Map<String, Object>> list = new ArrayList<>();
        for (AiProviderCatalog.Preset p : AiProviderCatalog.PRESETS) {
            Map<String, String> scoped = configService.readScopedAiConfig(p.key());
            boolean configured = !scoped.get("BASE_URL").isEmpty()
                    && !scoped.get("API_KEY").isEmpty()
                    && !scoped.get("MODEL").isEmpty();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", p.key());
            item.put("label", p.label());
            item.put("note", p.note());
            item.put("defaultBaseUrl", p.baseUrl());
            item.put("defaultModel", p.model());
            item.put("baseUrlConfigured", !scoped.get("BASE_URL").isEmpty());
            item.put("modelConfigured", !scoped.get("MODEL").isEmpty());
            item.put("apiKeyConfigured", !scoped.get("API_KEY").isEmpty());
            item.put("configured", configured);
            item.put("active", p.key().equals(active));
            list.add(item);
        }
        out.put("activeProvider", active);
        out.put("providers", list);
        String legacyKey = trim(configService.getConfigValue("API_KEY"));
        out.put("legacyConfigured", !legacyKey.isEmpty());
        return out;
    }

    private String trim(String s) {
        return s == null ? "" : s.trim();
    }

}
