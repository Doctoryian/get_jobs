package com.getjobs.application.controller;

import com.getjobs.application.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;

/**
 * 通知配置与自测接口。
 * <p>
 * 管理页面通过 GET/PUT /api/notify/config 读写飞书群、飞书应用机器人、企业微信与微信 ClawBot 配置，
 * POST /api/notify/test 用于在真正跑投递之前确认机器人能收到消息。
 */
@Slf4j
@RestController
@RequestMapping("/api/notify")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;

    @GetMapping("/config")
    public ResponseEntity<Map<String, Object>> getConfig() {
        Map<String, Object> response = new HashMap<>();
        response.put("success", true);
        response.put("data", notificationService.snapshot());
        response.put("message", "获取通知配置成功");
        return ResponseEntity.ok(response);
    }

    @PutMapping("/config")
    public ResponseEntity<Map<String, Object>> updateConfig(@RequestBody Map<String, Object> body) {
        Map<String, Object> response = new HashMap<>();
        try {
            int saved = notificationService.save(body == null ? Map.of() : body);
            response.put("success", true);
            response.put("saved", saved);
            response.put("data", notificationService.snapshot());
            response.put("message", "通知配置已保存");
            return ResponseEntity.ok(response);
        } catch (IllegalArgumentException e) {
            response.put("success", false);
            response.put("message", e.getMessage());
            return ResponseEntity.badRequest().body(response);
        } catch (Exception e) {
            log.error("保存通知配置失败 ({})", e.getClass().getSimpleName());
            response.put("success", false);
            response.put("message", "保存通知配置失败");
            return ResponseEntity.internalServerError().body(response);
        }
    }

    /**
     * 发送一条测试消息。
     * <p>
     * body 可传 {"channel":"feishu"|"feishu_app"|"wechat"|"clawbot"|"all"} 指定单个渠道或全部已启用渠道。
     */
    @PostMapping("/test")
    public ResponseEntity<Map<String, Object>> test(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> response = new HashMap<>();
        try {
            String channel = body == null || body.get("channel") == null ? null : String.valueOf(body.get("channel"));
            String text = body == null || body.get("text") == null
                    ? "【Get Jobs 测试消息】" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                    + " 通知通道连通正常。"
                    : String.valueOf(body.get("text"));

            NotificationService.DeliveryResult result;
            if (channel == null || channel.isBlank() || "all".equalsIgnoreCase(channel)) {
                result = notificationService.broadcastWithDetail(text);
            } else {
                result = notificationService.sendWithDetail(channel.toLowerCase(), text);
            }

            response.put("success", result.ok());
            response.put("message", result.message());
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("发送测试通知失败 ({})", e.getClass().getSimpleName());
            response.put("success", false);
            response.put("message", "发送测试通知失败");
            return ResponseEntity.internalServerError().body(response);
        }
    }

    /** 获取微信 ClawBot iLink 登录二维码。 */
    @PostMapping("/clawbot/qrcode")
    public ResponseEntity<Map<String, Object>> startClawbotQr(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> response = new HashMap<>();
        String baseUrl = body == null || body.get("baseUrl") == null ? null : String.valueOf(body.get("baseUrl"));
        NotificationService.ClawbotQrStart start = notificationService.startClawbotQrLogin(baseUrl);
        response.put("success", start.ok());
        response.put("qrcode", start.qrcode());
        response.put("qrcodeImgContent", start.qrcodeImgContent());
        response.put("message", start.message());
        return ResponseEntity.ok(response);
    }

    /** 轮询微信 ClawBot 扫码状态；确认后后端直接落库凭证并仅返回脱敏后的配置快照。 */
    @GetMapping("/clawbot/qrcode-status")
    public ResponseEntity<Map<String, Object>> pollClawbotQrStatus(
            @RequestParam("qrcode") String qrcode,
            @RequestParam(value = "baseUrl", required = false) String baseUrl) {
        Map<String, Object> response = new HashMap<>();
        NotificationService.ClawbotQrStatus status = notificationService.pollClawbotQrStatus(qrcode, baseUrl);
        response.put("success", status.ok());
        response.put("status", status.status());
        response.put("saved", status.saved());
        response.put("message", status.message());
        if (status.saved()) {
            response.put("data", notificationService.snapshot());
        }
        return ResponseEntity.ok(response);
    }

    /** 拉取一次微信 ClawBot 入站会话，同步最新 context_token 与接收人 ID。 */
    @PostMapping("/clawbot/sync-session")
    public ResponseEntity<Map<String, Object>> syncClawbotSession(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> response = new HashMap<>();
        int timeoutSeconds = 10;
        if (body != null && body.get("timeoutSeconds") != null) {
            try {
                timeoutSeconds = Integer.parseInt(String.valueOf(body.get("timeoutSeconds")));
            } catch (NumberFormatException ignored) {
                timeoutSeconds = 10;
            }
        }
        NotificationService.ClawbotSessionSync sync = notificationService.syncClawbotSession(timeoutSeconds);
        response.put("success", sync.ok());
        response.put("synced", sync.synced());
        response.put("data", notificationService.snapshot());
        response.put("message", sync.message());
        return ResponseEntity.ok(response);
    }

    /** 预览 AI 汇总效果：不推送，只返回模型改写的文本，便于先看效果再开启。 */
    @PostMapping("/summary-preview")
    public ResponseEntity<Map<String, Object>> preview(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> response = new HashMap<>();
        String raw = body == null || body.get("text") == null
                ? "【投递结束】BOSS直聘 本次共发起 37 个沟通，耗时 42 分 15 秒。"
                : String.valueOf(body.get("text"));
        String summarized = notificationService.summarize(raw);
        response.put("success", summarized != null);
        response.put("raw", raw);
        response.put("summary", summarized);
        response.put("message", summarized != null ? "AI 汇总成功" : "AI 汇总失败，请检查 AI 配置");
        return ResponseEntity.ok(response);
    }
}
