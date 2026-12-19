package com.getjobs.application.service;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 通用键值配置存储抽象：在完整模式由 {@link ConfigService}（MyBatis `config` 表）实现，
 * 在 Windows 桌面独立版由 {@code DesktopConfigRepository}（`workspace.db`）实现。
 */
public interface AppConfigStore {

    String getConfigValue(String configKey);

    boolean updateConfig(String configKey, String configValue);

    /** 本机写入时间，未记录时不推断。 */
    default String getConfigUpdatedAt(String key) { return ""; }

    default void writeConfig(String key, String value) {
        if (!updateConfig(key, value)) throw new IllegalStateException("配置未写入");
    }

    default String requireConfigValue(String configKey) {
        String value = getConfigValue(configKey);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("缺少必要配置: " + configKey);
        }
        return value;
    }

    /** 当前启用的 AI 供应商 key，未配置时返回空串（表示走旧的三键）。 */
    default String getActiveAiProvider() {
        String value = getConfigValue("AI_PROVIDER");
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    /** 读取某个供应商专属的三个键，缺项以空串返回，不做任何回落。 */
    default Map<String, String> readScopedAiConfig(String provider) {
        Map<String, String> result = new HashMap<>();
        String prefix = AiProviderCatalog.keyPrefix(provider);
        for (String suffix : new String[]{"BASE_URL", "API_KEY", "MODEL"}) {
            String value = getConfigValue(prefix + suffix);
            result.put(suffix, value == null ? "" : value.trim());
        }
        return result;
    }

    /** 获取 AI 调用所需的基础配置（BASE_URL, API_KEY, MODEL, PROVIDER）。 */
    default Map<String, String> getAiConfigs() {
        String provider = getActiveAiProvider();
        if (!provider.isEmpty()) {
            if (!AiProviderCatalog.isKnown(provider)) throw new IllegalStateException("未知的 AI 服务商，请重新选择");
            Map<String, String> scoped = readScopedAiConfig(provider);
            if (!scoped.get("BASE_URL").isEmpty()
                    && !scoped.get("API_KEY").isEmpty()
                    && !scoped.get("MODEL").isEmpty()) {
                scoped.put("PROVIDER", provider);
                return scoped;
            }
            throw new IllegalStateException("已选 AI 服务商配置不完整，不使用旧配置代替");
        }
        Map<String, String> result = new HashMap<>();
        result.put("BASE_URL", requireConfigValue("BASE_URL"));
        result.put("API_KEY", requireConfigValue("API_KEY"));
        result.put("MODEL", requireConfigValue("MODEL"));
        result.put("PROVIDER", "legacy");
        return result;
    }
}
