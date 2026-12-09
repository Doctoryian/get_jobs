package com.getjobs.application.service;

import com.sun.net.httpserver.HttpServer;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class NotificationClawbotRecoveryTest {

    private static AppConfigStore mapStore(Map<String, String> data) {
        return new AppConfigStore() {
            @Override
            public String getConfigValue(String key) {
                return data.get(key);
            }

            @Override
            public boolean updateConfig(String key, String value) {
                data.put(key, value);
                return true;
            }

            @Override
            public Map<String, String> getAiConfigs() {
                return Map.of();
            }

            @Override
            public String getActiveAiProvider() {
                return "deepseek";
            }

            @Override
            public Map<String, String> readScopedAiConfig(String providerKey) {
                return Map.of();
            }
        };
    }

    @Test
    void refreshesStaleClawbotContextTokenAndRetriesSuccessfullyOnRetMinusTwo() throws Exception {
        AtomicInteger sendCalls = new AtomicInteger(0);
        AtomicInteger syncCalls = new AtomicInteger(0);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/ilink/bot/sendmessage", exchange -> {
                sendCalls.incrementAndGet();
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                JSONObject json = new JSONObject(body);
                String token = json.getJSONObject("msg").optString("context_token", "");
                String resp = "fresh-ctx-999".equals(token)
                        ? "{\"ret\":0}"
                        : "{\"ret\":-2,\"errmsg\":\"prepare failed\"}";
                byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            server.createContext("/ilink/bot/getupdates", exchange -> {
                syncCalls.incrementAndGet();
                String resp = """
                        {
                          "ret": 0,
                          "get_updates_buf": "cursor-2",
                          "msgs": [
                            {
                              "message_type": 1,
                              "from_user_id": "owner_wx_id",
                              "context_token": "fresh-ctx-999"
                            }
                          ]
                        }
                        """;
                byte[] bytes = resp.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            server.start();

            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            Map<String, String> cfg = new ConcurrentHashMap<>();
            cfg.put(NotificationService.KEY_CLAWBOT_ENABLED, "true");
            cfg.put(NotificationService.KEY_CLAWBOT_MODE, "ilink");
            cfg.put(NotificationService.KEY_CLAWBOT_BASE_URL, baseUrl);
            cfg.put(NotificationService.KEY_CLAWBOT_TOKEN, "bot-token-test");
            cfg.put(NotificationService.KEY_CLAWBOT_TO_USER_ID, "owner_wx_id");
            cfg.put(NotificationService.KEY_CLAWBOT_CONTEXT_TOKEN, "stale-ctx-001");

            NotificationService svc = new NotificationService(mapStore(cfg), null);
            NotificationService.DeliveryResult res;
            try {
                res = svc.sendWithDetail(NotificationService.CHANNEL_CLAWBOT, "测试通知");
            } finally {
                svc.closeHttpClient();
            }

            assertTrue(res.ok(), res.message());
            assertEquals(1, syncCalls.get());
            assertEquals(2, sendCalls.get());
            assertEquals("fresh-ctx-999", cfg.get(NotificationService.KEY_CLAWBOT_CONTEXT_TOKEN));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void evictsExpiredContextTokenWhenNoNewInboundWechatSessionExists() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/ilink/bot/sendmessage", exchange -> {
                byte[] bytes = "{\"ret\":-2,\"errmsg\":\"prepare failed\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            server.createContext("/ilink/bot/getupdates", exchange -> {
                byte[] bytes = "{\"ret\":0,\"msgs\":[]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            server.start();

            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            Map<String, String> cfg = new ConcurrentHashMap<>();
            cfg.put(NotificationService.KEY_CLAWBOT_ENABLED, "true");
            cfg.put(NotificationService.KEY_CLAWBOT_MODE, "ilink");
            cfg.put(NotificationService.KEY_CLAWBOT_BASE_URL, baseUrl);
            cfg.put(NotificationService.KEY_CLAWBOT_TOKEN, "bot-token-test");
            cfg.put(NotificationService.KEY_CLAWBOT_TO_USER_ID, "owner_wx_id");
            cfg.put(NotificationService.KEY_CLAWBOT_CONTEXT_TOKEN, "expired-ctx-old");

            NotificationService svc = new NotificationService(mapStore(cfg), null);
            NotificationService.DeliveryResult res;
            try {
                res = svc.sendWithDetail(NotificationService.CHANNEL_CLAWBOT, "测试通知");
            } finally {
                svc.closeHttpClient();
            }

            assertFalse(res.ok());
            assertEquals("", cfg.get(NotificationService.KEY_CLAWBOT_CONTEXT_TOKEN), "expired context_token should be cleared");
            assertTrue(res.message().contains("状态"));
            assertTrue(svc.isClawbotBackoffActive(), "ret=-2 with expired context should activate 10m backoff");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void backgroundBroadcastHonorsClawbotBackoffAfterRetMinusTwo() throws Exception {
        AtomicInteger sendCalls = new AtomicInteger(0);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/ilink/bot/sendmessage", exchange -> {
                sendCalls.incrementAndGet();
                byte[] bytes = "{\"ret\":-2,\"errmsg\":\"prepare failed\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            server.createContext("/ilink/bot/getupdates", exchange -> {
                byte[] bytes = "{\"ret\":0,\"msgs\":[]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            server.start();

            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            Map<String, String> cfg = new ConcurrentHashMap<>();
            cfg.put(NotificationService.KEY_CLAWBOT_ENABLED, "true");
            cfg.put(NotificationService.KEY_CLAWBOT_MODE, "ilink");
            cfg.put(NotificationService.KEY_CLAWBOT_BASE_URL, baseUrl);
            cfg.put(NotificationService.KEY_CLAWBOT_TOKEN, "bot-token-test");
            cfg.put(NotificationService.KEY_CLAWBOT_TO_USER_ID, "owner_wx_id");
            cfg.put(NotificationService.KEY_CLAWBOT_CONTEXT_TOKEN, "expired-ctx-old");

            NotificationService svc = new NotificationService(mapStore(cfg), null);
            try {
                // 第 1 次触发退避
                svc.broadcastWithDetailInternal("进度 1", true);
                int afterFirst = sendCalls.get();
                assertTrue(afterFirst >= 1);
                assertTrue(svc.isClawbotBackoffActive());

                // 紧接 3 次后台进度推送均应直接跳过，不再撞 iLink 接口
                svc.broadcastWithDetailInternal("进度 2", true);
                svc.broadcastWithDetailInternal("进度 3", true);
                svc.broadcastWithDetailInternal("进度 4", true);
                assertEquals(afterFirst, sendCalls.get(), "backoff must suppress repeated ret=-2 spam during run");
            } finally {
                svc.closeHttpClient();
            }
        } finally {
            server.stop(0);
        }
    }
}
