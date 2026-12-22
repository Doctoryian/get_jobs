package com.getjobs.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.getjobs.application.controller.JevReviewController;
import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class JevReviewTest {
    private static final String ROOT = "/api/match/jev";
    private static final String GOAL = "擅长 SQL、报表和数据建模，寻找直招数据分析岗";
    private final ObjectMapper json = new ObjectMapper();
    private final ResumeMatchService pool = mock(ResumeMatchService.class);
    private final AppConfigStore settings = mock(AppConfigStore.class);
    private final JobMatchCandidateEntity job = new JobMatchCandidateEntity();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<JsonNode> received = new AtomicReference<>();
    private HttpServer server;
    private MockMvc api;
    private URI endpoint;
    private volatile int code = 200;
    private volatile String reply;

    @BeforeEach void setup() throws Exception {
        job.setId(9L);
        job.setScore(62);
        job.setDecision("SKIP_AI");
        job.setJobName("数据分析师");
        job.setCompanyName("不应外发的公司名");
        job.setResumeLabel("不应外发的简历名");
        job.setGreetingDraft("不应外发的个人信息");
        job.setJobUrl("https://example.invalid/private");
        job.setJdSummary("使用 SQL 开发报表，三年经验。\n联系人：测试人员\n联系 13800000000 hr@example.invalid https://example.invalid/a\n微信: demo_id");
        when(pool.findCandidateById(9L)).thenReturn(job);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/systemone");
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                if (!"GET".equals(exchange.getRequestMethod()) || exchange.getRequestURI().getQuery() != null
                        || exchange.getRequestBody().read() != -1
                        || !"Bearer synthetic-fixture".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                if (code == 307) exchange.getResponseHeaders().add("Location", "/never");
                byte[] bytes = reply.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(code, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.createContext("/", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                if (!"POST".equals(exchange.getRequestMethod()) || !"/v1/systemone".equals(exchange.getRequestURI().getPath())
                        || !"Bearer synthetic-fixture".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                received.set(json.readTree(exchange.getRequestBody()));
                if (code == 307) exchange.getResponseHeaders().add("Location", "/should-never-be-followed");
                byte[] bytes = reply.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(code, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        api = client("synthetic-fixture");
        reply = response("strong", 0.9);
    }

    private MockMvc client(String credential) {
        return MockMvcBuilders.standaloneSetup(new JevReviewController(
                new JevReviewService(pool, json, endpoint, credential, settings))).build();
    }

    @AfterEach void close() { server.stop(0); }

    @Test void missingOrInvalidEnvironmentCannotEnableAndFailureCannotLookSuccessful() throws Exception {
        var missing = client(null);
        missing.perform(get(ROOT + "/settings")).andExpect(status().isOk())
                .andExpect(jsonPath("$.credentialConfigured").value(false))
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.available").value(false));
        for (var app : new MockMvc[]{missing, client("Bearer synthetic-fixture")}) {
            app.perform(put(ROOT + "/settings").contentType("application/json").content("{\"enabled\":true}"))
                    .andExpect(status().isBadRequest());
        }
        api.perform(put(ROOT + "/settings").contentType("application/json")
                .content("{\"enabled\":true,\"apiKey\":\"should-not-be-stored\"}")).andExpect(status().isBadRequest());
        verify(settings, never()).updateConfig(anyString(), anyString());
        api.perform(put(ROOT + "/settings").contentType("application/json").content("{\"enabled\":false}"))
                .andExpect(status().isInternalServerError());
        when(settings.updateConfig("JEV_REVIEW_ENABLED", "true")).thenReturn(true);
        when(settings.getConfigValue("JEV_REVIEW_ENABLED")).thenReturn("true");
        api.perform(put(ROOT + "/settings").contentType("application/json").content("{\"enabled\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available").value(true));
        assertEquals(0, calls.get());
        verifyNoInteractions(pool);
    }

    @Test void disablingJevBlocksAnAlreadyPreviewedReviewAndOnlyWritesAPreference() throws Exception {
        var state = preview();
        when(settings.updateConfig("JEV_REVIEW_ENABLED", "false")).thenReturn(true);
        api.perform(put(ROOT + "/settings").contentType("application/json").content("{\"enabled\":false}"))
                .andExpect(status().isOk());
        verify(settings).updateConfig("JEV_REVIEW_ENABLED", "false");
        when(settings.getConfigValue("JEV_REVIEW_ENABLED")).thenReturn("false");
        api.perform(get(ROOT + "/status")).andExpect(jsonPath("$.available").value(false));
        api.perform(post(ROOT + "/test")).andExpect(status().isBadRequest());
        review(api, state, true).andExpect(status().isBadRequest());
        assertEquals(0, calls.get());
    }

    @Test void manualVerificationOnlyChecksTypeSafeCatalogAndNeverExposesTheEnvironment() throws Exception {
        var state = api.perform(get(ROOT + "/settings")).andExpect(status().isOk())
                .andExpect(jsonPath("$.credentialConfigured").value(true)).andReturn();
        assertFalse(state.getResponse().getContentAsString().contains("synthetic-fixture"));
        assertEquals(0, calls.get());
        reply = "{\"models\":[{\"name\":\"jev-latest\"}]}";
        api.perform(post(ROOT + "/test")).andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true));
        assertEquals(1, calls.get());
        reply = "{\"models\":[{\"name\":\"unrelated\"}]}";
        api.perform(post(ROOT + "/test")).andExpect(status().isBadGateway());
        for (int statusCode : new int[]{307, 401, 429}) {
            code = statusCode;
            reply = "synthetic-fixture";
            var error = api.perform(post(ROOT + "/test")).andExpect(status().isBadGateway()).andReturn();
            assertFalse(error.getResponse().getContentAsString().contains(reply));
        }
        client(" ").perform(post(ROOT + "/test")).andExpect(status().isBadRequest());
        assertEquals(5, calls.get());
        verifyNoInteractions(pool);
    }

    private String response(String choice, double confidence) throws Exception {
        return json.writeValueAsString(Map.of("answers", Map.of(
                "duties", Map.of("choice", choice, "confidence", confidence),
                "skills", Map.of("choice", "partial", "confidence", 0.8),
                "employment", Map.of("choice", "risk", "confidence", 0.95),
                "clarity", Map.of("choice", "clear", "confidence", 0.75))));
    }

    private JsonNode preview() throws Exception {
        String content = api.perform(post(ROOT + "/preview").contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("candidateId", 9, "criteria", GOAL))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(0, calls.get());
        return json.readTree(content).path("preview");
    }

    private org.springframework.test.web.servlet.ResultActions review(MockMvc mvc, JsonNode preview, boolean confirm) throws Exception {
        return mvc.perform(post(ROOT + "/review").contentType("application/json").content(json.writeValueAsBytes(Map.of(
                "candidateId", 9, "criteria", GOAL, "preview", preview, "confirmed", confirm))));
    }

    @Test void focusIsVisibleBeforeReviewAndChangingItInvalidatesConsent() throws Exception {
        String focus = "核对方向：工作经历。仅作提醒。";
        when(pool.deliveryAdvice(job)).thenReturn(focus);
        var state = preview();
        assertEquals(GOAL + "\n" + focus, state.path("criteria").asText());
        when(pool.deliveryAdvice(job)).thenReturn(null);
        review(api, state, true).andExpect(status().isConflict());
        assertEquals(0, calls.get());
        when(pool.deliveryAdvice(job)).thenReturn(focus);
        review(api, state, true).andExpect(status().isOk());
        assertEquals(1, calls.get());
        assertEquals(state, received.get().path("state"));
        assertFalse(received.get().toString().contains("不应外发"));
        assertEquals(62, job.getScore());
    }

    @Test void explicitReviewUsesOnlyTheConfirmedPreviewAndNeverChangesOriginal() throws Exception {
        api.perform(get(ROOT + "/status")).andExpect(jsonPath("$.available").value(true));
        JsonNode state = preview();
        assertEquals(3, state.size());
        assertEquals(GOAL, state.path("criteria").asText());
        assertTrue(state.path("jd").asText().contains("开发报表"));
        review(api, state, true).andExpect(status().isOk()).andExpect(jsonPath("$.score").value(80))
                .andExpect(jsonPath("$.difference").value(18)).andExpect(jsonPath("$.verify").value(true))
                .andExpect(jsonPath("$.answers.employment.choice").value("risk"));
        var body = received.get();
        assertEquals(1, calls.get());
        assertEquals(state, body.get("state"));
        assertEquals("jev-latest", body.path("model").asText());
        assertEquals(4, body.path("questions").size());
        assertEquals("choice", body.at("/questions/skills/type").asText());
        for (String forbidden : new String[]{"不应外发", "13800000000", "example.invalid", "demo_id", "测试人员", "synthetic-fixture"}) {
            assertFalse(body.toString().contains(forbidden));
        }
        assertEquals(62, job.getScore());
        assertEquals("SKIP_AI", job.getDecision());
        verify(pool, times(2)).findCandidateById(9L);
        verify(pool, times(2)).deliveryAdvice(job);
        verifyNoMoreInteractions(pool);
    }

    @Test void noCredentialNoConsentOrStalePreviewCannotSend() throws Exception {
        var state = preview();
        var unavailable = client(" ");
        unavailable.perform(get(ROOT + "/status")).andExpect(jsonPath("$.available").value(false));
        review(unavailable, state, true).andExpect(status().isBadRequest());
        review(api, state, false).andExpect(status().isBadRequest());
        job.setJdSummary("已变更的岗位说明");
        review(api, state, true).andExpect(status().isConflict());
        job.setDecision("SKIP_CLOSED");
        review(api, state, true).andExpect(status().isBadRequest());
        assertEquals(0, calls.get());
    }

    @Test void uncertaintyIsNotTurnedIntoAConfidentScore() throws Exception {
        var state = preview();
        for (var uncertain : new String[]{response("unknown", 0.96), response("strong", 0.4),
                response("strong", 0.9).replace("clear", "vague")}) {
            reply = uncertain;
            review(api, state, true).andExpect(status().isOk()).andExpect(jsonPath("$.score").doesNotExist())
                    .andExpect(jsonPath("$.difference").doesNotExist()).andExpect(jsonPath("$.verify").value(true));
        }
    }

    @Test void filteredOrMissingScoresAreNeverUsedAsAPersonalBaseline() throws Exception {
        job.setDecision("NO_AI");
        job.setScore(0);
        reply = response("weak", 0.95).replace("risk", "direct");
        review(api, preview(), true).andExpect(jsonPath("$.score").value(20))
                .andExpect(jsonPath("$.difference").doesNotExist());
        assertEquals("NO_AI", job.getDecision());
    }

    @Test void hardRulesAreLocalOnlyAndAreRecheckedAtSubmit() throws Exception {
        var state = preview();
        for (String blocked : new String[]{"SKIP_BLACKLIST", "SKIP_SALARY", "SKIP_DUPLICATE", "SKIP_OUTSOURCING"}) {
            job.setDecision(blocked);
            review(api, state, true).andExpect(status().isBadRequest());
            assertEquals(blocked, job.getDecision());
        }
        job.setDecision("MATCH");
        job.setBossFacts(new JobMatchCandidateEntity.BossFacts(null, null, null, false, "本机拦截", null));
        review(api, state, true).andExpect(status().isBadRequest());
        assertEquals(0, calls.get());
    }

    @Test void conflictOverridesSmallDifferenceAndClearAgreementNeedsNoWarning() throws Exception {
        job.setScore(60);
        job.setDecision("MATCH");
        var state = preview();
        reply = response("strong", 0.9).replace("risk", "direct").replace("partial", "weak");
        review(api, state, true).andExpect(jsonPath("$.difference").value(0))
                .andExpect(jsonPath("$.verify").value(true));
        reply = response("strong", 0.9).replace("risk", "direct");
        job.setScore(66);
        review(api, state, true).andExpect(jsonPath("$.difference").value(14))
                .andExpect(jsonPath("$.verify").value(false));
        job.setScore(65);
        review(api, state, true).andExpect(jsonPath("$.difference").value(15))
                .andExpect(jsonPath("$.verify").value(true));
    }

    @Test void preserveSkillNamesButExcludeContactLines() throws Exception {
        job.setJobName("微信小程序开发");
        job.setJdSummary("负责微信公众号与小程序开发\n微信号：example_contact\n技能要求：Java");
        var state = preview();
        assertEquals("微信小程序开发", state.get("title").asText());
        assertTrue(state.get("jd").asText().contains("微信公众号"));
        assertFalse(state.get("jd").asText().contains("example_contact"));
    }

    @Test void invalidOrPrivateCriteriaAndMissingDetailsAreRejectedLocally() throws Exception {
        for (String value : new String[]{"   ", "邮箱 hr@example.invalid", "a".repeat(401), "测试 13800000000"}) {
            api.perform(post(ROOT + "/preview").contentType("application/json")
                    .content(json.writeValueAsBytes(Map.of("candidateId", 9, "criteria", value))))
                    .andExpect(status().isBadRequest());
        }
        job.setJdSummary("");
        api.perform(post(ROOT + "/preview").contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("candidateId", 9, "criteria", GOAL))))
                .andExpect(status().isBadRequest());
        assertEquals(0, calls.get());
    }

    @Test void normalPhoneAndMobileJobTermsAreNotContactInformation() throws Exception {
        job.setJobName("手机端开发");
        job.setJdSummary("负责手机端开发，要求 Kotlin。\n设计电话客服系统。\n手机：13800000000\n电话: 020-12345678");
        var state = preview();
        assertEquals("手机端开发", state.path("title").asText());
        assertTrue(state.get("jd").asText().contains("要求 Kotlin"));
        assertTrue(state.get("jd").asText().contains("电话客服系统"));
        assertFalse(state.get("jd").asText().contains("13800000000"));
        assertFalse(state.get("jd").asText().contains("12345678"));
        api.perform(post(ROOT + "/preview").contentType("application/json")
                .content(json.writeValueAsBytes(Map.of("candidateId", 9, "criteria", "希望做手机端开发，熟悉电话客服系统"))))
                .andExpect(status().isOk());
        assertEquals(0, calls.get());
    }

    @Test void badResponsesDoNotLeakRemoteTextOrRetry() throws Exception {
        var state = preview();
        for (int statusCode : new int[]{307, 401, 429, 200, 200, 200}) {
            code = statusCode;
            reply = switch (calls.get()) {
                case 4 -> response("fabricated", 0.9);
                case 5 -> response("strong", 1.5);
                default -> "private-provider-message";
            };
            String error = review(api, state, true).andExpect(status().isBadGateway())
                    .andReturn().getResponse().getContentAsString();
            assertFalse(error.contains("private-provider-message"));
            assertFalse(error.contains("synthetic-fixture"));
        }
        assertEquals(6, calls.get());
        assertEquals(62, job.getScore());
    }
}
