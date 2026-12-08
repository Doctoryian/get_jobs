package com.getjobs.application.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.getjobs.application.service.CookieService;
import com.getjobs.worker.dto.JobProgressMessage;
import com.getjobs.worker.manager.PlaywrightManager;
import com.getjobs.worker.service.BossJobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.catalina.connector.ClientAbortException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Boss 平台控制器（单平台合并版）：进度 SSE 与任务接口
 */
@Slf4j
@RestController
@RequestMapping("/api/boss")
@RequiredArgsConstructor
public class BossController {
    private static final ObjectMapper objectMapper = new ObjectMapper();

    private final BossJobService bossJobService;
    private final PlaywrightManager playwrightManager;
    private final CookieService cookieService;
    private final com.getjobs.application.service.ResumeMatchService resumeMatchService;

    private final List<SseEmitter> bossProgressEmitters = new CopyOnWriteArrayList<>();

    /** SSE - Boss投递任务进度推送 */
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamBossProgress() {
        SseEmitter emitter = new SseEmitter();
        bossProgressEmitters.add(emitter);

        emitter.onCompletion(() -> {
            log.info("Boss进度SSE连接已完成");
            bossProgressEmitters.remove(emitter);
        });
        emitter.onTimeout(() -> {
            log.info("Boss进度SSE连接超时");
            bossProgressEmitters.remove(emitter);
        });
        emitter.onError(e -> {
            log.error("Boss进度SSE连接错误", e);
            bossProgressEmitters.remove(emitter);
        });

        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().name("connected").data(Map.of("message", "已连接到Boss投递进度推送")));
            }
        } catch (IOException e) {
            bossProgressEmitters.remove(emitter);
            try { emitter.completeWithError(e); } catch (Exception ignored) {}
            log.debug("发送SSE连接消息失败: {}", e.getMessage());
        }
        return emitter;
    }

    /** POST - 启动Boss投递任务 */
    @PostMapping("/execute")
    public ResponseEntity<Map<String, Object>> executeBoss() {
        if (!playwrightManager.isLoggedIn("boss")) {
            return ResponseEntity.badRequest().body(Map.of(
                    "status", "not_logged_in",
                    "message", "请先登录Boss直聘"
            ));
        }
        if (bossJobService.isRunning()) {
            return ResponseEntity.ok(Map.of(
                    "status", "already_running",
                    "message", "Boss投递任务已在运行中"
            ));
        }

        CompletableFuture.runAsync(() -> bossJobService.executeDelivery(this::sendBossProgress));

        return ResponseEntity.ok(Map.of(
                "status", "started",
                "message", "Boss投递任务已启动"
        ));
    }

    /** POST - 启动Boss投递任务（前端使用的接口）*/
    @PostMapping("/start")
    public ResponseEntity<Map<String, Object>> startBoss() {
        Map<String, Object> response = new HashMap<>();
        try {
            if (!playwrightManager.isLoggedIn("boss")) {
                response.put("success", false);
                response.put("message", "请先登录Boss直聘");
                response.put("status", "not_logged_in");
                return ResponseEntity.badRequest().body(response);
            }
            if (bossJobService.isRunning()) {
                long seconds = bossJobService.runningForMillis() / 1000;
                response.put("success", false);
                response.put("message", String.format(
                        "Boss任务已在运行中（已运行 %d 分 %d 秒）。如果长时间没有进展，先点\"停止投递\"再重新开始",
                        seconds / 60, seconds % 60));
                response.put("status", "running");
                response.put("runningSeconds", seconds);
                return ResponseEntity.badRequest().body(response);
            }
            CompletableFuture.runAsync(() -> bossJobService.executeDelivery(pm -> {
                sendBossProgress(pm);
                log.info("[{}] {}", pm.getPlatform(), pm.getMessage());
            }));
            response.put("success", true);
            response.put("message", "Boss任务启动成功");
            response.put("status", "started");
            log.info("通过API启动Boss任务成功");
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("启动Boss任务失败 ({})", e.getClass().getSimpleName());
            response.put("success", false);
            response.put("message", "启动Boss任务失败，请检查登录与配置后重试");
            return ResponseEntity.internalServerError().body(response);
        }
    }

    /** POST - 先抓 JD 并 AI 打分预览（只评分不发送打招呼） */
    @PostMapping("/scan")
    public ResponseEntity<Map<String, Object>> scanBossCandidates(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> response = new HashMap<>();
        try {
            if (!playwrightManager.isLoggedIn("boss")) {
                response.put("success", false);
                response.put("message", "请先登录Boss直聘");
                response.put("status", "not_logged_in");
                return ResponseEntity.badRequest().body(response);
            }
            if (bossJobService.isRunning()) {
                response.put("success", false);
                response.put("message", "Boss任务已在运行中，请先等待或停止后再抓取");
                response.put("status", "running");
                return ResponseEntity.badRequest().body(response);
            }
            int maxPerKeyword = 20;
            if (body != null && body.get("maxPerKeyword") instanceof Number n) {
                maxPerKeyword = Math.max(5, Math.min(80, n.intValue()));
            }
            final int limit = maxPerKeyword;
            CompletableFuture.runAsync(() -> bossJobService.executeDeliveryWithOptions(true, null, limit, pm -> {
                sendBossProgress(pm);
                log.info("[{}] {}", pm.getPlatform(), pm.getMessage());
            }));
            response.put("success", true);
            response.put("message", "已开始抓取并 AI 打分（仅预览，不会发送打招呼）");
            response.put("status", "started");
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("启动Boss抓岗打分失败 ({})", e.getClass().getSimpleName());
            response.put("success", false);
            response.put("message", "启动抓岗打分失败，请检查登录与配置后重试");
            return ResponseEntity.internalServerError().body(response);
        }
    }

    /** POST - 精准投递在候选列表中人工勾选的高分 Boss 岗位 */
    @PostMapping("/deliver-selected")
    public ResponseEntity<Map<String, Object>> deliverSelectedBoss(@RequestBody Map<String, Object> body) {
        Map<String, Object> response = new HashMap<>();
        try {
            if (!playwrightManager.isLoggedIn("boss")) {
                response.put("success", false);
                response.put("message", "请先登录Boss直聘");
                response.put("status", "not_logged_in");
                return ResponseEntity.badRequest().body(response);
            }
            if (bossJobService.isRunning()) {
                response.put("success", false);
                response.put("message", "Boss任务已在运行中，请稍候");
                response.put("status", "running");
                return ResponseEntity.badRequest().body(response);
            }
            List<Long> ids = body.get("candidateIds") instanceof List<?> raw
                    ? raw.stream().filter(o -> o instanceof Number || (o instanceof String s && s.matches("\\d+")))
                        .map(o -> o instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(o)))
                        .toList()
                    : List.of();
            if (ids.isEmpty()) {
                response.put("success", false);
                response.put("message", "请至少勾选一个待投递的候选岗位");
                return ResponseEntity.badRequest().body(response);
            }
            var candidates = resumeMatchService.findCandidatesByIds(ids).stream()
                    .filter(c -> "boss".equalsIgnoreCase(c.getPlatform()) && (c.getDelivered() == null || c.getDelivered() == 0))
                    .toList();
            if (candidates.isEmpty()) {
                response.put("success", false);
                response.put("message", "勾选的岗位已投递或无可投链接");
                return ResponseEntity.badRequest().body(response);
            }
            CompletableFuture.runAsync(() -> bossJobService.executeSelectedDelivery(candidates, pm -> {
                sendBossProgress(pm);
                log.info("[{}] {}", pm.getPlatform(), pm.getMessage());
            }));
            response.put("success", true);
            response.put("message", "已开始精准投递选中的 " + candidates.size() + " 个岗位");
            response.put("count", candidates.size());
            response.put("status", "started");
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("精准投递Boss岗位失败 ({})", e.getClass().getSimpleName());
            response.put("success", false);
            response.put("message", "精准投递启动失败");
            return ResponseEntity.internalServerError().body(response);
        }
    }

    /** POST - 停止Boss投递任务 */
    @PostMapping("/stop")
    public ResponseEntity<Map<String, Object>> stopBoss() {
        Map<String, Object> response = new HashMap<>();
        try {
            if (!bossJobService.isRunning()) {
                response.put("success", false);
                response.put("message", "没有正在运行的Boss任务");
                return ResponseEntity.badRequest().body(response);
            }
            bossJobService.stopDelivery();
            response.put("success", true);
            response.put("message", "Boss任务停止请求已发送");
            log.info("通过API停止Boss任务");
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("停止Boss任务失败 ({})", e.getClass().getSimpleName());
            response.put("success", false);
            response.put("message", "停止Boss任务失败");
            return ResponseEntity.internalServerError().body(response);
        }
    }

    /** POST - 退出Boss登录 */
    @PostMapping("/logout")
    public ResponseEntity<Map<String, Object>> logoutBoss() {
        Map<String, Object> response = new HashMap<>();
        try {
            playwrightManager.setLoginStatus("boss", false);
            cookieService.clearCookieByPlatform("boss", "manual logout");
            try { 
                playwrightManager.clearBossCookies(); 
            } catch (Exception e) { 
                log.warn("清理Boss上下文Cookie异常: {}", e.getMessage()); 
            }
            response.put("success", true);
            response.put("message", "Boss已退出登录，数据库Cookie和上下文Cookie均已清理");
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("退出登录失败 ({})", e.getClass().getSimpleName());
            response.put("success", false);
            response.put("message", "退出登录失败");
            return ResponseEntity.internalServerError().body(response);
        }
    }

    /** GET - 获取Boss任务状态 */
    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> getBossStatus() {
        return ResponseEntity.ok(bossJobService.getStatus());
    }

    private void sendBossProgress(JobProgressMessage message) {
        List<SseEmitter> deadEmitters = new CopyOnWriteArrayList<>();
        String serialized;
        try {
            serialized = objectMapper.writeValueAsString(message);
        } catch (Exception e) {
            log.warn("序列化Boss进度消息失败: {}", e.getMessage());
            return;
        }
        for (SseEmitter emitter : bossProgressEmitters) {
            try {
                synchronized (emitter) {
                    emitter.send(SseEmitter.event().name("progress").data(serialized));
                }
            } catch (Exception e) {
                if (e instanceof AsyncRequestNotUsableException ||
                        e instanceof ClientAbortException ||
                        (e.getCause() instanceof ClientAbortException) ||
                        (e instanceof IOException && String.valueOf(e.getMessage()).contains("中止了一个已建立的连接"))) {
                    log.debug("Boss进度 SSE 客户端已断开，移除连接: {}", e.getMessage());
                } else {
                    log.warn("发送Boss进度消息失败: {}", e.getMessage());
                }
                try { emitter.complete(); } catch (Exception ignored) {}
                deadEmitters.add(emitter);
            }
        }
        bossProgressEmitters.removeAll(deadEmitters);
    }

    /** 心跳 - Boss进度 SSE */
    @Scheduled(fixedRate = 30000)
    public void heartbeatBossProgress() {
        if (bossProgressEmitters.isEmpty()) return;
        List<SseEmitter> deadEmitters = new CopyOnWriteArrayList<>();
        for (SseEmitter emitter : bossProgressEmitters) {
            try {
                synchronized (emitter) {
                    emitter.send(SseEmitter.event().name("ping").data("keep-alive"));
                }
            } catch (Exception e) {
                log.debug("Boss进度 SSE 心跳失败，移除连接: {}", e.getMessage());
                try { emitter.complete(); } catch (Exception ignored) {}
                deadEmitters.add(emitter);
            }
        }
        bossProgressEmitters.removeAll(deadEmitters);
    }
}
