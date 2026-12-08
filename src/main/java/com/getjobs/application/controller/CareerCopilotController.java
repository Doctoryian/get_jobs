package com.getjobs.application.controller;

import com.getjobs.application.service.CareerCopilotService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 交互式 AI 求职助理 REST 接口（v2.4.0）：
 * - POST /api/copilot/tailor-resume
 * - POST /api/copilot/hr-reply
 * - POST /api/copilot/mock-interview/questions
 * - POST /api/copilot/mock-interview/evaluate
 */
@Slf4j
@RestController
@RequestMapping("/api/copilot")
@RequiredArgsConstructor
public class CareerCopilotController {

    private final CareerCopilotService copilotService;

    @PostMapping("/tailor-resume")
    public ResponseEntity<Map<String, Object>> tailorResume(@RequestBody(required = false) Map<String, Object> body) {
        try {
            Map<String, Object> req = body != null ? body : Map.of();
            Map<String, Object> data = copilotService.tailorResume(
                    parseLong(req.get("candidateId")),
                    str(req.get("company")),
                    str(req.get("jobTitle")),
                    str(req.get("jdText"))
            );
            return ResponseEntity.ok(Map.of("success", true, "data", data));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.warn("AI 单岗改简历失败: {}", e.getMessage());
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "AI 生成定向改简历建议失败，请检查 AI 供应商配置"));
        }
    }

    @PostMapping("/hr-reply")
    public ResponseEntity<Map<String, Object>> draftHrReplies(@RequestBody(required = false) Map<String, Object> body) {
        try {
            Map<String, Object> req = body != null ? body : Map.of();
            Map<String, Object> data = copilotService.draftHrReplies(
                    parseLong(req.get("candidateId")),
                    str(req.get("company")),
                    str(req.get("jobTitle")),
                    str(req.get("jdText")),
                    str(req.get("hrMessage")),
                    str(req.get("intent"))
            );
            return ResponseEntity.ok(Map.of("success", true, "data", data));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.warn("AI 生成 HR 回复失败: {}", e.getMessage());
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "AI 生成回复草稿失败，请检查 AI 供应商配置"));
        }
    }

    @PostMapping("/mock-interview/questions")
    public ResponseEntity<Map<String, Object>> mockQuestions(@RequestBody(required = false) Map<String, Object> body) {
        try {
            Map<String, Object> req = body != null ? body : Map.of();
            Map<String, Object> data = copilotService.generateMockInterviewQuestions(
                    parseLong(req.get("candidateId")),
                    str(req.get("company")),
                    str(req.get("jobTitle")),
                    str(req.get("jdText"))
            );
            return ResponseEntity.ok(Map.of("success", true, "data", data));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.warn("AI 生成模拟面试题失败: {}", e.getMessage());
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "AI 出题失败，请检查 AI 供应商配置"));
        }
    }

    @PostMapping("/mock-interview/evaluate")
    public ResponseEntity<Map<String, Object>> evaluateAnswer(@RequestBody(required = false) Map<String, Object> body) {
        try {
            Map<String, Object> req = body != null ? body : Map.of();
            Map<String, Object> data = copilotService.evaluateMockAnswer(
                    parseLong(req.get("candidateId")),
                    str(req.get("company")),
                    str(req.get("jobTitle")),
                    str(req.get("question")),
                    str(req.get("answer"))
            );
            return ResponseEntity.ok(Map.of("success", true, "data", data));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            log.warn("AI 点评面试回答失败: {}", e.getMessage());
            return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "AI 点评失败，请检查 AI 供应商配置"));
        }
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static Long parseLong(Object v) {
        if (v == null) return null;
        try {
            String s = String.valueOf(v).trim();
            return s.isEmpty() ? null : Long.parseLong(s);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
