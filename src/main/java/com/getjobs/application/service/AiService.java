package com.getjobs.application.service;

import com.getjobs.application.entity.AiEntity;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * AI 服务（Spring 管理）
 * 从数据库配置获取 BASE_URL、API_KEY、MODEL 并发起 AI 请求。
 */
@Service
@Slf4j
public class AiService {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);
    private static final Pattern RESPONSES_ONLY_MODEL = Pattern.compile("(^|/)o[134](-|$)|(^|/)gpt-5|codex");
    private static final Pattern VERSIONED_SUFFIX = Pattern.compile("/v\\d+(?:beta\\d*)?(?:/openai)?$|/openai$");

    private final AppConfigStore configService;
    private final AiContentStore aiContentStore;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .build();

    @Autowired
    public AiService(AppConfigStore configService, AiContentStore aiContentStore) {
        this.configService = configService;
        this.aiContentStore = aiContentStore;
    }

    @PreDestroy
    public void closeHttpClient() {
        httpClient.close();
    }

    /** 校验 AI Base URL：仅允许 http/https，禁止凭证段与链路本地/云元数据地址，兼容本机 Ollama 与 HTTPS 代理。 */
    public static boolean isSafeBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(raw.trim());
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            if (uri.getUserInfo() != null) {
                return false;
            }
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return false;
            }
            String lower = host.toLowerCase(Locale.ROOT);
            if ("0.0.0.0".equals(lower) || lower.startsWith("169.254.") || lower.startsWith("fe80:") || lower.startsWith("[fe80:")) {
                return false;
            }
            try {
                InetAddress addr = InetAddress.getByName(host);
                if (addr.isLinkLocalAddress() || addr.isAnyLocalAddress() || addr.isMulticastAddress()) {
                    return false;
                }
            } catch (Exception ignored) {
                // 离线或域名未解析时放行常规域名，仅阻止明确非法的地址字面量。
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 发送 AI 请求（非流式）并返回回复内容。
     * @param content 用户消息内容
     * @return AI 回复文本
     */
    public String sendRequest(String content) {
        var cfg = configService.getAiConfigs();
        String baseUrl = cfg.get("BASE_URL");
        String apiKey = cfg.get("API_KEY");
        String model = cfg.get("MODEL");
        if (!isSafeBaseUrl(baseUrl)) {
            throw new IllegalArgumentException("AI Base URL 无效或不受支持，请检查 AI 供应商配置");
        }
        String endpoint = isResponsesModel(model)
                ? buildResponsesEndpoint(baseUrl)
                : buildChatCompletionsEndpoint(baseUrl);

        JSONObject requestData = new JSONObject();
        requestData.put("model", model);
        requestData.put("temperature", 0.5);
        if (endpoint.endsWith("/responses")) {
            requestData.put("input", content);
        } else {
            JSONArray messages = new JSONArray();
            JSONObject message = new JSONObject();
            message.put("role", "user");
            message.put("content", content);
            messages.put(message);
            requestData.put("messages", messages);
        }

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .header("api-key", apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(requestData.toString(), StandardCharsets.UTF_8))
                .build();

        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                return extractContent(response.body(), endpoint.endsWith("/responses"));
            }
            log.error("AI请求失败: status={}, endpoint={}", response.statusCode(), endpoint);
            if (!endpoint.endsWith("/responses") && containsReasoningParamError(response.body())) {
                String fallbackEndpoint = buildResponsesEndpoint(baseUrl);
                log.warn("检测到 reasoning 相关参数错误，自动切换到 Responses API 重试: {}", fallbackEndpoint);
                return sendRequestViaResponses(content, apiKey, model, fallbackEndpoint);
            }
            if (endpoint.endsWith("/responses") && (response.statusCode() == 404 || response.statusCode() == 405)) {
                String fallbackEndpoint = buildChatCompletionsEndpoint(baseUrl);
                log.warn("Responses API 返回 {}，自动回退到 Chat Completions 重试: {}", response.statusCode(), fallbackEndpoint);
                return sendRequestViaChatCompletions(content, apiKey, model, fallbackEndpoint);
            }
            throw new RuntimeException("AI请求失败，状态码: " + response.statusCode());
        } catch (Exception e) {
            log.error("调用AI服务异常 ({})", e.getClass().getSimpleName());
            throw e instanceof RuntimeException ? (RuntimeException) e : new RuntimeException(e);
        }
    }

    private String extractContent(String rawBody, boolean isResponses) {
        JSONObject responseObject = new JSONObject(rawBody);
        String requestId = responseObject.optString("id");
        long created = responseObject.optLong("created", 0);
        String usedModel = responseObject.optString("model");

        String responseContent;
        if (isResponses) {
            responseContent = responseObject.optString("output_text", null);
            if (responseContent == null || responseContent.isEmpty()) {
                try {
                    JSONObject messageObject = responseObject.getJSONArray("choices")
                            .getJSONObject(0)
                            .getJSONObject("message");
                    responseContent = messageObject.getString("content");
                } catch (Exception ignore) {
                    responseContent = rawBody;
                }
            }
        } else {
            JSONObject messageObject = responseObject.getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message");
            responseContent = messageObject.getString("content");
        }

        JSONObject usageObject = responseObject.optJSONObject("usage");
        int promptTokens = usageObject != null ? usageObject.optInt("prompt_tokens", -1) : -1;
        int completionTokens = usageObject != null ? usageObject.optInt("completion_tokens", -1) : -1;
        int totalTokens = usageObject != null ? usageObject.optInt("total_tokens", -1) : -1;

        LocalDateTime createdTime = created > 0
                ? Instant.ofEpochSecond(created).atZone(ZoneId.systemDefault()).toLocalDateTime()
                : LocalDateTime.now();
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

        log.info("AI响应: id={}, time={}, model={}, promptTokens={}, completionTokens={}, totalTokens={}",
                requestId, createdTime.format(formatter), usedModel, promptTokens, completionTokens, totalTokens);

        return responseContent;
    }

    private String normalizeBaseUrl(String baseUrl) {
        if (baseUrl == null) return "";
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private boolean hasVersionPrefix(String normalized) {
        String lower = normalized.toLowerCase(Locale.ROOT);
        return VERSIONED_SUFFIX.matcher(lower).find()
                || lower.contains("/v1/")
                || lower.contains("/v1beta/")
                || lower.contains("/compatible-mode/");
    }

    /** 根据配置构造 chat/completions 端点，兼容 /v1、/v1beta/openai、/compatible-mode/v1 等路径。 */
    String buildChatCompletionsEndpoint(String baseUrl) {
        String normalized = normalizeBaseUrl(baseUrl);
        if (normalized.endsWith("/chat/completions")) {
            return normalized;
        }
        if (hasVersionPrefix(normalized)) {
            return normalized + "/chat/completions";
        }
        return normalized + "/v1/chat/completions";
    }

    /** 构造 Responses API 端点。 */
    String buildResponsesEndpoint(String baseUrl) {
        String normalized = normalizeBaseUrl(baseUrl);
        if (normalized.endsWith("/responses")) {
            return normalized;
        }
        if (hasVersionPrefix(normalized)) {
            return normalized + "/responses";
        }
        return normalized + "/v1/responses";
    }

    /** 精确识别优先走 OpenAI Responses API 的模型（避免误伤 deepseek-reasoner 或 gpt-4o-mini）。 */
    boolean isResponsesModel(String model) {
        if (model == null || model.isBlank()) return false;
        String m = model.trim().toLowerCase(Locale.ROOT);
        return RESPONSES_ONLY_MODEL.matcher(m).find();
    }

    private boolean containsReasoningParamError(String body) {
        if (body == null) return false;
        String s = body.toLowerCase(Locale.ROOT);
        return (s.contains("reasoning") && s.contains("unsupported_value"))
                || s.contains("reasoning.summary");
    }

    private String sendRequestViaChatCompletions(String content, String apiKey, String model, String endpoint) {
        JSONObject requestData = new JSONObject();
        requestData.put("model", model);
        requestData.put("temperature", 0.5);
        requestData.put("messages", new JSONArray().put(
                new JSONObject().put("role", "user").put("content", content)
        ));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .header("api-key", apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(requestData.toString(), StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                return extractContent(response.body(), false);
            }
            log.error("Chat Completions 回退调用失败: status={}, endpoint={}", response.statusCode(), endpoint);
            throw new RuntimeException("AI请求失败，状态码: " + response.statusCode());
        } catch (Exception e) {
            log.error("Chat Completions 回退调用异常 ({})", e.getClass().getSimpleName());
            throw e instanceof RuntimeException ? (RuntimeException) e : new RuntimeException(e);
        }
    }

    private String sendRequestViaResponses(String content, String apiKey, String model, String endpoint) {
        JSONObject requestData = new JSONObject();
        requestData.put("model", model);
        requestData.put("temperature", 0.5);
        requestData.put("input", content);

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .header("api-key", apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(requestData.toString(), StandardCharsets.UTF_8))
                .build();

        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                return extractContent(response.body(), true);
            }
            log.error("Responses API 调用失败: status={}, endpoint={}", response.statusCode(), endpoint);
            throw new RuntimeException("AI请求失败，状态码: " + response.statusCode());
        } catch (Exception e) {
            log.error("Responses API 调用异常 ({})", e.getClass().getSimpleName());
            throw e instanceof RuntimeException ? (RuntimeException) e : new RuntimeException(e);
        }
    }

    // ================= 合并的 AI 配置管理方法 =================

    /**
     * 获取AI配置（获取最新一条，如果不存在则创建默认配置）
     */
    @Transactional
    public AiEntity getAiConfig() {
        var list = aiContentStore.listAll();
        AiEntity aiEntity = (list == null || list.isEmpty()) ? null : list.get(list.size() - 1);
        if (aiEntity == null) {
            aiEntity = createDefaultConfig();
        }
        return aiEntity;
    }

    /**
     * 获取所有AI配置
     */
    @Transactional(readOnly = true)
    public java.util.List<AiEntity> getAllAiConfigs() {
        return aiContentStore.listAll();
    }

    /**
     * 根据ID获取AI配置
     */
    @Transactional(readOnly = true)
    public AiEntity getAiConfigById(Long id) {
        return aiContentStore.findById(id);
    }

    /**
     * 保存或更新AI配置（introduce/prompt）
     */
    @Transactional
    public AiEntity saveOrUpdateAiConfig(String introduce, String prompt) {
        var list = aiContentStore.listAll();
        AiEntity aiEntity = (list == null || list.isEmpty()) ? null : list.get(list.size() - 1);

        if (aiEntity == null) {
            aiEntity = new AiEntity();
            aiEntity.setIntroduce(introduce);
            aiEntity.setPrompt(prompt);
            aiEntity.setCreatedAt(java.time.LocalDateTime.now());
            aiEntity.setUpdatedAt(java.time.LocalDateTime.now());
            aiContentStore.insert(aiEntity);
            log.info("创建新的AI配置，ID: {}", aiEntity.getId());
        } else {
            aiEntity.setIntroduce(introduce);
            aiEntity.setPrompt(prompt);
            aiEntity.setUpdatedAt(java.time.LocalDateTime.now());
            aiContentStore.updateById(aiEntity);
            log.info("更新AI配置，ID: {}", aiEntity.getId());
        }

        return aiEntity;
    }

    /**
     * 删除AI配置
     */
    @Transactional
    public boolean deleteAiConfig(Long id) {
        int result = aiContentStore.deleteById(id);
        if (result > 0) {
            log.info("删除AI配置成功，ID: {}", id);
            return true;
        }
        return false;
    }

    /**
     * 创建默认配置
     */
    @Transactional
    protected AiEntity createDefaultConfig() {
        AiEntity aiEntity = new AiEntity();
        aiEntity.setIntroduce("请在此填写您的技能介绍");
        aiEntity.setPrompt("请在此填写AI提示词模板");
        aiEntity.setCreatedAt(java.time.LocalDateTime.now());
        aiEntity.setUpdatedAt(java.time.LocalDateTime.now());
        aiContentStore.insert(aiEntity);
        log.info("创建默认AI配置，ID: {}", aiEntity.getId());
        return aiEntity;
    }
}