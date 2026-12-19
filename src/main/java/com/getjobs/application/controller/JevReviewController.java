package com.getjobs.application.controller;

import com.getjobs.application.service.JevReviewService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 仅在受保护的本机应用中提供。配置可用与本次授权是两件不同的事。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/match/jev")
public class JevReviewController {
    private final JevReviewService jev;

    public record Request(Long candidateId, String criteria, JevReviewService.Preview preview, boolean confirmed) {}

    @GetMapping("/status")
    public Map<String, Boolean> status() {
        return Map.of("available", jev.available());
    }

    @GetMapping("/settings")
    public JevReviewService.Settings settings() {
        return jev.settings();
    }

    @PutMapping("/settings")
    public ResponseEntity<?> updateSettings(@RequestBody Map<String, Object> body) {
        if (body.size() != 1 || !(body.get("enabled") instanceof Boolean enabled)) {
            return ResponseEntity.badRequest().body(Map.of("message", "仅允许设置 Jev 启停状态。"));
        }
        return ResponseEntity.ok(jev.setEnabled(enabled));
    }

    @PostMapping("/test")
    public Map<String, Object> verifyCredential() {
        jev.verifyCredential();
        return Map.of("success", true, "message", "已在 TypeSafe 模型列表中找到 jev-latest，未发送岗位或执行复评。");
    }

    @PostMapping("/preview")
    public Map<String, JevReviewService.Preview> preview(@RequestBody Request request) {
        return Map.of("preview", jev.preview(request.candidateId(), request.criteria()));
    }

    @PostMapping("/review")
    public JevReviewService.Review review(@RequestBody Request request) {
        return jev.review(request.candidateId(), request.criteria(), request.preview(), request.confirmed());
    }

    @ExceptionHandler(JevReviewService.Rejected.class)
    public ResponseEntity<Map<String, String>> rejected(JevReviewService.Rejected error) {
        return ResponseEntity.status(error.status()).body(Map.of("message", error.getMessage()));
    }
}
