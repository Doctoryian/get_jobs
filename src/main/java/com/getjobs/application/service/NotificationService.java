package com.getjobs.application.service;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 任务通知服务：把投递进度/结果推送到飞书群机器人、飞书应用机器人、企业微信群机器人、
 * 微信 ClawBot（支持 iLink 直连与网关 Webhook）以及可选的 AI 汇总通道。
 * <p>
 * 设计取舍：
 * <ul>
 *   <li>所有渠道都是"配置存在 + 开关打开"才发送，任一渠道失败只记 warn，绝不影响投递主流程；</li>
 *   <li>配置与凭证都落在 config 表，管理页面快照只返回状态布尔值与公开枚举，绝不回传凭证原文或尾码；</li>
 *   <li>AI 汇总通道复用 {@link AiService}：先把本次统计喂给模型生成一段人话摘要，再走已启用的机器人推送；
 *       模型不可用时自动降级为原始统计文本，不会静默丢消息。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationService {

    public static final String KEY_FEISHU_ENABLED = "NOTIFY_FEISHU_ENABLED";
    public static final String KEY_FEISHU_WEBHOOK = "NOTIFY_FEISHU_WEBHOOK";
    public static final String KEY_FEISHU_APP_ENABLED = "NOTIFY_FEISHU_APP_ENABLED";
    public static final String KEY_FEISHU_APP_DOMAIN = "NOTIFY_FEISHU_APP_DOMAIN";
    public static final String KEY_FEISHU_APP_ID = "NOTIFY_FEISHU_APP_ID";
    public static final String KEY_FEISHU_APP_SECRET = "NOTIFY_FEISHU_APP_SECRET";
    public static final String KEY_FEISHU_APP_RECEIVE_ID_TYPE = "NOTIFY_FEISHU_APP_RECEIVE_ID_TYPE";
    public static final String KEY_FEISHU_APP_RECEIVE_ID = "NOTIFY_FEISHU_APP_RECEIVE_ID";
    public static final String KEY_WECHAT_ENABLED = "NOTIFY_WECHAT_ENABLED";
    public static final String KEY_WECHAT_WEBHOOK = "NOTIFY_WECHAT_WEBHOOK";
    public static final String KEY_CLAWBOT_ENABLED = "NOTIFY_CLAWBOT_ENABLED";
    public static final String KEY_CLAWBOT_MODE = "NOTIFY_CLAWBOT_MODE";
    public static final String KEY_CLAWBOT_BASE_URL = "NOTIFY_CLAWBOT_BASE_URL";
    public static final String KEY_CLAWBOT_TOKEN = "NOTIFY_CLAWBOT_TOKEN";
    public static final String KEY_CLAWBOT_TO_USER_ID = "NOTIFY_CLAWBOT_TO_USER_ID";
    public static final String KEY_CLAWBOT_CONTEXT_TOKEN = "NOTIFY_CLAWBOT_CONTEXT_TOKEN";
    public static final String KEY_CLAWBOT_UPDATES_BUF = "NOTIFY_CLAWBOT_UPDATES_BUF";
    public static final String KEY_CLAWBOT_WEBHOOK = "NOTIFY_CLAWBOT_WEBHOOK";
    public static final String KEY_CLAWBOT_WEBHOOK_TOKEN = "NOTIFY_CLAWBOT_WEBHOOK_TOKEN";
    public static final String KEY_SUMMARY_ENABLED = "NOTIFY_SUMMARY_ENABLED";
    public static final String KEY_EVERY_N = "NOTIFY_EVERY_N";
    public static final String KEY_ON_START = "NOTIFY_ON_START";
    public static final String KEY_ON_FINISH = "NOTIFY_ON_FINISH";
    public static final String KEY_DND_ENABLED = "NOTIFY_DND_ENABLED";
    public static final String KEY_DND_START = "NOTIFY_DND_START";
    public static final String KEY_DND_END = "NOTIFY_DND_END";
    public static final String KEY_CLAWBOT_REMOTE_ENABLED = "NOTIFY_CLAWBOT_REMOTE_ENABLED";

    public static final String DEFAULT_DND_START = "23:00";
    public static final String DEFAULT_DND_END = "08:00";

    public static final String CHANNEL_FEISHU = "feishu";
    public static final String CHANNEL_FEISHU_APP = "feishu_app";
    public static final String CHANNEL_WECHAT = "wechat";
    public static final String CHANNEL_CLAWBOT = "clawbot";

    public static final String DEFAULT_FEISHU_APP_DOMAIN = "https://open.feishu.cn";
    public static final String LARK_APP_DOMAIN = "https://open.larksuite.com";
    public static final String LARK_OFFICE_DOMAIN = "https://open.larkoffice.com";
    public static final String DEFAULT_CLAWBOT_BASE_URL = "https://ilinkai.weixin.qq.com";
    private static final String CLAWBOT_CHANNEL_VERSION = "2.4.6";

    private static final Set<String> VALID_FEISHU_HOSTS = Set.of(
            "open.feishu.cn", "open.larksuite.com", "open.larkoffice.com");
    private static final Set<String> VALID_WECHAT_HOSTS = Set.of("qyapi.weixin.qq.com");
    private static final Set<String> VALID_FEISHU_RECEIVE_TYPES = Set.of("open_id", "chat_id", "user_id", "email");
    private static final Set<String> VALID_CLAWBOT_MODES = Set.of("ilink", "webhook");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final AppConfigStore configService;
    private final AiService aiService;
    private final HttpClient sharedHttpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final java.util.concurrent.ExecutorService asyncNotifyExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "notify-async-worker");
                t.setDaemon(true);
                return t;
            });

    /** 微信 ClawBot 被动会话过期（ret=-2）后的自动退避窗口（10 分钟），收到用户新消息或手动测试时立即清零。 */
    private static final long CLAWBOT_EXPIRED_BACKOFF_MS = 10L * 60L * 1000L;
    private volatile long clawbotSessionBackoffUntil = 0L;

    @Value("${getjobs.notify.allow-loopback-override:false}")
    private boolean allowLoopbackOverride = false;

    @PreDestroy
    public void closeHttpClient() {
        asyncNotifyExecutor.shutdownNow();
        sharedHttpClient.close();
    }

    // ==== 按平台隔离的运行期统计 ====
    private static final class TaskState {
        long taskStartAt = 0L;
        int deliveredTotal = 0;
        int lastNotifiedAt = 0;
    }

    private final ConcurrentHashMap<String, TaskState> taskStates = new ConcurrentHashMap<>();
    private volatile String lastActivePlatform = "";

    // ==== 飞书应用 tenant_access_token 内存缓存 ====
    private final Object feishuTokenLock = new Object();
    private volatile String cachedFeishuTokenKey = "";
    private volatile String cachedFeishuToken = "";
    private volatile long cachedFeishuTokenExpireAt = 0L;

    public record DeliveryResult(boolean ok, String message) {}
    public record ClawbotInboundMessage(String fromUserId, String contextToken, String text, String messageId) {}

    public record ClawbotQrStart(boolean ok, String qrcode, String qrcodeImgContent, String message) {}

    public record ClawbotQrStatus(boolean ok, String status, boolean saved, String message) {}

    public record ClawbotSessionSync(boolean ok, boolean synced, String message) {}

    // ------------------------------------------------------------------
    // 配置读写
    // ------------------------------------------------------------------

    private String get(String key, String def) {
        String v = configService.getConfigValue(key);
        return (v == null || v.isBlank()) ? def : v.trim();
    }

    private boolean flag(String key, boolean def) {
        String v = get(key, "");
        if (v.isEmpty()) {
            return def;
        }
        return "true".equalsIgnoreCase(v) || "1".equals(v);
    }

    public int everyN() {
        try {
            return Integer.parseInt(get(KEY_EVERY_N, "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private String feishuAppReceiveIdType() {
        String raw = get(KEY_FEISHU_APP_RECEIVE_ID_TYPE, "open_id").toLowerCase();
        return VALID_FEISHU_RECEIVE_TYPES.contains(raw) ? raw : "open_id";
    }

    private String feishuAppDomain() {
        String raw = get(KEY_FEISHU_APP_DOMAIN, DEFAULT_FEISHU_APP_DOMAIN);
        return stripTrailingSlash(isAllowedFeishuOrigin(raw) ? raw : DEFAULT_FEISHU_APP_DOMAIN);
    }

    private String clawbotMode() {
        String raw = get(KEY_CLAWBOT_MODE, "ilink").toLowerCase();
        return VALID_CLAWBOT_MODES.contains(raw) ? raw : "ilink";
    }

    private String clawbotBaseUrl(String overrideUrl) {
        if (overrideUrl != null && !overrideUrl.isBlank()) {
            String trimmed = overrideUrl.trim();
            if (!isAllowedClawbotBaseUrl(trimmed)) {
                throw new IllegalArgumentException("ClawBot Base URL 无效或不受支持");
            }
            return stripTrailingSlash(trimmed);
        }
        String stored = get(KEY_CLAWBOT_BASE_URL, DEFAULT_CLAWBOT_BASE_URL);
        return stripTrailingSlash(isAllowedClawbotBaseUrl(stored) ? stored : DEFAULT_CLAWBOT_BASE_URL);
    }

    private boolean isFeishuAppConfigured() {
        return !get(KEY_FEISHU_APP_ID, "").isEmpty()
                && !get(KEY_FEISHU_APP_SECRET, "").isEmpty()
                && !get(KEY_FEISHU_APP_RECEIVE_ID, "").isEmpty();
    }

    private boolean isClawbotConfigured() {
        if ("webhook".equals(clawbotMode())) {
            return !get(KEY_CLAWBOT_WEBHOOK, "").isEmpty();
        }
        return !get(KEY_CLAWBOT_TOKEN, "").isEmpty() && !get(KEY_CLAWBOT_TO_USER_ID, "").isEmpty();
    }

    /** 面向管理页面的配置快照；不包含 webhook、App Secret、Bot Token 或任何凭证片段。 */
    public Map<String, Object> snapshot() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("feishuEnabled", flag(KEY_FEISHU_ENABLED, false));
        out.put("feishuConfigured", !get(KEY_FEISHU_WEBHOOK, "").isEmpty());

        String domain = feishuAppDomain();
        out.put("feishuAppEnabled", flag(KEY_FEISHU_APP_ENABLED, false));
        out.put("feishuAppConfigured", isFeishuAppConfigured());
        out.put("feishuAppDomain", LARK_APP_DOMAIN.equals(domain) ? LARK_APP_DOMAIN : DEFAULT_FEISHU_APP_DOMAIN);
        out.put("feishuAppReceiveIdType", feishuAppReceiveIdType());
        out.put("feishuAppIdConfigured", !get(KEY_FEISHU_APP_ID, "").isEmpty());
        out.put("feishuAppSecretConfigured", !get(KEY_FEISHU_APP_SECRET, "").isEmpty());
        out.put("feishuAppReceiveIdConfigured", !get(KEY_FEISHU_APP_RECEIVE_ID, "").isEmpty());

        out.put("wechatEnabled", flag(KEY_WECHAT_ENABLED, false));
        out.put("wechatConfigured", !get(KEY_WECHAT_WEBHOOK, "").isEmpty());

        String mode = clawbotMode();
        out.put("clawbotEnabled", flag(KEY_CLAWBOT_ENABLED, false));
        out.put("clawbotMode", mode);
        out.put("clawbotConfigured", isClawbotConfigured());
        out.put("clawbotBaseUrlConfigured", !get(KEY_CLAWBOT_BASE_URL, "").isEmpty());
        out.put("defaultClawbotBaseUrl", DEFAULT_CLAWBOT_BASE_URL);
        out.put("clawbotTokenConfigured", !get(KEY_CLAWBOT_TOKEN, "").isEmpty());
        out.put("clawbotUserConfigured", !get(KEY_CLAWBOT_TO_USER_ID, "").isEmpty());
        out.put("clawbotContextConfigured", !get(KEY_CLAWBOT_CONTEXT_TOKEN, "").isEmpty());
        out.put("clawbotWebhookConfigured", !get(KEY_CLAWBOT_WEBHOOK, "").isEmpty());
        out.put("clawbotWebhookTokenConfigured", !get(KEY_CLAWBOT_WEBHOOK_TOKEN, "").isEmpty());

        out.put("summaryEnabled", flag(KEY_SUMMARY_ENABLED, false));
        out.put("everyN", everyN());
        out.put("onStart", flag(KEY_ON_START, true));
        out.put("onFinish", flag(KEY_ON_FINISH, true));
        out.put("dndEnabled", flag(KEY_DND_ENABLED, true));
        out.put("dndStart", normalizeHhmm(get(KEY_DND_START, DEFAULT_DND_START), DEFAULT_DND_START));
        out.put("dndEnd", normalizeHhmm(get(KEY_DND_END, DEFAULT_DND_END), DEFAULT_DND_END));
        out.put("dndActiveNow", isDndActiveNow());
        out.put("clawbotRemoteEnabled", flag(KEY_CLAWBOT_REMOTE_ENABLED, false));
        return out;
    }

    /**
     * 保存通知配置。只写传入的键，未传的保持原值；敏感字段传空串表示清除。
     */
    public int save(Map<String, Object> body) {
        Map<String, String> toWrite = new LinkedHashMap<>();
        putBool(toWrite, body, "feishuEnabled", KEY_FEISHU_ENABLED);
        putValidatedUrl(toWrite, body, "feishuWebhook", KEY_FEISHU_WEBHOOK, this::isAllowedFeishuWebhook,
                "飞书群 Webhook 必须为飞书/Lark 官方 HTTPS 地址");

        putBool(toWrite, body, "feishuAppEnabled", KEY_FEISHU_APP_ENABLED);
        putValidatedUrl(toWrite, body, "feishuAppDomain", KEY_FEISHU_APP_DOMAIN, this::isAllowedFeishuOrigin,
                "飞书应用区域仅支持官方 open.feishu.cn / open.larksuite.com");
        putString(toWrite, body, "feishuAppId", KEY_FEISHU_APP_ID);
        putString(toWrite, body, "feishuAppSecret", KEY_FEISHU_APP_SECRET);
        if (body.containsKey("feishuAppReceiveIdType")) {
            Object v = body.get("feishuAppReceiveIdType");
            String type = v == null ? "open_id" : String.valueOf(v).trim().toLowerCase();
            if (VALID_FEISHU_RECEIVE_TYPES.contains(type)) {
                toWrite.put(KEY_FEISHU_APP_RECEIVE_ID_TYPE, type);
            }
        }
        putString(toWrite, body, "feishuAppReceiveId", KEY_FEISHU_APP_RECEIVE_ID);

        putBool(toWrite, body, "wechatEnabled", KEY_WECHAT_ENABLED);
        putValidatedUrl(toWrite, body, "wechatWebhook", KEY_WECHAT_WEBHOOK, this::isAllowedWechatWebhook,
                "企业微信 Webhook 必须为 qyapi.weixin.qq.com HTTPS 地址");

        putBool(toWrite, body, "clawbotEnabled", KEY_CLAWBOT_ENABLED);
        if (body.containsKey("clawbotMode")) {
            Object v = body.get("clawbotMode");
            String mode = v == null ? "ilink" : String.valueOf(v).trim().toLowerCase();
            if (VALID_CLAWBOT_MODES.contains(mode)) {
                toWrite.put(KEY_CLAWBOT_MODE, mode);
            }
        }
        putValidatedUrl(toWrite, body, "clawbotBaseUrl", KEY_CLAWBOT_BASE_URL, this::isAllowedClawbotBaseUrl,
                "微信 ClawBot Base URL 必须为合法 HTTPS 地址（或本地代理）");
        putString(toWrite, body, "clawbotToken", KEY_CLAWBOT_TOKEN);
        putString(toWrite, body, "clawbotToUserId", KEY_CLAWBOT_TO_USER_ID);
        putString(toWrite, body, "clawbotContextToken", KEY_CLAWBOT_CONTEXT_TOKEN);
        putValidatedUrl(toWrite, body, "clawbotWebhook", KEY_CLAWBOT_WEBHOOK, this::isSafeGeneralWebhook,
                "ClawBot 网关 Webhook 必须为合法 HTTP/HTTPS 地址且不能指向受限元数据地址");
        putString(toWrite, body, "clawbotWebhookToken", KEY_CLAWBOT_WEBHOOK_TOKEN);

        putBool(toWrite, body, "summaryEnabled", KEY_SUMMARY_ENABLED);
        putBool(toWrite, body, "onStart", KEY_ON_START);
        putBool(toWrite, body, "onFinish", KEY_ON_FINISH);
        putBool(toWrite, body, "dndEnabled", KEY_DND_ENABLED);
        putBool(toWrite, body, "clawbotRemoteEnabled", KEY_CLAWBOT_REMOTE_ENABLED);
        if (body.containsKey("dndStart")) {
            String start = validateHhmm(body.get("dndStart"), "勿扰开始时间格式须为 HH:mm（如 23:00）");
            toWrite.put(KEY_DND_START, start);
        }
        if (body.containsKey("dndEnd")) {
            String end = validateHhmm(body.get("dndEnd"), "勿扰结束时间格式须为 HH:mm（如 08:00）");
            toWrite.put(KEY_DND_END, end);
        }
        if (body.containsKey("everyN")) {
            Object v = body.get("everyN");
            toWrite.put(KEY_EVERY_N, v == null ? "0" : String.valueOf(v).trim());
        }
        int n = 0;
        for (Map.Entry<String, String> e : toWrite.entrySet()) {
            if (configService.updateConfig(e.getKey(), e.getValue())) {
                n++;
            }
        }
        if (toWrite.containsKey(KEY_FEISHU_APP_ID)
                || toWrite.containsKey(KEY_FEISHU_APP_SECRET)
                || toWrite.containsKey(KEY_FEISHU_APP_DOMAIN)) {
            clearFeishuTokenCache();
        }
        if (toWrite.containsKey(KEY_CLAWBOT_TOKEN) && toWrite.get(KEY_CLAWBOT_TOKEN).isEmpty()) {
            configService.updateConfig(KEY_CLAWBOT_UPDATES_BUF, "");
        }
        if (toWrite.containsKey(KEY_CLAWBOT_TOKEN) || toWrite.containsKey(KEY_CLAWBOT_CONTEXT_TOKEN)) {
            clawbotSessionBackoffUntil = 0L;
        }
        log.info("通知配置已更新 {} 项", n);
        return n;
    }

    private void putBool(Map<String, String> target, Map<String, Object> body, String field, String key) {
        if (body.containsKey(field)) {
            Object v = body.get(field);
            boolean b = v instanceof Boolean ? (Boolean) v : "true".equalsIgnoreCase(String.valueOf(v)) || "1".equals(String.valueOf(v));
            target.put(key, b ? "true" : "false");
        }
    }

    private void putString(Map<String, String> target, Map<String, Object> body, String field, String key) {
        if (body.containsKey(field)) {
            Object v = body.get(field);
            String s = v == null ? "" : String.valueOf(v).trim();
            // 兼容旧页面发送的打码值，不能覆盖真实地址。
            if (s.startsWith("****")) {
                return;
            }
            target.put(key, s);
        }
    }

    private void putValidatedUrl(Map<String, String> target, Map<String, Object> body, String field, String key,
                                 java.util.function.Predicate<String> validator, String errorMessage) {
        if (!body.containsKey(field)) {
            return;
        }
        Object v = body.get(field);
        String s = v == null ? "" : String.valueOf(v).trim();
        if (s.startsWith("****")) {
            return;
        }
        if (s.isEmpty()) {
            target.put(key, "");
            return;
        }
        if (!validator.test(s)) {
            throw new IllegalArgumentException(errorMessage);
        }
        target.put(key, stripTrailingSlash(s));
    }

    // ------------------------------------------------------------------
    // 发送
    // ------------------------------------------------------------------

    /** 判断给定时刻是否落在配置的勿扰时段内（支持跨夜区间如 23:00-08:00）。 */
    public static boolean isWithinQuietHours(LocalTime now, boolean enabled, String startRaw, String endRaw) {
        if (!enabled || now == null) return false;
        LocalTime start = parseLocalTimeOrDefault(startRaw, LocalTime.of(23, 0));
        LocalTime end = parseLocalTimeOrDefault(endRaw, LocalTime.of(8, 0));
        if (start.equals(end)) return false;
        if (start.isBefore(end)) {
            return !now.isBefore(start) && now.isBefore(end);
        }
        // 跨夜区间，例如 23:00 -> 08:00
        return !now.isBefore(start) || now.isBefore(end);
    }

    public boolean isDndActiveNow() {
        return isWithinQuietHours(
                LocalTime.now(),
                flag(KEY_DND_ENABLED, true),
                get(KEY_DND_START, DEFAULT_DND_START),
                get(KEY_DND_END, DEFAULT_DND_END)
        );
    }

    public boolean isClawbotRemoteEnabled() {
        return flag(KEY_CLAWBOT_ENABLED, false)
                && "ilink".equals(clawbotMode())
                && flag(KEY_CLAWBOT_REMOTE_ENABLED, false)
                && !get(KEY_CLAWBOT_TOKEN, "").isEmpty()
                && !get(KEY_CLAWBOT_TO_USER_ID, "").isEmpty();
    }

    public String getBoundClawbotUserId() {
        return get(KEY_CLAWBOT_TO_USER_ID, "");
    }

    /** 直接回复微信 ClawBot（响应用户主动发来的远程指令，不受勿扰限制）。 */
    public DeliveryResult replyClawbotText(String text) {
        return sendClawbot(text);
    }

    /** 向指定渠道发送一条纯文本消息；channel 为空时自动广播至所有已启用渠道，避免静默丢消息。 */
    public boolean send(String channel, String text) {
        if (channel == null || channel.isBlank()) {
            return broadcast(text);
        }
        return sendWithDetail(channel, text).ok();
    }

    /** 向指定渠道发送一条纯文本消息，并返回明确的状态提示。 */
    public DeliveryResult sendWithDetail(String channel, String text) {
        if (channel == null || channel.isBlank()) {
            return new DeliveryResult(false, "未指定通知渠道");
        }
        return switch (channel.toLowerCase()) {
            case CHANNEL_FEISHU -> sendFeishu(text);
            case CHANNEL_FEISHU_APP -> sendFeishuApp(text);
            case CHANNEL_WECHAT -> sendWechat(text);
            case CHANNEL_CLAWBOT -> sendClawbot(text);
            default -> {
                log.warn("未知通知渠道: {}", channel);
                yield new DeliveryResult(false, "未知通知渠道：" + channel);
            }
        };
    }

    /** 发送到所有已启用的机器人渠道（常规消息遵守勿扰时段）。 */
    public boolean broadcast(String text) {
        if (isDndActiveNow()) {
            log.info("当前处于勿扰时段（{}-{}），已静默跳过常规通知",
                    normalizeHhmm(get(KEY_DND_START, DEFAULT_DND_START), DEFAULT_DND_START),
                    normalizeHhmm(get(KEY_DND_END, DEFAULT_DND_END), DEFAULT_DND_END));
            return false;
        }
        return broadcastWithDetail(text).ok();
    }

    /** 紧急告警广播（滑块/验证码人工接管、连续异常熔断），穿透勿扰时段强制送达。 */
    public boolean broadcastUrgent(String text) {
        return broadcastWithDetail(text).ok();
    }

    private static String normalizeHhmm(String raw, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        String t = raw.trim();
        if (!t.matches("^([01]?\\d|2[0-3]):[0-5]\\d$")) return fallback;
        String[] parts = t.split(":");
        return String.format("%02d:%02d", Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
    }

    private static String validateHhmm(Object raw, String errorMessage) {
        String s = raw == null ? "" : String.valueOf(raw).trim();
        if (!s.matches("^([01]?\\d|2[0-3]):[0-5]\\d$")) {
            throw new IllegalArgumentException(errorMessage);
        }
        String[] parts = s.split(":");
        return String.format("%02d:%02d", Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
    }

    private static LocalTime parseLocalTimeOrDefault(String raw, LocalTime fallback) {
        try {
            String norm = normalizeHhmm(raw, "");
            if (norm.isEmpty()) return fallback;
            String[] parts = norm.split(":");
            return LocalTime.of(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
        } catch (Exception ignored) {
            return fallback;
        }
    }

    /** 发送到所有已启用且已配置的渠道，并返回汇总结果说明。 */
    public DeliveryResult broadcastWithDetail(String text) {
        return broadcastWithDetailInternal(text, false);
    }

    /** 自动后台推送入口：若 ClawBot 会话已过期正处于退避窗口，跳过重复撞 ret=-2 避免日志刷屏与无效请求。 */
    DeliveryResult broadcastWithDetailInternal(String text, boolean honorClawbotBackoff) {
        boolean feishu = flag(KEY_FEISHU_ENABLED, false) && !get(KEY_FEISHU_WEBHOOK, "").isEmpty();
        boolean feishuApp = flag(KEY_FEISHU_APP_ENABLED, false) && isFeishuAppConfigured();
        boolean wechat = flag(KEY_WECHAT_ENABLED, false) && !get(KEY_WECHAT_WEBHOOK, "").isEmpty();
        boolean clawbot = flag(KEY_CLAWBOT_ENABLED, false) && isClawbotConfigured();
        if (!feishu && !feishuApp && !wechat && !clawbot) {
            log.debug("没有启用的通知渠道，跳过推送");
            return new DeliveryResult(false, "没有已启用且配置完整的通知渠道，请先开启开关并保存凭证");
        }
        int succeeded = 0;
        int failed = 0;
        StringBuilder details = new StringBuilder();
        if (feishu) {
            DeliveryResult r = sendFeishu(text);
            if (r.ok()) succeeded++; else failed++;
            appendChannelSummary(details, "飞书群", r);
        }
        if (feishuApp) {
            DeliveryResult r = sendFeishuApp(text);
            if (r.ok()) succeeded++; else failed++;
            appendChannelSummary(details, "飞书应用", r);
        }
        if (wechat) {
            DeliveryResult r = sendWechat(text);
            if (r.ok()) succeeded++; else failed++;
            appendChannelSummary(details, "企业微信", r);
        }
        if (clawbot) {
            DeliveryResult r = sendClawbot(text, honorClawbotBackoff);
            if (r.ok()) succeeded++; else failed++;
            appendChannelSummary(details, "微信 ClawBot", r);
        }
        if (succeeded > 0 && failed == 0) {
            return new DeliveryResult(true, "测试消息已发送（" + details + "）");
        }
        if (succeeded > 0) {
            return new DeliveryResult(true, "部分渠道发送成功：" + details);
        }
        return new DeliveryResult(false, "所有已启用渠道均发送失败：" + details);
    }

    private void appendChannelSummary(StringBuilder sb, String label, DeliveryResult result) {
        if (!sb.isEmpty()) {
            sb.append("；");
        }
        sb.append(label).append(result.ok() ? "成功" : "失败（" + result.message() + "）");
    }

    private DeliveryResult sendFeishu(String text) {
        String webhook = get(KEY_FEISHU_WEBHOOK, "");
        if (webhook.isEmpty()) {
            log.warn("飞书 webhook 未配置，跳过发送");
            return new DeliveryResult(false, "未配置 Webhook");
        }
        JSONObject payload = new JSONObject();
        payload.put("msg_type", "text");
        payload.put("content", new JSONObject().put("text", text));
        boolean ok = post(webhook, payload.toString(), "飞书群", Map.of());
        return ok ? new DeliveryResult(true, "飞书群机器人已发送") : new DeliveryResult(false, "请检查飞书群 Webhook 与网络");
    }

    private DeliveryResult sendFeishuApp(String text) {
        String domain = feishuAppDomain();
        String appId = get(KEY_FEISHU_APP_ID, "");
        String appSecret = get(KEY_FEISHU_APP_SECRET, "");
        String receiveIdType = feishuAppReceiveIdType();
        String receiveId = get(KEY_FEISHU_APP_RECEIVE_ID, "");
        if (appId.isEmpty() || appSecret.isEmpty() || receiveId.isEmpty()) {
            log.warn("飞书应用机器人配置不完整，跳过发送");
            return new DeliveryResult(false, "请补全 App ID、App Secret 和接收对象 ID");
        }
        return sendFeishuAppAttempt(domain, appId, appSecret, receiveIdType, receiveId, text, true);
    }

    private DeliveryResult sendFeishuAppAttempt(String domain, String appId, String appSecret,
                                                String receiveIdType, String receiveId, String text,
                                                boolean allowRetryOnExpiredToken) {
        String token = fetchFeishuTenantAccessToken(domain, appId, appSecret);
        if (token == null || token.isBlank()) {
            return new DeliveryResult(false, "获取飞书 tenant_access_token 失败，请核对 App ID / App Secret");
        }
        String url = domain + "/open-apis/im/v1/messages?receive_id_type="
                + URLEncoder.encode(receiveIdType, StandardCharsets.UTF_8);
        JSONObject payload = new JSONObject();
        payload.put("receive_id", receiveId);
        payload.put("msg_type", "text");
        payload.put("content", new JSONObject().put("text", text).toString());

        try {
            HttpResponse<String> response = httpClient().send(
                    HttpRequest.newBuilder()
                            .uri(URI.create(url))
                            .header("Content-Type", "application/json; charset=UTF-8")
                            .header("Authorization", "Bearer " + token)
                            .timeout(Duration.ofSeconds(15))
                            .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            JSONObject json = parseJsonOrNull(response.body());
            int code = json != null ? json.optInt("code", -1) : -1;
            if (response.statusCode() == 200 && code == 0) {
                log.info("飞书应用机器人通知发送成功 (receive_id_type={})", receiveIdType);
                return new DeliveryResult(true, "飞书应用机器人已发送");
            }
            if (allowRetryOnExpiredToken && (code == 99991663 || code == 99991668 || response.statusCode() == 401)) {
                clearFeishuTokenCache();
                return sendFeishuAppAttempt(domain, appId, appSecret, receiveIdType, receiveId, text, false);
            }
            String apiMsg = json != null ? json.optString("msg", "") : "";
            log.warn("飞书应用机器人发送失败: status={}, code={}, msg={}", response.statusCode(), code, shorten(apiMsg));
            String reason = apiMsg.isBlank() ? "HTTP " + response.statusCode() : "code=" + code + " " + shorten(apiMsg);
            return new DeliveryResult(false, reason);
        } catch (Exception e) {
            log.warn("飞书应用机器人发送异常 ({})", e.getClass().getSimpleName());
            return new DeliveryResult(false, "网络异常，请检查与飞书开放平台的连通性");
        }
    }

    private String fetchFeishuTenantAccessToken(String domain, String appId, String appSecret) {
        String cacheKey = domain + "|" + appId + "|" + appSecret.hashCode();
        long now = System.currentTimeMillis();
        if (cacheKey.equals(cachedFeishuTokenKey) && !cachedFeishuToken.isEmpty() && now < cachedFeishuTokenExpireAt) {
            return cachedFeishuToken;
        }
        synchronized (feishuTokenLock) {
            if (cacheKey.equals(cachedFeishuTokenKey) && !cachedFeishuToken.isEmpty() && System.currentTimeMillis() < cachedFeishuTokenExpireAt) {
                return cachedFeishuToken;
            }
            try {
                String url = domain + "/open-apis/auth/v3/tenant_access_token/internal";
                JSONObject body = new JSONObject();
                body.put("app_id", appId);
                body.put("app_secret", appSecret);
                HttpResponse<String> response = httpClient().send(
                        HttpRequest.newBuilder()
                                .uri(URI.create(url))
                                .header("Content-Type", "application/json; charset=UTF-8")
                                .timeout(Duration.ofSeconds(15))
                                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                JSONObject json = parseJsonOrNull(response.body());
                if (response.statusCode() == 200 && json != null && json.optInt("code", -1) == 0) {
                    String token = json.optString("tenant_access_token", "").trim();
                    long expireSeconds = Math.max(60L, json.optLong("expire", 7200L) - 120L);
                    if (!token.isEmpty()) {
                        cachedFeishuTokenKey = cacheKey;
                        cachedFeishuToken = token;
                        cachedFeishuTokenExpireAt = System.currentTimeMillis() + expireSeconds * 1000L;
                        return token;
                    }
                }
                int code = json != null ? json.optInt("code", -1) : -1;
                log.warn("获取飞书 tenant_access_token 失败: status={}, code={}", response.statusCode(), code);
            } catch (Exception e) {
                log.warn("获取飞书 tenant_access_token 异常 ({})", e.getClass().getSimpleName());
            }
            return null;
        }
    }

    private void clearFeishuTokenCache() {
        synchronized (feishuTokenLock) {
            cachedFeishuTokenKey = "";
            cachedFeishuToken = "";
            cachedFeishuTokenExpireAt = 0L;
        }
    }

    private DeliveryResult sendWechat(String text) {
        String webhook = get(KEY_WECHAT_WEBHOOK, "");
        if (webhook.isEmpty()) {
            log.warn("企业微信 webhook 未配置，跳过发送");
            return new DeliveryResult(false, "未配置 Webhook");
        }
        JSONObject payload = new JSONObject();
        payload.put("msgtype", "text");
        payload.put("text", new JSONObject().put("content", text));
        boolean ok = post(webhook, payload.toString(), "企业微信", Map.of());
        return ok ? new DeliveryResult(true, "企业微信机器人已发送") : new DeliveryResult(false, "请检查企业微信 Webhook 与网络");
    }

    private DeliveryResult sendClawbot(String text) {
        return sendClawbot(text, false);
    }

    private DeliveryResult sendClawbot(String text, boolean honorBackoff) {
        if ("webhook".equals(clawbotMode())) {
            return sendClawbotWebhook(text);
        }
        return sendClawbotIlink(text, honorBackoff);
    }

    private DeliveryResult sendClawbotWebhook(String text) {
        String webhook = get(KEY_CLAWBOT_WEBHOOK, "");
        if (webhook.isEmpty()) {
            log.warn("微信 ClawBot 网关 Webhook 未配置，跳过发送");
            return new DeliveryResult(false, "未配置 ClawBot 网关 Webhook");
        }
        String token = get(KEY_CLAWBOT_WEBHOOK_TOKEN, "");
        JSONObject payload = new JSONObject();
        payload.put("message", text);
        payload.put("content", text);
        payload.put("text", text);
        payload.put("msg", text);
        Map<String, String> headers = token.isEmpty()
                ? Map.of()
                : Map.of("Authorization", "Bearer " + token);
        boolean ok = post(webhook, payload.toString(), "微信 ClawBot 网关", headers);
        return ok ? new DeliveryResult(true, "微信 ClawBot 网关已发送") : new DeliveryResult(false, "请检查 ClawBot 网关地址与 Token");
    }

    private record ClawbotHttpAttempt(boolean ok, int httpStatus, int code, String errMsg, boolean networkError) {}

    private DeliveryResult sendClawbotIlink(String text, boolean honorBackoff) {
        String baseUrl = clawbotBaseUrl(null);
        String botToken = get(KEY_CLAWBOT_TOKEN, "");
        String toUserId = get(KEY_CLAWBOT_TO_USER_ID, "");
        if (botToken.isEmpty() || toUserId.isEmpty()) {
            log.warn("微信 ClawBot (iLink) 凭证未配置完整，跳过发送");
            return new DeliveryResult(false, "请先扫码绑定或填写 Bot Token 与接收人 ID");
        }
        long now = System.currentTimeMillis();
        if (honorBackoff && now < clawbotSessionBackoffUntil) {
            long remainSec = Math.max(1L, (clawbotSessionBackoffUntil - now) / 1000L);
            log.debug("微信 ClawBot 被动会话过期退避中（剩余 {} 秒），跳过本次后台推送；在微信发一条消息给 Bot 即可立即恢复", remainSec);
            return new DeliveryResult(false, "微信 ClawBot 会话过期冷却中（等待用户在微信向 Bot 发消息激活）");
        }
        String contextToken = get(KEY_CLAWBOT_CONTEXT_TOKEN, "");
        boolean syncedThisCall = false;
        if (contextToken.isEmpty()) {
            // 尝试快速拉取一次入站会话，避免用户刚发过消息但还没点同步。
            ClawbotSessionSync sync = syncClawbotSession(3);
            syncedThisCall = true;
            if (sync.synced()) {
                contextToken = get(KEY_CLAWBOT_CONTEXT_TOKEN, "");
                String refreshedUser = get(KEY_CLAWBOT_TO_USER_ID, "");
                if (!refreshedUser.isEmpty()) {
                    toUserId = refreshedUser;
                }
            }
        }

        ClawbotHttpAttempt first = postClawbotMessage(baseUrl, botToken, toUserId, contextToken, text);
        if (first.ok()) {
            clawbotSessionBackoffUntil = 0L;
            log.info("微信 ClawBot (iLink) 通知发送成功");
            if (contextToken.isEmpty()) {
                return new DeliveryResult(true, "已提交到微信 ClawBot（未检测到 Context Token，如手机未收到请先在微信给 Bot 发一条消息再点同步会话）");
            }
            return new DeliveryResult(true, "微信 ClawBot 已发送");
        }
        if (first.networkError()) {
            return new DeliveryResult(false, "无法连接 ClawBot 接口，请检查 Base URL 与网络");
        }

        // 会话过期自愈（典型：历史 context_token 失效导致 status=200, ret=-2, msg=prepare failed）
        String prevToken = contextToken;
        if (!syncedThisCall) {
            ClawbotSessionSync sync = syncClawbotSession(3);
            if (sync.synced()) {
                String refreshedToken = get(KEY_CLAWBOT_CONTEXT_TOKEN, "");
                String refreshedUser = get(KEY_CLAWBOT_TO_USER_ID, "");
                if (!refreshedUser.isEmpty()) {
                    toUserId = refreshedUser;
                }
                if (!refreshedToken.isEmpty() && !refreshedToken.equals(prevToken)) {
                    log.info("微信 ClawBot 检测到新入站会话，已刷新 Context Token 并自动重发");
                    ClawbotHttpAttempt retryFresh = postClawbotMessage(baseUrl, botToken, toUserId, refreshedToken, text);
                    if (retryFresh.ok()) {
                        clawbotSessionBackoffUntil = 0L;
                        log.info("微信 ClawBot (iLink) 刷新 Context Token 后重发成功");
                        return new DeliveryResult(true, "微信 ClawBot 已自动刷新会话并发送成功");
                    }
                    first = retryFresh;
                    contextToken = refreshedToken;
                }
            }
        }

        // 若旧 context_token 已过期且微信侧暂无新入站消息，清空失效缓存并尝试无 token 投递一次，避免后续持续携带脏 token
        if (!prevToken.isEmpty() && first.code() == -2 && prevToken.equals(contextToken)) {
            configService.updateConfig(KEY_CLAWBOT_CONTEXT_TOKEN, "");
            contextToken = "";
            ClawbotHttpAttempt retryBare = postClawbotMessage(baseUrl, botToken, toUserId, "", text);
            if (retryBare.ok()) {
                clawbotSessionBackoffUntil = 0L;
                log.info("微信 ClawBot 已清理过期 Context Token 并发送成功");
                return new DeliveryResult(true, "微信 ClawBot 已清理过期 Context Token 并发送（如手机未收到请在微信给 Bot 发条消息续期会话）");
            }
            clawbotSessionBackoffUntil = System.currentTimeMillis() + CLAWBOT_EXPIRED_BACKOFF_MS;
            log.warn("微信 ClawBot (iLink) 会话 Context Token 已过期（ret=-2），已清理失效缓存并开启 10 分钟自动退避；请在微信向 Bot 发送任意消息（如「状态」）激活会话窗口");
            return new DeliveryResult(false, "微信被动推送会话已过期（ret=-2），请在手机微信向 ClawBot 发一条消息（如「状态」）即可自动续期");
        }

        if (first.code() == -2) {
            clawbotSessionBackoffUntil = System.currentTimeMillis() + CLAWBOT_EXPIRED_BACKOFF_MS;
        }
        log.warn("微信 ClawBot (iLink) 发送失败: status={}, code={}, msg={}",
                first.httpStatus(), first.code(), shorten(first.errMsg()));
        String hint = contextToken.isEmpty()
                ? "缺少有效会话 Context Token，请先在微信给 Bot 发条消息后点「同步最新会话」"
                : "ret=" + first.code() + (first.errMsg().isBlank()
                ? "（如会话已过期，请在微信给 Bot 发一条消息后点「同步最新会话」）"
                : " " + shorten(first.errMsg()));
        return new DeliveryResult(false, hint);
    }

    private ClawbotHttpAttempt postClawbotMessage(
            String baseUrl,
            String botToken,
            String toUserId,
            String contextToken,
            String text
    ) {
        JSONObject msg = new JSONObject();
        msg.put("from_user_id", "");
        msg.put("to_user_id", toUserId);
        msg.put("client_id", UUID.randomUUID().toString());
        msg.put("message_type", 2);
        msg.put("message_state", 2);
        if (contextToken != null && !contextToken.isEmpty()) {
            msg.put("context_token", contextToken);
        }
        msg.put("item_list", new JSONArray().put(
                new JSONObject()
                        .put("type", 1)
                        .put("text_item", new JSONObject().put("text", text))
        ));

        JSONObject payload = new JSONObject();
        payload.put("msg", msg);
        payload.put("base_info", new JSONObject().put("channel_version", CLAWBOT_CHANNEL_VERSION));

        String url = baseUrl + "/ilink/bot/sendmessage";
        try {
            HttpResponse<String> response = httpClient().send(
                    HttpRequest.newBuilder()
                            .uri(URI.create(url))
                            .header("Content-Type", "application/json; charset=UTF-8")
                            .header("AuthorizationType", "ilink_bot_token")
                            .header("Authorization", "Bearer " + botToken)
                            .header("X-WECHAT-UIN", randomWechatUinHeader())
                            .timeout(Duration.ofSeconds(15))
                            .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            JSONObject json = parseJsonOrNull(response.body());
            boolean hasErrorRet = json != null && json.has("ret") && json.optInt("ret", 0) != 0;
            boolean hasErrorCode = json != null && json.has("errcode") && json.optInt("errcode", 0) != 0;
            if (response.statusCode() >= 200 && response.statusCode() < 300 && !hasErrorRet && !hasErrorCode) {
                return new ClawbotHttpAttempt(true, response.statusCode(), 0, "", false);
            }
            int code = hasErrorRet ? json.optInt("ret", -1)
                    : (hasErrorCode ? json.optInt("errcode", -1) : response.statusCode());
            String errMsg = json != null ? json.optString("errmsg", json.optString("msg", "")) : "";
            return new ClawbotHttpAttempt(false, response.statusCode(), code, errMsg, false);
        } catch (Exception e) {
            log.warn("微信 ClawBot (iLink) 发送异常 ({})", e.getClass().getSimpleName());
            return new ClawbotHttpAttempt(false, 0, -1, e.getClass().getSimpleName(), true);
        }
    }

    // ------------------------------------------------------------------
    // 微信 ClawBot 扫码绑定 & 会话同步
    // ------------------------------------------------------------------

    /** 申请微信 ClawBot iLink 登录二维码。 */
    public ClawbotQrStart startClawbotQrLogin(String overrideBaseUrl) {
        final String baseUrl;
        try {
            baseUrl = clawbotBaseUrl(overrideBaseUrl);
        } catch (IllegalArgumentException e) {
            return new ClawbotQrStart(false, "", "", e.getMessage());
        }
        String url = baseUrl + "/ilink/bot/get_bot_qrcode?bot_type=3";
        try {
            HttpResponse<String> response = httpClient().send(
                    HttpRequest.newBuilder()
                            .uri(URI.create(url))
                            .header("Accept", "application/json")
                            .timeout(Duration.ofSeconds(15))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            JSONObject json = parseJsonOrNull(response.body());
            if (response.statusCode() == 200 && json != null) {
                String qrcode = json.optString("qrcode", "").trim();
                String content = json.optString("qrcode_img_content", "").trim();
                if (!qrcode.isEmpty() && !content.isEmpty()) {
                    if (overrideBaseUrl != null && !overrideBaseUrl.isBlank() && isAllowedClawbotBaseUrl(overrideBaseUrl.trim())) {
                        configService.updateConfig(KEY_CLAWBOT_BASE_URL, stripTrailingSlash(overrideBaseUrl.trim()));
                    }
                    return new ClawbotQrStart(true, qrcode, content, "请使用微信扫描二维码确认绑定");
                }
            }
            log.warn("获取微信 ClawBot 二维码失败: status={}", response.statusCode());
            return new ClawbotQrStart(false, "", "", "获取微信 ClawBot 二维码失败，请检查网络或 Base URL");
        } catch (Exception e) {
            log.warn("获取微信 ClawBot 二维码异常 ({})", e.getClass().getSimpleName());
            return new ClawbotQrStart(false, "", "", "无法连接微信 ClawBot 登录服务");
        }
    }

    /** 轮询微信 ClawBot 二维码扫描状态；确认后直接将凭证写入本地 config 表，不向浏览器回传 Token。 */
    public ClawbotQrStatus pollClawbotQrStatus(String qrcode, String overrideBaseUrl) {
        if (qrcode == null || qrcode.isBlank()) {
            return new ClawbotQrStatus(false, "invalid", false, "缺少二维码标识");
        }
        final String baseUrl;
        try {
            baseUrl = clawbotBaseUrl(overrideBaseUrl);
        } catch (IllegalArgumentException e) {
            return new ClawbotQrStatus(false, "invalid", false, e.getMessage());
        }
        String url = baseUrl + "/ilink/bot/get_qrcode_status?qrcode="
                + URLEncoder.encode(qrcode.trim(), StandardCharsets.UTF_8);
        try {
            HttpResponse<String> response = httpClient().send(
                    HttpRequest.newBuilder()
                            .uri(URI.create(url))
                            .header("Accept", "application/json")
                            .header("iLink-App-ClientVersion", "1")
                            .timeout(Duration.ofSeconds(15))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            JSONObject json = parseJsonOrNull(response.body());
            if (response.statusCode() != 200 || json == null) {
                return new ClawbotQrStatus(false, "error", false, "查询扫码状态失败");
            }
            String status = json.optString("status", "wait").trim().toLowerCase();
            if ("confirmed".equals(status)) {
                String token = json.optString("bot_token", "").trim();
                String userId = json.optString("ilink_user_id", "").trim();
                String returnedBase = json.optString("baseurl", "").trim();
                if (token.isEmpty()) {
                    return new ClawbotQrStatus(false, "confirmed", false, "扫码已确认但未返回 Bot Token");
                }
                configService.updateConfig(KEY_CLAWBOT_MODE, "ilink");
                configService.updateConfig(KEY_CLAWBOT_TOKEN, token);
                if (!userId.isEmpty()) {
                    configService.updateConfig(KEY_CLAWBOT_TO_USER_ID, userId);
                }
                if (!returnedBase.isEmpty() && isAllowedClawbotReturnedBase(returnedBase, baseUrl)) {
                    configService.updateConfig(KEY_CLAWBOT_BASE_URL, stripTrailingSlash(returnedBase));
                }
                configService.updateConfig(KEY_CLAWBOT_UPDATES_BUF, "");
                configService.updateConfig(KEY_CLAWBOT_ENABLED, "true");
                log.info("微信 ClawBot 扫码绑定成功，凭证已写入本地配置");
                return new ClawbotQrStatus(true, "confirmed", true,
                        "微信 ClawBot 绑定成功！请用微信给 Bot 发一条消息，再点「同步最新会话」以获取推送上下文。");
            }
            return switch (status) {
                case "scaned", "scanned" -> new ClawbotQrStatus(true, "scaned", false, "已扫码，请在微信手机端点击确认");
                case "expired" -> new ClawbotQrStatus(true, "expired", false, "二维码已过期，请重新获取");
                default -> new ClawbotQrStatus(true, "wait", false, "等待微信扫码…");
            };
        } catch (Exception e) {
            log.warn("轮询微信 ClawBot 扫码状态异常 ({})", e.getClass().getSimpleName());
            return new ClawbotQrStatus(false, "error", false, "查询扫码状态超时或网络异常");
        }
    }

    /** 拉取一次 ClawBot /ilink/bot/getupdates，捕获最新入站消息的 context_token 与发送人 ID。 */
    public ClawbotSessionSync syncClawbotSession(int timeoutSeconds) {
        String baseUrl = clawbotBaseUrl(null);
        String botToken = get(KEY_CLAWBOT_TOKEN, "");
        if (botToken.isEmpty()) {
            return new ClawbotSessionSync(false, false, "请先扫码绑定或保存 Bot Token");
        }
        String cursor = get(KEY_CLAWBOT_UPDATES_BUF, "");
        JSONObject payload = new JSONObject();
        payload.put("get_updates_buf", cursor);
        payload.put("base_info", new JSONObject().put("channel_version", CLAWBOT_CHANNEL_VERSION));

        int boundedTimeout = Math.max(2, Math.min(timeoutSeconds, 20));
        String url = baseUrl + "/ilink/bot/getupdates";
        try {
            HttpResponse<String> response = httpClient().send(
                    HttpRequest.newBuilder()
                            .uri(URI.create(url))
                            .header("Content-Type", "application/json; charset=UTF-8")
                            .header("AuthorizationType", "ilink_bot_token")
                            .header("Authorization", "Bearer " + botToken)
                            .header("X-WECHAT-UIN", randomWechatUinHeader())
                            .timeout(Duration.ofSeconds(boundedTimeout))
                            .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            JSONObject json = parseJsonOrNull(response.body());
            if (response.statusCode() != 200 || json == null) {
                return new ClawbotSessionSync(false, false, "同步会话失败（HTTP " + response.statusCode() + "）");
            }
            if (json.has("ret") && json.optInt("ret", 0) != 0) {
                return new ClawbotSessionSync(false, false, "同步会话返回错误码 ret=" + json.optInt("ret", -1));
            }
            String nextCursor = json.optString("get_updates_buf", "");
            if (!nextCursor.isBlank()) {
                configService.updateConfig(KEY_CLAWBOT_UPDATES_BUF, nextCursor.trim());
            }
            JSONArray msgs = json.optJSONArray("msgs");
            String latestContext = "";
            String latestUser = "";
            if (msgs != null) {
                for (int i = 0; i < msgs.length(); i++) {
                    JSONObject item = msgs.optJSONObject(i);
                    if (item == null) continue;
                    if (item.optInt("message_type", 1) == 2) continue;
                    String ctx = item.optString("context_token", "").trim();
                    String from = item.optString("from_user_id", "").trim();
                    if (!ctx.isEmpty()) {
                        latestContext = ctx;
                    }
                    if (!from.isEmpty()) {
                        latestUser = from;
                    }
                }
            }
            if (!latestContext.isEmpty()) {
                configService.updateConfig(KEY_CLAWBOT_CONTEXT_TOKEN, latestContext);
                if (!latestUser.isEmpty()) {
                    configService.updateConfig(KEY_CLAWBOT_TO_USER_ID, latestUser);
                }
                clawbotSessionBackoffUntil = 0L;
                log.info("已同步微信 ClawBot 最新会话上下文");
                return new ClawbotSessionSync(true, true, "已捕获最新会话 Context Token 与接收人，现在可发送测试消息");
            }
            return new ClawbotSessionSync(true, false, "暂未收到新消息：请先在微信给 ClawBot 发一句「在吗」，然后再次点击「同步最新会话」");
        } catch (java.net.http.HttpTimeoutException e) {
            return new ClawbotSessionSync(true, false, "等待期间暂未收到微信消息：请先在微信给 ClawBot 发一条消息，再点击「同步最新会话」");
        } catch (Exception e) {
            log.warn("同步微信 ClawBot 会话异常 ({})", e.getClass().getSimpleName());
            return new ClawbotSessionSync(false, false, "同步会话失败，请检查网络与 Bot Token");
        }
    }

    /** 轮询一次微信 ClawBot 入站文本消息（用于双向远程指令），自动推进游标并过滤机器人自身发言。 */
    public List<ClawbotInboundMessage> pollInboundClawbotMessages(int timeoutSeconds) {
        List<ClawbotInboundMessage> out = new ArrayList<>();
        if (!isClawbotRemoteEnabled()) {
            return out;
        }
        String baseUrl = clawbotBaseUrl(null);
        String botToken = get(KEY_CLAWBOT_TOKEN, "");
        String boundOwner = get(KEY_CLAWBOT_TO_USER_ID, "");
        String cursor = get(KEY_CLAWBOT_UPDATES_BUF, "");
        JSONObject payload = new JSONObject();
        payload.put("get_updates_buf", cursor);
        payload.put("base_info", new JSONObject().put("channel_version", CLAWBOT_CHANNEL_VERSION));

        int boundedTimeout = Math.max(2, Math.min(timeoutSeconds, 12));
        String url = baseUrl + "/ilink/bot/getupdates";
        try {
            HttpResponse<String> response = httpClient().send(
                    HttpRequest.newBuilder()
                            .uri(URI.create(url))
                            .header("Content-Type", "application/json; charset=UTF-8")
                            .header("AuthorizationType", "ilink_bot_token")
                            .header("Authorization", "Bearer " + botToken)
                            .header("X-WECHAT-UIN", randomWechatUinHeader())
                            .timeout(Duration.ofSeconds(boundedTimeout))
                            .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            JSONObject json = parseJsonOrNull(response.body());
            if (response.statusCode() != 200 || json == null) {
                return out;
            }
            if (json.has("ret") && json.optInt("ret", 0) != 0) {
                return out;
            }
            String nextCursor = json.optString("get_updates_buf", "");
            if (!nextCursor.isBlank() && !nextCursor.trim().equals(cursor)) {
                configService.updateConfig(KEY_CLAWBOT_UPDATES_BUF, nextCursor.trim());
            }
            JSONArray msgs = json.optJSONArray("msgs");
            if (msgs == null) {
                return out;
            }
            for (int i = 0; i < msgs.length(); i++) {
                JSONObject item = msgs.optJSONObject(i);
                if (item == null || item.optInt("message_type", 1) == 2) continue;
                String from = item.optString("from_user_id", "").trim();
                String ctx = item.optString("context_token", "").trim();
                String text = extractClawbotText(item);
                String msgId = item.optString("message_id", item.optString("client_id", "")).trim();
                if (msgId.isEmpty()) {
                    msgId = from + "|" + ctx + "|" + text;
                }
                // 仅当发送人是已绑定本人时才刷新 context_token 并立即解除退避窗口
                if (!boundOwner.isEmpty() && boundOwner.equals(from) && !ctx.isEmpty()) {
                    configService.updateConfig(KEY_CLAWBOT_CONTEXT_TOKEN, ctx);
                    clawbotSessionBackoffUntil = 0L;
                }
                if (!text.isEmpty()) {
                    out.add(new ClawbotInboundMessage(from, ctx, text, msgId));
                }
            }
        } catch (java.net.http.HttpTimeoutException ignored) {
            // 长轮询无新消息属正常情况
        } catch (Exception e) {
            log.debug("后台轮询 ClawBot 指令异常 ({})", e.getClass().getSimpleName());
        }
        return out;
    }

    public static String extractClawbotText(JSONObject item) {
        if (item == null) return "";
        JSONArray items = item.optJSONArray("item_list");
        if (items != null) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < items.length(); i++) {
                JSONObject part = items.optJSONObject(i);
                if (part == null) continue;
                JSONObject textObj = part.optJSONObject("text_item");
                if (textObj != null) {
                    String t = textObj.optString("text", "").trim();
                    if (!t.isEmpty()) {
                        if (!sb.isEmpty()) sb.append(" ");
                        sb.append(t);
                    }
                }
            }
            if (!sb.isEmpty()) return sb.toString().trim();
        }
        String direct = item.optString("text", "").trim();
        if (!direct.isEmpty()) return direct;
        return item.optString("content", "").trim();
    }

    // ------------------------------------------------------------------
    // HTTP 工具与出站 URL 校验
    // ------------------------------------------------------------------

    private HttpClient httpClient() {
        return sharedHttpClient;
    }

    private boolean isLoopbackHost(String host) {
        if (host == null) return false;
        String lower = host.toLowerCase(Locale.ROOT);
        return "127.0.0.1".equals(lower) || "localhost".equals(lower) || "::1".equals(lower) || "[::1]".equals(lower);
    }

    private boolean isSafeOutboundUri(URI uri) {
        if (uri == null || uri.getUserInfo() != null) return false;
        String host = uri.getHost();
        if (host == null || host.isBlank()) return false;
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
            // 离线或未解析域名放行，仅阻断受限地址字面量。
        }
        return true;
    }

    private boolean isAllowedFeishuOrigin(String value) {
        URI uri = parseHttpUri(value);
        if (!isSafeOutboundUri(uri)) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (allowLoopbackOverride && isLoopbackHost(host)) return true;
        return "https".equalsIgnoreCase(uri.getScheme()) && VALID_FEISHU_HOSTS.contains(host);
    }

    private boolean isAllowedFeishuWebhook(String value) {
        URI uri = parseHttpUri(value);
        if (!isSafeOutboundUri(uri)) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (allowLoopbackOverride && isLoopbackHost(host)) return true;
        return "https".equalsIgnoreCase(uri.getScheme()) && VALID_FEISHU_HOSTS.contains(host);
    }

    private boolean isAllowedWechatWebhook(String value) {
        URI uri = parseHttpUri(value);
        if (!isSafeOutboundUri(uri)) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (allowLoopbackOverride && isLoopbackHost(host)) return true;
        return "https".equalsIgnoreCase(uri.getScheme()) && VALID_WECHAT_HOSTS.contains(host);
    }

    private boolean isAllowedClawbotBaseUrl(String value) {
        URI uri = parseHttpUri(value);
        if (!isSafeOutboundUri(uri)) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (isLoopbackHost(host)) {
            return allowLoopbackOverride || "http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme());
        }
        return "https".equalsIgnoreCase(uri.getScheme());
    }

    private boolean isAllowedClawbotReturnedBase(String returnedBase, String currentBaseUrl) {
        URI ret = parseHttpUri(returnedBase);
        if (!isSafeOutboundUri(ret)) return false;
        String retHost = ret.getHost().toLowerCase(Locale.ROOT);
        if ("https".equalsIgnoreCase(ret.getScheme()) && (retHost.equals("weixin.qq.com") || retHost.endsWith(".weixin.qq.com"))) {
            return true;
        }
        URI cur = parseHttpUri(currentBaseUrl);
        return cur != null
                && ret.getScheme().equalsIgnoreCase(cur.getScheme())
                && retHost.equalsIgnoreCase(cur.getHost())
                && ret.getPort() == cur.getPort();
    }

    private boolean isSafeGeneralWebhook(String value) {
        URI uri = parseHttpUri(value);
        return isSafeOutboundUri(uri);
    }

    private static URI parseHttpUri(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(value.trim());
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return null;
            }
            return uri.getHost() == null ? null : uri;
        } catch (Exception e) {
            return null;
        }
    }

    private boolean post(String webhook, String body, String label, Map<String, String> extraHeaders) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(webhook))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .timeout(Duration.ofSeconds(15))
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            for (Map.Entry<String, String> h : extraHeaders.entrySet()) {
                builder.header(h.getKey(), h.getValue());
            }
            HttpResponse<String> response = httpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                log.info("{}通知发送成功: {}", label, shorten(response.body()));
                return true;
            }
            log.warn("{}通知发送失败: status={}, body={}", label, response.statusCode(), shorten(response.body()));
            return false;
        } catch (Exception e) {
            log.warn("{}通知发送异常 ({})", label, e.getClass().getSimpleName());
            return false;
        }
    }

    private static JSONObject parseJsonOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return new JSONObject(raw);
        } catch (Exception e) {
            return null;
        }
    }

    private static String randomWechatUinHeader() {
        long uint32 = Integer.toUnsignedLong(RANDOM.nextInt());
        return Base64.getEncoder().encodeToString(Long.toString(uint32).getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isHttpUrl(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) && uri.getHost() != null;
        } catch (Exception e) {
            return false;
        }
    }

    private static String stripTrailingSlash(String url) {
        int end = url.length();
        while (end > 0 && url.charAt(end - 1) == '/') {
            end--;
        }
        return url.substring(0, end);
    }

    private String shorten(String s) {
        if (s == null) {
            return "";
        }
        return s.length() <= 200 ? s : s.substring(0, 200) + "...";
    }

    // ------------------------------------------------------------------
    // 任务生命周期
    // ------------------------------------------------------------------

    private TaskState stateFor(String p) {
        String key = (p == null || p.isBlank()) ? "default" : p.trim().toLowerCase(Locale.ROOT);
        lastActivePlatform = key;
        return taskStates.computeIfAbsent(key, ignored -> new TaskState());
    }

    public void onTaskStart(String platform) {
        TaskState state = stateFor(platform);
        synchronized (state) {
            state.taskStartAt = System.currentTimeMillis();
            state.deliveredTotal = 0;
            state.lastNotifiedAt = 0;
        }
        if (!flag(KEY_ON_START, true)) {
            return;
        }
        String text = String.format("【开始投递】%s %s\n任务已启动，登录态与浏览器自动化引擎就绪。",
                platformLabel(platform), LocalDateTime.now().format(TIME_FMT));
        dispatch(text, true);
    }

    public void onProgress(String platform, String message, Integer current, Integer total) {
        if (current == null) {
            return;
        }
        int every = everyN();
        TaskState state = stateFor(platform);
        boolean shouldSend = false;
        synchronized (state) {
            state.deliveredTotal = Math.max(state.deliveredTotal, current);
            if (every > 0 && state.deliveredTotal - state.lastNotifiedAt >= every) {
                state.lastNotifiedAt = state.deliveredTotal;
                shouldSend = true;
            }
        }
        if (!shouldSend) {
            return;
        }
        String text = String.format("【%s进度】已处理 %d%s\n最近：%s",
                platformLabel(platform), current, total == null ? "" : "/" + total, message);
        dispatch(text, false);
    }

    public void onTaskFinish(String platform, int delivered, String extra) {
        TaskState state = stateFor(platform);
        long seconds;
        synchronized (state) {
            seconds = state.taskStartAt > 0 ? (System.currentTimeMillis() - state.taskStartAt) / 1000 : 0;
            state.taskStartAt = 0L;
        }
        if (!flag(KEY_ON_FINISH, true)) {
            return;
        }
        String raw = String.format("【投递结束】%s\n本次共发起 %d 个沟通，耗时 %d 分 %d 秒。%s",
                platformLabel(platform), delivered, seconds / 60, seconds % 60,
                extra == null || extra.isBlank() ? "" : "\n" + extra);
        dispatch(raw, true);
    }

    /**
     * 异步推送任务生命周期通知（绝不阻塞 playwright-thread 浏览器线程）；
     * summary=true 且 AI 汇总开启时，在后台通知线程中改写摘要后再发。
     */
    private void dispatch(String rawText, boolean allowSummary) {
        if (isDndActiveNow()) {
            log.info("当前处于勿扰时段（{}-{}），已静默跳过常规通知",
                    normalizeHhmm(get(KEY_DND_START, DEFAULT_DND_START), DEFAULT_DND_START),
                    normalizeHhmm(get(KEY_DND_END, DEFAULT_DND_END), DEFAULT_DND_END));
            return;
        }
        try {
            asyncNotifyExecutor.execute(() -> {
                try {
                    String text = rawText;
                    if (allowSummary && flag(KEY_SUMMARY_ENABLED, false)) {
                        String summarized = summarize(rawText);
                        if (summarized != null && !summarized.isBlank()) {
                            text = summarized.trim();
                        }
                    }
                    broadcastWithDetailInternal(text, true);
                } catch (Exception e) {
                    log.debug("后台异步通知任务异常: {}", e.getMessage());
                }
            });
        } catch (Exception ignored) {}
    }

    /** 仅用于单测/状态查询：当前 ClawBot 是否处于 ret=-2 会话过期退避窗口。 */
    public boolean isClawbotBackoffActive() {
        return System.currentTimeMillis() < clawbotSessionBackoffUntil;
    }

    /** 调 AI 把原始统计改写成一段可直接发群里的战报；失败返回 null 由调用方降级。 */
    public String summarize(String rawText) {
        try {
            String prompt = "你是求职者的投递助理。把下面的投递统计改写成一条中文通知，"
                    + "保留关键数字（沟通数、耗时），语气简洁专业，不超过 120 字，不要加标题符号，不要编造数据：\n"
                    + rawText;
            return aiService.sendRequest(prompt);
        } catch (Exception e) {
            log.warn("AI 汇总失败，改发原始统计: {}", e.getMessage());
            return null;
        }
    }

    private String platformLabel(String p) {
        if (p == null) {
            return "投递";
        }
        return switch (p.toLowerCase()) {
            case "boss" -> "BOSS直聘";
            case "liepin" -> "猎聘";
            case "zhilian" -> "智联招聘";
            case "51job" -> "前程无忧";
            default -> p;
        };
    }

    public int deliveredTotal() {
        TaskState state = taskStates.get(lastActivePlatform);
        if (state == null) {
            return 0;
        }
        synchronized (state) {
            return state.deliveredTotal;
        }
    }
}
