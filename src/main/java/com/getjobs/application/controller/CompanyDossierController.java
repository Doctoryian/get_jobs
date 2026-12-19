package com.getjobs.application.controller;

import com.getjobs.application.service.CompanyDossierService;
import com.getjobs.application.service.ResumeMatchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 站内企业档案、五维风险测评与工商背调接口（受 LocalAccessConfiguration 保护）。
 */
@Slf4j
@RestController
@RequestMapping("/api/company")
@RequiredArgsConstructor
public class CompanyDossierController {

    private final CompanyDossierService companyDossierService;

    @Autowired(required = false)
    private ResumeMatchService resumeMatchService;

    @GetMapping("/dossier")
    public ResponseEntity<Map<String, Object>> getDossier(
            @RequestParam("name") String name,
            @RequestParam(value = "candidateId", required = false) Long candidateId
    ) {
        try {
            Map<String, Object> data = companyDossierService.getCompanyDossier(name, candidateId);
            return ResponseEntity.ok(Map.of("success", true, "data", data));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.warn("读取企业档案失败: {}", e.getMessage());
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "读取企业档案失败，请稍后重试"));
        }
    }

    @PutMapping("/dossier")
    public ResponseEntity<Map<String, Object>> saveDossier(@RequestBody Map<String, Object> body) {
        try {
            Map<String, Object> data = companyDossierService.saveDossier(body);
            if (Boolean.TRUE.equals(body.get("syncBlacklist"))
                    && "BLOCKED".equalsIgnoreCase(String.valueOf(body.getOrDefault("stance", "")))
                    && resumeMatchService != null) {
                String companyName = String.valueOf(body.getOrDefault("companyName", "")).trim();
                if (!companyName.isEmpty()) {
                    resumeMatchService.blacklistCompany(companyName);
                    Long candidateId = body.get("candidateId") instanceof Number n ? n.longValue() : null;
                    data = companyDossierService.getCompanyDossier(companyName, candidateId);
                }
            }
            return ResponseEntity.ok(Map.of("success", true, "data", data));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.warn("保存企业档案失败: {}", e.getMessage());
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "保存企业档案失败"));
        }
    }

    @PostMapping("/dossier/parse-text")
    public ResponseEntity<Map<String, Object>> parseRegistryText(@RequestBody Map<String, Object> body) {
        try {
            String companyName = body.get("companyName") != null ? String.valueOf(body.get("companyName")) : "";
            String rawText = body.get("rawText") != null ? String.valueOf(body.get("rawText")) : "";
            boolean save = Boolean.TRUE.equals(body.get("save"));
            Map<String, Object> parsed = companyDossierService.parseRegistryText(companyName, rawText, save);
            return ResponseEntity.ok(Map.of("success", true, "data", parsed));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.warn("解析工商文本失败: {}", e.getMessage());
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "解析失败，请核对粘贴内容"));
        }
    }

    @PostMapping("/dossier/ai-review")
    public ResponseEntity<Map<String, Object>> runAiReview(@RequestBody Map<String, Object> body) {
        try {
            String companyName = body.get("companyName") != null ? String.valueOf(body.get("companyName")) : "";
            Long candidateId = body.get("candidateId") instanceof Number n ? n.longValue() : null;
            Map<String, Object> data = companyDossierService.runAiDeepReview(companyName, candidateId);
            return ResponseEntity.ok(Map.of("success", true, "data", data));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.warn("AI 企业深评失败: {}", e.getMessage());
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "AI 企业深评失败，请检查模型配置后重试"));
        }
    }

    @PostMapping("/dossier/fetch-registry")
    public ResponseEntity<Map<String, Object>> fetchRegistry(@RequestBody Map<String, Object> body) {
        try {
            String companyName = body.get("companyName") != null ? String.valueOf(body.get("companyName")) : "";
            Long candidateId = body.get("candidateId") instanceof Number n ? n.longValue() : null;
            Map<String, Object> data = companyDossierService.fetchOfficialRegistry(companyName, candidateId);
            return ResponseEntity.ok(Map.of("success", true, "data", data));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.warn("工商 API 查询失败 ({})", e.getClass().getSimpleName());
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "工商接口查询失败，请检查网络或配置"));
        }
    }

    @GetMapping("/registry-config")
    public ResponseEntity<Map<String, Object>> getRegistryConfig() {
        return ResponseEntity.ok(Map.of("success", true, "data", companyDossierService.getRegistryApiConfig()));
    }

    @PutMapping("/registry-config")
    public ResponseEntity<Map<String, Object>> saveRegistryConfig(@RequestBody Map<String, Object> body) {
        try {
            if (!(body.get("apiUrl") instanceof String)
                    || (body.get("apiKey") != null && !(body.get("apiKey") instanceof String))
                    || (body.get("apiHeader") != null && !(body.get("apiHeader") instanceof String))
                    || (body.containsKey("clearKey") && !(body.get("clearKey") instanceof Boolean))) {
                throw new IllegalArgumentException("工商接口配置格式无效");
            }
            String apiUrl = body.get("apiUrl") != null ? String.valueOf(body.get("apiUrl")) : "";
            String apiKey = body.get("apiKey") != null ? String.valueOf(body.get("apiKey")) : null;
            String apiHeader = body.get("apiHeader") != null ? String.valueOf(body.get("apiHeader")) : "Authorization";
            boolean clearKey = Boolean.TRUE.equals(body.get("clearKey"));
            Map<String, Object> saved = companyDossierService.saveRegistryApiConfig(apiUrl, apiKey, apiHeader, clearKey);
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("success", true);
            res.put("data", saved);
            return ResponseEntity.ok(res);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (RuntimeException e) {
            log.error("工商 API 配置保存失败 ({})", e.getClass().getSimpleName());
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "工商配置未保存，请检查本机数据库。"));
        }
    }
}
