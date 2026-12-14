package com.getjobs.application.controller;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.application.service.ScheduledDeliveryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 简历-岗位匹配中枢、跨平台候选总池、漏斗分析、AI 诊断与定时定量队列接口（v2.3.0）。
 */
@Slf4j
@RestController
@RequestMapping("/api/match")
@RequiredArgsConstructor
public class ResumeMatchController {

    private final ResumeMatchService resumeMatchService;
    private final ScheduledDeliveryService scheduledDeliveryService;

    @GetMapping("/profile")
    public ResponseEntity<Map<String, Object>> getProfile() {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("success", true);
        res.put("data", resumeMatchService.getProfile());
        return ResponseEntity.ok(res);
    }

    @PutMapping("/profile")
    public ResponseEntity<Map<String, Object>> updateProfile(@RequestBody Map<String, Object> body) {
        String versionId = body.containsKey("boundVersionId")
                ? (body.get("boundVersionId") == null ? "" : String.valueOf(body.get("boundVersionId")))
                : null;
        Integer minScore = parseNullableInt(body.get("minScore"));
        String pacePreset = body.get("pacePreset") != null ? String.valueOf(body.get("pacePreset")) : null;
        Boolean autoRouteResume = body.get("autoRouteResume") instanceof Boolean b ? b : null;
        Boolean crossPlatformDedup = body.get("crossPlatformDedup") instanceof Boolean b ? b : null;

        Map<String, Object> updated = resumeMatchService.updateSettings(
                versionId, minScore, pacePreset, autoRouteResume, crossPlatformDedup);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("success", true);
        res.put("data", updated);
        return ResponseEntity.ok(res);
    }

    @PostMapping("/recommend-filters")
    public ResponseEntity<Map<String, Object>> recommendFilters(@RequestBody(required = false) Map<String, Object> body) {
        try {
            String versionId = body != null && body.get("versionId") != null
                    ? String.valueOf(body.get("versionId"))
                    : null;
            Map<String, Object> rec = resumeMatchService.recommendFilters(versionId);
            return ResponseEntity.ok(Map.of("success", true, "data", rec));
        } catch (Exception e) {
            log.warn("生成简历推荐筛选失败: {}", e.getMessage());
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", e.getMessage() != null ? e.getMessage() : "AI推荐生成失败"
            ));
        }
    }

    @PostMapping("/apply-recommendations")
    public ResponseEntity<Map<String, Object>> applyRecommendations(@RequestBody Map<String, Object> body) {
        try {
            String scope = body.get("scope") != null ? String.valueOf(body.get("scope")) : "all";
            List<String> keywords = body.get("keywords") instanceof List<?> l
                    ? l.stream().map(String::valueOf).toList() : List.of();
            List<String> blackJobs = body.get("blackJobs") instanceof List<?> l
                    ? l.stream().map(String::valueOf).toList() : List.of();
            Integer salaryMin = parseNullableInt(body.get("suggestedSalaryMin"));
            Integer salaryMax = parseNullableInt(body.get("suggestedSalaryMax"));
            String sayHi = body.get("sayHi") != null ? String.valueOf(body.get("sayHi")) : null;

            Map<String, Object> applied = resumeMatchService.applyRecommendations(
                    scope, keywords, blackJobs, salaryMin, salaryMax, sayHi);
            return ResponseEntity.ok(Map.of("success", true, "data", applied));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", e.getMessage() != null ? e.getMessage() : "应用推荐配置失败"
            ));
        }
    }

    @GetMapping("/candidates")
    public ResponseEntity<Map<String, Object>> listCandidates(
            @RequestParam(value = "platform", required = false, defaultValue = "all") String platform,
            @RequestParam(value = "minScore", required = false) Integer minScore,
            @RequestParam(value = "onlyUndelivered", required = false, defaultValue = "false") Boolean onlyUndelivered,
            @RequestParam(value = "decision", required = false) String decision,
            @RequestParam(value = "q", required = false) String query,
            @RequestParam(value = "onlyDoubleRest", defaultValue = "false") boolean onlyDoubleRest,
            @RequestParam(value = "hideRedFlags", defaultValue = "false") boolean hideRedFlags,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "300") int size,
            @RequestParam(value = "candidateId", required = false) Long candidateId
    ) {
        if (page < 1 || size < 1 || size > 300 || (candidateId != null && candidateId <= 0)
                || (minScore != null && (minScore < 0 || minScore > 100))) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "候选岗位查询参数无效"));
        }
        var result = resumeMatchService.listCandidates(platform, minScore, onlyUndelivered, decision, query,
                onlyDoubleRest, hideRedFlags, page, size, candidateId);
        return ResponseEntity.ok(Map.of("success", true, "items", result.items(), "count", result.items().size(),
                "total", result.total(), "page", result.page(), "size", result.size()));
    }

    @DeleteMapping("/candidates")
    public ResponseEntity<Map<String, Object>> clearCandidates(
            @RequestParam(value = "platform", required = false, defaultValue = "all") String platform
    ) {
        int removed = resumeMatchService.clearCandidates(platform);
        return ResponseEntity.ok(Map.of("success", true, "removed", removed));
    }

    @GetMapping("/analytics")
    public ResponseEntity<Map<String, Object>> getAnalytics(
            @RequestParam(value = "platform", required = false, defaultValue = "all") String platform
    ) {
        return ResponseEntity.ok(Map.of("success", true, "data", resumeMatchService.getAnalytics(platform)));
    }

    @PostMapping("/blacklist-company")
    public ResponseEntity<Map<String, Object>> blacklistCompany(@RequestBody Map<String, Object> body) {
        try {
            String companyName = body != null && body.get("companyName") != null
                    ? String.valueOf(body.get("companyName")) : "";
            Map<String, Object> data = resumeMatchService.blacklistCompany(companyName);
            return ResponseEntity.ok(Map.of("success", true, "data", data));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    private static String expectedDraft(Map<String, Object> body) {
        if (body == null || !(body.get("expectedGreetingDraft") instanceof String draft)) {
            throw new IllegalArgumentException("缺少编辑前的开场白，请刷新候选池后核对。");
        }
        return draft;
    }

    @PostMapping("/candidates/{id}/insights")
    public ResponseEntity<Map<String, Object>> generateCandidateInsights(
            @PathVariable("id") Long id, @RequestBody(required = false) Map<String, Object> body) {
        try {
            JobMatchCandidateEntity updated = resumeMatchService.generateCandidateInsights(id, expectedDraft(body));
            return ResponseEntity.ok(Map.of("success", true, "data", updated));
        } catch (Exception e) {
            return ResponseEntity.status(e instanceof OptimisticLockingFailureException ? 409 : 400).body(Map.of(
                    "success", false,
                    "message", e.getMessage() != null ? e.getMessage() : "生成 AI 深度诊断失败"
            ));
        }
    }

    @PutMapping("/candidates/{id}/greeting")
    public ResponseEntity<Map<String, Object>> updateCandidateGreeting(
            @PathVariable("id") Long id,
            @RequestBody Map<String, Object> body
    ) {
        try {
            if (body == null || !(body.get("greetingDraft") instanceof String greeting)) {
                throw new IllegalArgumentException("开场白必须是文本，已保留原稿。");
            }
            JobMatchCandidateEntity updated = resumeMatchService.updateCandidateGreeting(id, greeting, expectedDraft(body));
            return ResponseEntity.ok(Map.of("success", true, "data", updated));
        } catch (Exception e) {
            return ResponseEntity.status(e instanceof OptimisticLockingFailureException ? 409 : 400).body(Map.of(
                    "success", false,
                    "message", e.getMessage() != null ? e.getMessage() : "保存定制开场白失败"
            ));
        }
    }

    /** 跨平台批量勾选定向投递（自动按平台分组串行投递）。 */
    @PostMapping("/deliver-selected")
    public ResponseEntity<Map<String, Object>> deliverSelectedAcrossPlatforms(@RequestBody Map<String, Object> body) {
        try {
            if (body == null || !(body.get("candidateIds") instanceof List<?> raw)
                    || !(body.get("expectedGreetings") instanceof Map<?, ?> expected)) {
                throw new IllegalArgumentException("缺少所选岗位的开场白，请刷新候选池后重新勾选。");
            }
            Map<Long, String> drafts = new LinkedHashMap<>();
            for (Object value : raw) {
                long id;
                try {
                    id = Long.parseLong(String.valueOf(value).trim());
                } catch (NumberFormatException invalid) {
                    throw new IllegalArgumentException("候选岗位编号无效，请刷新后重新勾选。", invalid);
                }
                if (id <= 0 || !(expected.get(Long.toString(id)) instanceof String draft)) {
                    throw new IllegalArgumentException("所选岗位或开场白不完整，请刷新后重新勾选。");
                }
                drafts.put(id, draft);
            }
            if (expected.size() != drafts.size()) {
                throw new IllegalArgumentException("开场白与所选岗位不一致，请刷新后重新勾选。");
            }
            Map<String, Object> res = scheduledDeliveryService.startSelectedBatchDelivery(drafts, null);
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "data", res,
                    "message", "定向任务已受理 " + res.get("accepted") + " 个岗位，跳过 " + res.get("skipped") + " 个。请在原平台核实结果。"
            ));
        } catch (Exception e) {
            return ResponseEntity.status(e instanceof OptimisticLockingFailureException ? 409 : 400).body(Map.of(
                    "success", false,
                    "message", e.getMessage() != null ? e.getMessage() : "启动跨平台定向投递失败"
            ));
        }
    }

    /** 一键全平台队列巡航（scan=只抓岗打分 / deliver=定量自动投递）。 */
    @PostMapping("/run-all")
    public ResponseEntity<Map<String, Object>> runAllPlatforms(@RequestBody(required = false) Map<String, Object> body) {
        String mode = (body != null && body.get("mode") != null) ? String.valueOf(body.get("mode")) : "scan";
        List<String> platforms = (body != null && body.get("platforms") instanceof List<?> l)
                ? l.stream().map(String::valueOf).toList() : null;
        Integer maxPerKeyword = body != null ? parseNullableInt(body.get("maxPerKeyword")) : 20;
        Integer dailyLimit = body != null ? parseNullableInt(body.get("dailyLimit")) : null;

        boolean started = scheduledDeliveryService.startQueueRun(
                mode, platforms, dailyLimit, maxPerKeyword,
                "deliver".equalsIgnoreCase(mode) ? "全平台一键投递" : "全平台一键抓岗",
                null
        );
        if (!started) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", "当前已有平台或队列任务正在运行，请先停止或等待完成"
            ));
        }
        return ResponseEntity.ok(Map.of(
                "success", true,
                "message", "deliver".equalsIgnoreCase(mode)
                        ? "已启动全平台顺序定量投递（完成后自动推送微信日报）"
                        : "已启动全平台顺序抓岗与 AI 打分（绝不投递，完成后自动推送微信 Top 8 日报）"
        ));
    }

    @PostMapping("/run-all/stop")
    public ResponseEntity<Map<String, Object>> stopAllPlatforms() {
        scheduledDeliveryService.stopQueueAndWorkers();
        return ResponseEntity.ok(Map.of("success", true, "message", "已发送全部停止指令"));
    }

    @GetMapping("/schedule")
    public ResponseEntity<Map<String, Object>> getSchedule() {
        return ResponseEntity.ok(Map.of("success", true, "data", scheduledDeliveryService.getStatusMap()));
    }

    @PutMapping("/schedule")
    public ResponseEntity<Map<String, Object>> updateSchedule(@RequestBody Map<String, Object> body) {
        try {
            Boolean enabled = body.get("enabled") instanceof Boolean b ? b : null;
            String timesText = body.get("timesText") != null ? String.valueOf(body.get("timesText")) : null;
            Boolean weekdaysOnly = body.get("weekdaysOnly") instanceof Boolean b ? b : null;
            List<String> platforms = body.get("platforms") instanceof List<?> l
                    ? l.stream().map(String::valueOf).toList() : null;
            Integer dailyLimit = parseNullableInt(body.get("dailyLimit"));
            String mode = body.get("mode") != null ? String.valueOf(body.get("mode")) : null;

            Map<String, Object> updated = scheduledDeliveryService.updateSchedule(
                    enabled, timesText, weekdaysOnly, platforms, dailyLimit, mode);
            return ResponseEntity.ok(Map.of("success", true, "data", updated));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    @PostMapping("/schedule/run-now")
    public ResponseEntity<Map<String, Object>> triggerScheduleNow() {
        boolean started = scheduledDeliveryService.triggerNow();
        if (!started) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", "定时或平台任务正在执行中，请稍候"
            ));
        }
        return ResponseEntity.ok(Map.of("success", true, "message", "已按定时定量规则启动执行"));
    }

    private static Integer parseNullableInt(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        if (raw instanceof String s && !s.isBlank()) {
            try { return Integer.parseInt(s.trim()); } catch (NumberFormatException ignored) {}
        }
        return null;
    }
}
