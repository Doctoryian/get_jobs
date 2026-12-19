package com.getjobs.application.service;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AiSettingsTest {
    private final Map<String, String> values = new HashMap<>();
    private final AppConfigStore store = new AppConfigStore() {
        public String getConfigValue(String key) { return values.get(key); }
        public boolean updateConfig(String key, String value) { values.put(key, value); return true; }
    };

    @Test void onlyUnselectedLegacyInstallationsUseLegacyCredentials() {
        values.putAll(Map.of("BASE_URL", "https://192.0.2.1/v1", "API_KEY", "demo", "MODEL", "legacy-model"));
        assertEquals("legacy", store.getAiConfigs().get("PROVIDER"));
        values.put("AI_PROVIDER", "deepseek");
        assertThrows(IllegalStateException.class, store::getAiConfigs);
        values.put("AI_PROVIDER", "unknown");
        assertThrows(IllegalStateException.class, store::getAiConfigs);
    }

    @Test void newDefaultDoesNotRewriteStoredModel() {
        assertEquals("deepseek-flash", AiProviderCatalog.byKey("deepseek").model());
        values.putAll(Map.of("AI_PROVIDER", "deepseek", "AI_DEEPSEEK_BASE_URL", "https://192.0.2.1/v1",
                "AI_DEEPSEEK_API_KEY", "demo", "AI_DEEPSEEK_MODEL", "older-model"));
        assertEquals("older-model", store.getAiConfigs().get("MODEL"));
    }

    @Test void modelLookupUsesTheChosenDestinationAndNeverTheGenerationRoute() {
        var ai = new AiService(store, null);
        try {
            var settings = new AiProviderSettings(store, null, ai);
            for (String suffix : new String[]{"", "/", "/v1", "/v1/", "/v1/chat/completions"}) {
                assertEquals(URI.create("https://api.deepseek.com/models"),
                        settings.modelsEndpoint("https://api.deepseek.com" + suffix));
            }
            for (String host : new String[]{"api.deepseek.com.example.invalid", "api.deepseek.com:8443"}) {
                assertEquals(URI.create("https://" + host + "/v1/models"),
                        settings.modelsEndpoint("https://" + host + "/v1"));
            }
            assertEquals(URI.create("http://127.0.0.1:8181/v1/models"),
                    settings.modelsEndpoint("http://127.0.0.1:8181/v1/responses"));
            assertEquals(URI.create("https://example.invalid/v1beta/openai/models"),
                    settings.modelsEndpoint("https://example.invalid/v1beta/openai"));
        } finally {
            ai.closeHttpClient();
        }
    }

    @Test void offlineValidationRejectsUnsafeLiteralsAndMalformedCredentials() {
        assertTrue(AiService.canStoreBaseUrl("https://offline.example.invalid/v1"));
        for (String url : new String[]{"https://169.254.169.254/v1", "https://[::]/", "https://0.0.0.0",
                "http://192.0.2.1/v1", "http://127.0.0.1:0/v1", "https://host:65536", "http://user@localhost/"}) {
            assertFalse(AiService.canStoreBaseUrl(url));
        }
        for (String bad : new String[]{"", "****masked", "Bearer example", "fixture\nvalue", "fixture value"}) {
            assertFalse(AiService.isValidCredential(bad));
        }
    }

    @Test void endpointsDoNotAcceptEmbeddedCredentialsOrUnencryptedRemoteTransport() {
        for (String bad : new String[]{"http://192.0.2.3/v1", "https://192.0.2.1/v1?api_key=demo",
                "https://user@192.0.2.1", "https://192.0.2.1/v1#fragment"}) {
            assertFalse(AiService.isSafeBaseUrl(bad));
            assertThrows(IllegalArgumentException.class, () -> CompanyDossierService.validateExternalHttpsUri(bad));
        }
        assertTrue(AiService.isSafeBaseUrl("http://127.0.0.1:1234/v1"));
    }
}
