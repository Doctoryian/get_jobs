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
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * AI 服务（Spring 管理）
 * 从数据库配置获取 BASE_URL、API_KEY、MODEL 并发起 AI 请求。
 */
@Service
@Slf4j
public class AiService {
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);
    private static final int MAX_RETRIES = 2;
    private static final long[] RETRY_BACKOFF_MS = {1500L, 3500L};
    private static final int SCORE_CACHE_MAX_SIZE = 500;
    private static final long SCORE_CACHE_TTL_MS = 24L * 60L * 60L * 1000L;
    private static final Pattern RESPONSES_ONLY_MODEL = Pattern.compile("(^|/)o[134](-|$)|(^|/)gpt-5|codex");
    private static final Pattern VERSIONED_SUFFIX = Pattern.compile("/v\\d+(?:beta\\d*)?(?:/openai)?$|/openai$");

    private record CachedScoreEntry(String rawReply, long expiresAtMillis) {}

    private final AppConfigStore configService;
    private final AiContentStore aiContentStore;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private final AtomicLong totalRequests = new AtomicLong(0);
    private final AtomicLong totalRetries = new AtomicLong(0);
    private final AtomicLong totalFailures = new AtomicLong(0);
    private final AtomicLong scoreCacheHits = new AtomicLong(0);
    private final AtomicLong scoreCacheMisses = new AtomicLong(0);
    private final AtomicLong scoreRevision = new AtomicLong();
    private final Map<String, CachedScoreEntry> scoreCache = Collections.synchronizedMap(
            new LinkedHashMap<>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedScoreEntry> eldest) {
                    return size() > SCORE_CACHE_MAX_SIZE;
                }
            }
    );

    @Autowired
    public AiService(AppConfigStore configService, AiContentStore aiContentStore) {
        this.configService = configService;
        this.aiContentStore = aiContentStore;
    }

    @PreDestroy
    public void closeHttpClient() {
        httpClient.close();
    }

    /** 远端须用 HTTPS；本机 Ollama 等可用回环 HTTP。凭据只允许在请求头中。 */
    public static boolean isSafeBaseUrl(String raw) {
        return checkBaseUrl(raw, true);
    }

    /** 离线保存只做本机格式与 IP 字面量检查，不查询 DNS；真正使用前再检查全部解析结果。 */
    static boolean canStoreBaseUrl(String raw) {
        return checkBaseUrl(raw, false);
    }

    private static boolean checkBaseUrl(String raw, boolean resolve) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(raw.trim());
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            if (uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getPort() == 0 || uri.getPort() > 65535) {
                return false;
            }
            String host = uri.getHost();
            if (host == null || host.isBlank()) {
                return false;
            }
            String lower = host.toLowerCase(Locale.ROOT);
            if ("http".equalsIgnoreCase(scheme) && !lower.equals("localhost")
                    && !lower.equals("127.0.0.1") && !lower.equals("[::1]")) {
                return false;
            }
            if (!resolve && !host.contains(":") && !host.matches("[0-9.]+")) return true;
            for (InetAddress addr : InetAddress.getAllByName(host)) {
                if (addr.isLinkLocalAddress() || addr.isAnyLocalAddress() || addr.isMulticastAddress()
                        || ("http".equalsIgnoreCase(scheme) && !addr.isLoopbackAddress())) {
                    return false;
                }
            }
            return true;
        } catch (java.net.UnknownHostException | IllegalArgumentException e) {
            return false;
        }
    }

    static boolean isValidCredential(String value) {
        return value != null && !value.startsWith("****") && value.matches("[!-~]{1,4096}");
    }

    public enum ScoringKey { MISSING, INVALID, PRESENT }

    /** 只检查当前服务商的本地凭据，不联网鉴权。配置损坏不能当作有密钥或主动不接入。 */
    @Transactional(readOnly = true)
    public ScoringKey scoringKey() {
        if (configService == null) return ScoringKey.MISSING;
        String provider = configService.getActiveAiProvider();
        if (!provider.isEmpty() && !AiProviderCatalog.isKnown(provider)) return ScoringKey.INVALID;
        String prefix = provider.isEmpty() ? "" : AiProviderCatalog.keyPrefix(provider);
        String key = configService.getConfigValue(prefix + "API_KEY");
        if (key == null || key.isBlank()) return ScoringKey.MISSING;
        return isValidCredential(key) ? ScoringKey.PRESENT : ScoringKey.INVALID;
    }

    /** 判断是否启用 AI 异常保守跳过（默认 true，AI 波动/超时宁可跳过绝不盲投）。 */
    public boolean isAiFailClosed() {
        if (configService == null) return true;
        String raw = configService.getConfigValue(AccountRiskService.KEY_AI_FAIL_CLOSED);
        return raw == null || raw.isBlank() || !"false".equalsIgnoreCase(raw.trim());
    }

    /** 计算 24 小时评分缓存 SHA-256 键。 */
    public static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            return String.valueOf(input == null ? 0 : input.hashCode());
        }
    }

    /** 读取 24h AI 评分缓存（命中返回原始 JSON 字符串，否则返回 null）。 */
    public String getCachedScoreReply(String cacheKey) {
        if (cacheKey == null || cacheKey.isBlank()) return null;
        CachedScoreEntry entry = scoreCache.get(cacheKey);
        long now = System.currentTimeMillis();
        if (entry != null && entry.expiresAtMillis() > now) {
            scoreCacheHits.incrementAndGet();
            return entry.rawReply();
        }
        if (entry != null) {
            scoreCache.remove(cacheKey);
        }
        scoreCacheMisses.incrementAndGet();
        return null;
    }

    /** 写入 24h AI 评分缓存。 */
    public void putCachedScoreReply(String cacheKey, String rawReply) {
        if (cacheKey == null || cacheKey.isBlank() || rawReply == null || rawReply.isBlank()) return;
        scoreCache.put(cacheKey, new CachedScoreEntry(rawReply, System.currentTimeMillis() + SCORE_CACHE_TTL_MS));
    }

    public void clearScoreCache() {
        scoreRevision.incrementAndGet();
        scoreCache.clear();
    }

    public long scoreCacheRevision() { return scoreRevision.get(); }

    /** 运行期 AI 调用、自动重试与 24h 评分缓存命中统计（供 /ai-config 展示）。 */
    public Map<String, Object> getRuntimeStats() {
        long hits = scoreCacheHits.get();
        long misses = scoreCacheMisses.get();
        long lookups = hits + misses;
        double hitRate = lookups > 0 ? Math.round((hits * 1000.0) / lookups) / 10.0 : 0.0;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalRequests", totalRequests.get());
        out.put("totalRetries", totalRetries.get());
        out.put("totalFailures", totalFailures.get());
        out.put("scoreCacheHits", hits);
        out.put("scoreCacheMisses", misses);
        out.put("scoreCacheSize", scoreCache.size());
        out.put("scoreCacheHitRate", hitRate);
        out.put("aiFailClosed", isAiFailClosed());
        return out;
    }

    /**
     * 发送 AI 请求（非流式）并返回回复内容；对 429/5xx 与瞬时网络超时提供指数退避自动重试。
     * @param content 用户消息内容
     * @return AI 回复文本
     */
    public String sendRequest(String content) {
        return sendRequest(content, true);
    }

    /** 按用户确认的岗位数计费的补稿操作，不自动重试，也不切换协议再次提交。 */
    String sendOnce(String content) {
        return sendRequest(content, false);
    }

    private String sendRequest(String content, boolean allowRetry) {
        int maxRetries = allowRetry ? MAX_RETRIES : 0;
        var cfg = configService.getAiConfigs();
        String baseUrl = cfg.get("BASE_URL");
        String apiKey = cfg.get("API_KEY");
        String model = cfg.get("MODEL");
        if (!isSafeBaseUrl(baseUrl)) {
            throw new IllegalArgumentException("AI Base URL 无效或不受支持，请检查 AI 供应商配置");
        }
        if (!isValidCredential(apiKey)) {
            throw new IllegalArgumentException("AI 密钥格式无效，请重新配置。");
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

        totalRequests.incrementAndGet();
        Exception lastError = null;
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try {
                HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                int status = response.statusCode();
                if (status == 200) {
                    return extractContent(response.body(), endpoint.endsWith("/responses"));
                }
                if (isRetryableStatus(status) && attempt < maxRetries) {
                    totalRetries.incrementAndGet();
                    long waitMs = RETRY_BACKOFF_MS[Math.min(attempt, RETRY_BACKOFF_MS.length - 1)];
                    log.warn("AI接口返回 {}，将在 {}ms 后进行第 {}/{} 次指数退避重试", status, waitMs, attempt + 1, maxRetries);
                    sleepQuietly(waitMs);
                    continue;
                }
                log.error("AI请求失败: status={}", status);
                if (allowRetry && !endpoint.endsWith("/responses") && containsReasoningParamError(response.body())) {
                    String fallbackEndpoint = buildResponsesEndpoint(baseUrl);
                    log.warn("检测到 reasoning 相关参数错误，自动切换到 Responses API 重试");
                    return sendRequestViaResponses(content, apiKey, model, fallbackEndpoint);
                }
                if (allowRetry && endpoint.endsWith("/responses") && (status == 404 || status == 405)) {
                    String fallbackEndpoint = buildChatCompletionsEndpoint(baseUrl);
                    log.warn("Responses API 返回 {}，自动回退到 Chat Completions 重试", status);
                    return sendRequestViaChatCompletions(content, apiKey, model, fallbackEndpoint);
                }
                totalFailures.incrementAndGet();
                throw new RuntimeException("AI请求失败，状态码: " + status);
            } catch (RuntimeException re) {
                if (re.getMessage() != null && re.getMessage().startsWith("AI请求失败，状态码:")) {
                    throw re;
                }
                lastError = re;
                if (attempt < maxRetries) {
                    totalRetries.incrementAndGet();
                    sleepQuietly(RETRY_BACKOFF_MS[Math.min(attempt, RETRY_BACKOFF_MS.length - 1)]);
                } else {
                    totalFailures.incrementAndGet();
                    log.error("调用AI服务异常 ({})", re.getClass().getSimpleName());
                    throw re;
                }
            } catch (Exception e) {
                lastError = e;
                if (attempt < maxRetries) {
                    totalRetries.incrementAndGet();
                    long waitMs = RETRY_BACKOFF_MS[Math.min(attempt, RETRY_BACKOFF_MS.length - 1)];
                    log.warn("AI网络/超时异常 ({})，将在 {}ms 后第 {}/{} 次重试", e.getClass().getSimpleName(), waitMs, attempt + 1, maxRetries);
                    sleepQuietly(waitMs);
                } else {
                    totalFailures.incrementAndGet();
                    log.error("调用AI服务异常 ({})", e.getClass().getSimpleName());
                    throw new RuntimeException(e);
                }
            }
        }
        totalFailures.incrementAndGet();
        throw new RuntimeException(lastError != null ? lastError : new IllegalStateException("AI请求失败"));
    }

    public static boolean isRetryableStatus(int statusCode) {
        return statusCode == 429 || statusCode == 500 || statusCode == 502 || statusCode == 503 || statusCode == 504;
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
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
            totalFailures.incrementAndGet();
            log.error("Chat Completions 回退调用失败: status={}", response.statusCode());
            throw new RuntimeException("AI请求失败，状态码: " + response.statusCode());
        } catch (RuntimeException re) {
            throw re;
        } catch (Exception e) {
            totalFailures.incrementAndGet();
            log.error("Chat Completions 回退调用异常 ({})", e.getClass().getSimpleName());
            throw new RuntimeException(e);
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
            totalFailures.incrementAndGet();
            log.error("Responses API 调用失败: status={}", response.statusCode());
            throw new RuntimeException("AI请求失败，状态码: " + response.statusCode());
        } catch (RuntimeException re) {
            throw re;
        } catch (Exception e) {
            totalFailures.incrementAndGet();
            log.error("Responses API 调用异常 ({})", e.getClass().getSimpleName());
            throw new RuntimeException(e);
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
