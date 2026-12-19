package com.getjobs.application.service;

import java.util.List;
import java.util.Locale;

/**
 * AI 供应商预设目录。
 * <p>
 * 这里只放"默认值"，真正的 baseUrl/apiKey/model 仍落在 config 表里，
 * 键名规则：AI_{PROVIDER 大写}_BASE_URL / _API_KEY / _MODEL，当前启用项由 AI_PROVIDER 指定。
 * 这样新增供应商只需在 {@link #PRESETS} 里加一条，不需要改读取逻辑。
 */
public final class AiProviderCatalog {

    /** 单个供应商预设。baseUrl/model 只是建议值，用户可覆盖。 */
    public record Preset(String key, String label, String baseUrl, String model, String note) {}

    public static final List<Preset> PRESETS = List.of(
            new Preset("deepseek", "DeepSeek",
                    "https://api.deepseek.com/v1", "deepseek-flash",
                    "DeepSeek 官方接口兼容 OpenAI。旧配置不会自动更换模型。"),
            new Preset("openai", "OpenAI",
                    "https://api.openai.com/v1", "gpt-4o-mini",
                    "原生 OpenAI；如果需要用 reasoning 模型可改 gpt-5 系列"),
            new Preset("gemini", "Google Gemini",
                    "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.0-flash",
                    "走 Gemini 的 OpenAI 兼容端点，key 用 Google AI Studio 的 API Key"),
            new Preset("opencode", "OpenCode Zen",
                    "https://opencode.ai/zen/v1", "qwen3-coder",
                    "OpenCode Zen 车道（按量计费）；Go 车道需额外的 x-opencode-session 头，未适配"),
            new Preset("custom", "自定义 / 其他 OpenAI 兼容服务",
                    "", "",
                    "任何兼容 /chat/completions 的网关，例如 one-api、vLLM、Ollama")
    );

    private AiProviderCatalog() {}

    public static Preset byKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String normalized = key.trim().toLowerCase(Locale.ROOT);
        return PRESETS.stream().filter(p -> p.key().equals(normalized)).findFirst().orElse(null);
    }

    /** config 表里的键名前缀，例如 deepseek -> AI_DEEPSEEK_ */
    public static String keyPrefix(String providerKey) {
        return "AI_" + providerKey.trim().toUpperCase(Locale.ROOT) + "_";
    }

    public static boolean isKnown(String key) {
        return byKey(key) != null;
    }
}
