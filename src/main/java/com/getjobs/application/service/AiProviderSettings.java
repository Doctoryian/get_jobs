package com.getjobs.application.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 草稿测试、验证后启用和离线保存共用同一套服务商与凭据解析规则。 */
@Service
@RequiredArgsConstructor
public class AiProviderSettings {
    private final AppConfigStore store;
    private final TransactionTemplate transactions;
    private final AiService ai;

    public static final class Rejected extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public final int status;
        public final String code;

        private Rejected(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }

    private static Rejected invalid(String message) {
        return new Rejected(400, "INVALID_SETTINGS", message);
    }

    private static Rejected changed() {
        return new Rejected(409, "SETTINGS_CHANGED", "服务商配置已在其他窗口更改。请刷新后核对，再重新提交。");
    }

    public Map<String, Object> snapshot() {
        return transactions.execute(status -> readSnapshot());
    }

    private Map<String, Object> readSnapshot() {
        Map<String, Object> out = new LinkedHashMap<>();
        String active = store.getActiveAiProvider();
        List<Map<String, Object>> list = new ArrayList<>();
        for (var p : AiProviderCatalog.PRESETS) {
            var scoped = store.readScopedAiConfig(p.key());
            String address = scoped.get("BASE_URL");
            boolean hasKey = !scoped.get("API_KEY").isEmpty();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", p.key());
            item.put("label", p.label());
            item.put("note", p.note());
            item.put("defaultBaseUrl", p.baseUrl());
            item.put("defaultModel", p.model());
            item.put("baseUrlConfigured", !address.isEmpty());
            item.put("baseUrlUpdatedAt", address.isEmpty() ? "" : store.getConfigUpdatedAt(AiProviderCatalog.keyPrefix(p.key()) + "BASE_URL"));
            item.put("customEndpoint", !address.isEmpty() && !address.equals(p.baseUrl())
                    && !("deepseek".equals(p.key()) && isOfficialDeepSeek(address)));
            item.put("modelConfigured", !scoped.get("MODEL").isEmpty());
            item.put("apiKeyConfigured", hasKey);
            item.put("apiKeyUpdatedAt", hasKey ? store.getConfigUpdatedAt(AiProviderCatalog.keyPrefix(p.key()) + "API_KEY") : "");
            item.put("configured", !address.isEmpty() && hasKey && !scoped.get("MODEL").isEmpty());
            item.put("active", p.key().equals(active));
            list.add(item);
        }
        out.put("success", true);
        out.put("activeProvider", AiProviderCatalog.isKnown(active) ? active : "");
        out.put("unknownProvider", !active.isEmpty() && !AiProviderCatalog.isKnown(active));
        out.put("providers", list);
        out.put("legacyConfigured", active.isEmpty() && !trim(store.getConfigValue("API_KEY")).isEmpty()
                && !trim(store.getConfigValue("BASE_URL")).isEmpty() && !trim(store.getConfigValue("MODEL")).isEmpty());
        return out;
    }

    public Map<String, Object> apply(Map<String, String> body, boolean testOnly) {
        var preset = AiProviderCatalog.byKey(body.get("provider"));
        if (preset == null) throw invalid("请选择已支持的 AI 服务商。");
        String provider = preset.key();
        boolean activate = !testOnly && flag(body.get("activate"));
        boolean verify = testOnly || flag(body.get("verify"));
        String prefix = AiProviderCatalog.keyPrefix(provider);
        // 读取快照后立即释放事务。外部请求期间不得占用 SQLite 锁。
        var before = transactions.execute(status -> readSelection(provider));
        // 页面上的地址不回显。先拦下过期窗口，避免新密钥被发到用户打开页面后才换上的网关。
        if (body.containsKey("expectedBaseUrlUpdatedAt")
                && !before.get("ADDRESS_TIME").equals(body.get("expectedBaseUrlUpdatedAt"))) throw changed();
        String address = trim(body.get("baseUrl"));
        String model = trim(body.get("model"));
        String key = trim(body.get("apiKey"));
        if (key.isEmpty() && body.get("apiKey") != null && !body.get("apiKey").isEmpty()) {
            throw invalid("密钥不能只包含空白字符。");
        }
        if (!address.isEmpty() && !address.equals(before.get("BASE_URL"))
                && !before.get("API_KEY").isEmpty() && key.isEmpty()) {
            throw invalid("更换接口地址时请重新输入该地址使用的 API Key，原密钥不会转交给新地址。");
        }
        String effectiveUrl = address.isEmpty() ? before.get("BASE_URL") : address;
        String effectiveModel = model.isEmpty() ? before.get("MODEL") : model;
        String effectiveKey = key.isEmpty() ? before.get("API_KEY") : key;
        if (effectiveUrl.isEmpty() || effectiveModel.isEmpty() || effectiveKey.isEmpty()) {
            throw invalid("请补齐接口地址、模型名称和 API Key。");
        }
        if (!AiService.canStoreBaseUrl(effectiveUrl)) {
            throw invalid("请填写不含凭据、查询参数或片段的 HTTPS 地址。仅本机回环可使用 HTTP。");
        }
        if (!AiService.isValidCredential(effectiveKey)) {
            throw invalid("请粘贴 API Key 原文，不要带 Bearer 前缀、掩码或空白字符。");
        }
        if (verify) {
            if (!AiService.isSafeBaseUrl(effectiveUrl)) {
                throw new Rejected(502, "NETWORK", "无法安全解析服务商地址，请核对地址和网络。");
            }
            try {
                ModelCatalogCheck.verify(modelsEndpoint(effectiveUrl), effectiveKey, effectiveModel, false);
            } catch (ModelCatalogCheck.Failure e) {
                throw new Rejected(502, e.code, e.getMessage());
            }
        }
        if (testOnly) {
            return Map.of("success", true, "verified", true, "message", "模型列表中有此模型。未保存配置，未测试生成。");
        }
        Map<String, String> changes = new LinkedHashMap<>();
        if (!address.isEmpty()) changes.put(prefix + "BASE_URL", address);
        if (!model.isEmpty()) changes.put(prefix + "MODEL", model);
        if (!key.isEmpty()) changes.put(prefix + "API_KEY", key);
        if (activate) changes.put("AI_PROVIDER", provider);
        var saved = transactions.execute(status -> {
            if (!before.equals(readSelection(provider))) throw changed();
            changes.forEach(store::writeConfig);
            return readSnapshot();
        });
        if (activate || provider.equals(before.get("PROVIDER"))) ai.clearScoreCache();
        saved.put("verified", verify);
        saved.put("message", preset.label() + (activate ? " 已保存并启用。" : " 已保存。")
                + (verify ? "已核对模型列表，未测试生成。" : "离线保存，尚未验证。"));
        return saved;
    }

    private Map<String, String> readSelection(String provider) {
        var selection = store.readScopedAiConfig(provider);
        selection.put("PROVIDER", store.getActiveAiProvider());
        selection.put("ADDRESS_TIME", selection.get("BASE_URL").isEmpty() ? ""
                : store.getConfigUpdatedAt(AiProviderCatalog.keyPrefix(provider) + "BASE_URL"));
        return selection;
    }

    private static boolean isOfficialDeepSeek(String baseUrl) {
        try {
            URI base = URI.create(baseUrl);
            return "https".equalsIgnoreCase(base.getScheme()) && "api.deepseek.com".equalsIgnoreCase(base.getHost())
                    && base.getUserInfo() == null && base.getQuery() == null && base.getFragment() == null
                    && (base.getPort() == -1 || base.getPort() == 443)
                    && List.of("", "/v1", "/chat/completions", "/v1/chat/completions")
                    .contains(base.getRawPath().replaceAll("/+$", ""));
        } catch (IllegalArgumentException e) {
            return false; // 旧地址格式无效时仍可进入设置修复。
        }
    }

    URI modelsEndpoint(String baseUrl) {
        if (isOfficialDeepSeek(baseUrl)) return URI.create("https://api.deepseek.com/models");
        String chat = ai.buildChatCompletionsEndpoint(baseUrl.replaceFirst("/responses/*$", ""));
        return URI.create(chat.substring(0, chat.length() - "chat/completions".length()) + "models");
    }

    private static boolean flag(String value) {
        return switch (trim(value).toLowerCase(java.util.Locale.ROOT)) {
            case "", "0", "false" -> false;
            case "1", "true" -> true;
            default -> throw invalid("启用或验证选项无效。");
        };
    }

    private static String trim(String value) { return value == null ? "" : value.strip(); }
}
