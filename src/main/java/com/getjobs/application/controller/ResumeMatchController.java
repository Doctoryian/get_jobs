package com.getjobs.application.controller;

import com.getjobs.application.entity.JobMatchCandidateEntity;
import com.getjobs.application.service.CandidateView;
import com.getjobs.application.service.DeliverySelection;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.application.service.ScheduledDeliveryService;
import com.getjobs.application.service.SelectedDeliveryQueue;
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

    @GetMapping("/boss-closed")
    public Map<String, Object> closedBossPostings() {
        return Map.of("success", true, "ids", resumeMatchService.closedBossPostings());
    }

    @GetMapping("/profile")
    public ResponseEntity<Map<String, Object>> getProfile() {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("success", true);
        res.put("data", resumeMatchService.getProfile());
        return ResponseEntity.ok(res);
    }

    @GetMapping("/pending-actions")
    public Map<String, Object> pendingActions() {
        return Map.of("success", true, "items", resumeMatchService.pendingActions());
    }

    /** 盲标前不把分数、筛选结果、顺序暗示、简历标识或生成材料交给页面。 */
    public record BlindCard(Long id, String platform, String companyName, String jobName,
                            String location, String salary, String jdSummary) {}

    @GetMapping("/blind-sample")
    public ResponseEntity<Map<String, Object>> blindSample(@RequestParam(value = "page", defaultValue = "1") int page) {
        if (page < 1) return ResponseEntity.badRequest().body(Map.of("success", false, "message", "页码无效"));
        var result = resumeMatchService.listCandidates("all", null, false, "all", null, false, false,
                page, 20, null, new CandidateView("ALL", "BLIND", "ALL", null));
        var cards = result.items().stream().map(row -> new BlindCard(row.getId(), row.getPlatform(),
                row.getCompanyName(), row.getJobName(), row.getLocation(), row.getSalary(), row.getJdSummary())).toList();
        return ResponseEntity.ok(Map.of("success", true, "items", cards, "page", result.page(), "total", result.total()));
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
        if (body.containsKey("previewReserve") && (!(body.get("previewReserve") instanceof Integer value)
                || !resumeMatchService.saveReserve(value))) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "预留次数须为 0 到当前每小时详情上限之间的整数"));
        }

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
            @RequestParam(value = "candidateId", required = false) Long candidateId,
            @RequestParam(value = "radar", defaultValue = "ALL") String radar,
            @RequestParam(value = "sort", defaultValue = "SCORE") String sort,
            @RequestParam(value = "signal", defaultValue = "ALL") String signal,
            @RequestParam(value = "roundId", required = false) Long roundId,
            @RequestParam(value = "lane", defaultValue = "ALL") String lane,
            @RequestParam(value = "prefer", defaultValue = "") String prefer,
            @RequestParam(value = "commuteMax", required = false) Integer commuteMax,
            @RequestParam(value = "strict", defaultValue = "false") boolean strict,
            @RequestParam(value = "review", defaultValue = "false") boolean review,
            @RequestParam(value = "manual", defaultValue = "false") boolean manual
    ) {
        if (roundId != null && roundId < 1) return ResponseEntity.badRequest().body(Map.of("success", false, "message", "观察轮次无效"));
        var round = resumeMatchService.roundSummary(roundId);
        if (Boolean.TRUE.equals(round.get("expired"))) {
            return ResponseEntity.status(409).body(Map.of("success", false, "message", "所选轮次不存在或已过期，请重新选择最近一轮。"));
        }
        Long selectedRound = "ALL".equals(radar) && roundId == null ? null : ((Number) round.get("id")).longValue();
        var options = new CandidateView(radar, sort, signal, selectedRound, lane,
                prefer.isEmpty() ? java.util.List.of() : java.util.List.of(prefer.split(",", -1)), strict, commuteMax);
        if (!options.valid() || page < 1 || size < 1 || size > 300 || (candidateId != null && candidateId <= 0)
                || (minScore != null && (minScore < 0 || minScore > 100))) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "候选岗位查询参数无效"));
        }
        var result = resumeMatchService.listCandidates(platform, minScore, onlyUndelivered, decision, query,
                onlyDoubleRest, hideRedFlags, page, size, candidateId, options, manual);
        if (review) resumeMatchService.attachDeliveryReviews(result.items(), result.minimum(), manual);
        return ResponseEntity.ok(Map.of("success", true, "items", result.items(), "count", result.items().size(),
                "total", result.total(), "page", result.page(), "size", result.size(), "minScore", result.minimum(),
                "round", round));
    }

    @PutMapping("/candidates/{id}/care")
    public ResponseEntity<Map<String, Object>> saveCare(@PathVariable("id") long id, @RequestBody Map<String, Object> body) {
        try {
            var care = scheduledDeliveryService.saveCare(id, body);
            return ResponseEntity.ok(Map.of("success", true, "care", care));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "请核对岗位条件和单程通勤分钟数（0–360）"));
        } catch (IllegalStateException conflict) {
            return ResponseEntity.status(409).body(Map.of("success", false, "message",
                    "记录已变化、任务进行中或存在待核实操作。请刷新核对；已有操作的岗位不能归档。"));
        }
    }

    @PutMapping("/candidates/{id}/exclusion")
    public ResponseEntity<Map<String, Object>> setExclusion(@PathVariable("id") long id, @RequestBody Map<String, Object> body) {
        try {
            return ResponseEntity.ok(Map.of("success", true, "care", scheduledDeliveryService.setExclusion(id, body)));
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "岗位选择无效，请刷新后重试。"));
        } catch (IllegalStateException conflict) {
            return ResponseEntity.status(409).body(Map.of("success", false, "message",
                    "岗位或任务状态已变化，请刷新核对。已有操作、待确认或编号不明的岗位不能排除。"));
        }
    }

    @GetMapping("/candidates/{id}/review-image")
    public ResponseEntity<byte[]> reviewImage(@PathVariable("id") long id, @RequestParam("revision") String revision) {
        var image = resumeMatchService.reviewedImage(id, revision);
        if (image == null) return ResponseEntity.status(409).cacheControl(org.springframework.http.CacheControl.noStore())
                .contentType(new org.springframework.http.MediaType("text", "plain", java.nio.charset.StandardCharsets.UTF_8))
                .body("图片或岗位材料已变化，请返回候选池重新核对。".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .contentType(org.springframework.http.MediaType.parseMediaType(image.contentType())).body(image.bytes());
    }

    @DeleteMapping("/candidates")
    public ResponseEntity<Map<String, Object>> clearCandidates(
            @RequestParam(value = "platform", required = false, defaultValue = "all") String platform
    ) {
        try {
            int removed = scheduledDeliveryService.clearCandidates(platform);
            return ResponseEntity.ok(Map.of("success", true, "removed", removed));
        } catch (IllegalStateException blocked) {
            return ResponseEntity.status(409).body(Map.of("success", false, "message", "请等待任务退出并核实本机操作记录，再清空候选岗位"));
        }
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

    @PostMapping("/candidates/{id}/greeting/fill")
    public ResponseEntity<Map<String, Object>> fillGreeting(@PathVariable("id") long id, @RequestBody Map<String, Object> body) {
        if (!Boolean.TRUE.equals(body.get("confirmed")) || !(body.get("revision") instanceof String revision))
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "请先确认按 JD 补写空白开场白"));
        try {
            return ResponseEntity.ok(Map.of("success", true, "data", resumeMatchService.fillCandidateGreeting(id, revision)));
        } catch (OptimisticLockingFailureException stale) {
            return ResponseEntity.status(409).body(Map.of("success", false, "message", "岗位、任务或材料已变化，请刷新核对"));
        } catch (IllegalArgumentException unavailable) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "未补写，请检查 BOSS 的 AI 开关、模型、简历及岗位正文"));
        } catch (RuntimeException failure) {
            return taskError(failure);
        }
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
        if (body == null || !Boolean.TRUE.equals(body.get("sameAccount"))) {
            return ResponseEntity.badRequest().body(Map.of("success", false,
                    "message", "请先核对所选平台仍是原登录账号，并确认本次岗位和材料"));
        }
        try {
            Map<String, Object> res = scheduledDeliveryService.startSelectedBatchDelivery(DeliverySelection.parse(body), null);
            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "data", res,
                    "message", "定向任务已受理 " + res.get("accepted") + " 个岗位，跳过 " + res.get("skipped") + " 个。请在原平台核实结果。"
            ));
        } catch (RuntimeException failure) {
            return taskError(failure);
        }
    }

    @PostMapping("/selected-batch/review")
    public ResponseEntity<Map<String, Object>> reviewBatch(@RequestBody Map<String, Object> body) {
        try {
            var review = scheduledDeliveryService.reviewSelection(SelectedDeliveryQueue.Reference.parse(body));
            return ResponseEntity.ok(Map.of("success", true, "data", review));
        } catch (RuntimeException failure) {
            return taskError(failure);
        }
    }

    @PostMapping("/selected-batch/resume")
    public ResponseEntity<Map<String, Object>> resumeBatch(@RequestBody Map<String, Object> body) {
        if (!Boolean.TRUE.equals(body.get("confirmed")) || !Boolean.TRUE.equals(body.get("sameAccount"))) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "请核对原登录账号和本次剩余岗位"));
        }
        try {
            var result = scheduledDeliveryService.resumeSelectedBatch(SelectedDeliveryQueue.Reference.parse(body),
                    DeliverySelection.parse(body));
            return ResponseEntity.ok(Map.of("success", true, "status", "accepted", "data", result,
                    "message", "已受理剩余 " + result.get("accepted") + " 个岗位，未重试此前操作。"));
        } catch (RuntimeException failure) {
            return taskError(failure);
        }
    }

    @PostMapping("/selected-batch/acknowledge")
    public ResponseEntity<Map<String, Object>> acknowledgeBatch(@RequestBody Map<String, Object> body) {
        if (!Boolean.TRUE.equals(body.get("reviewed"))) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "请先核实本批待确认项"));
        }
        try {
            int count = scheduledDeliveryService.acknowledgeDeferred(SelectedDeliveryQueue.Reference.parse(body));
            return ResponseEntity.ok(Map.of("success", true, "reviewed", count,
                    "message", "已核实 " + count + " 岗，保留已用额度和防重记录，未启动或重发。"));
        } catch (RuntimeException failure) {
            return taskError(failure);
        }
    }

    @PostMapping("/selected-batch/end")
    public ResponseEntity<Map<String, Object>> endBatch(@RequestBody Map<String, Object> body) {
        if (!Boolean.TRUE.equals(body.get("confirmed"))) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "请确认结束本批"));
        }
        try {
            scheduledDeliveryService.endSelection(SelectedDeliveryQueue.Reference.parse(body));
            return ResponseEntity.ok(Map.of("success", true, "message", "本批已结束，保留历史记录和已用额度。"));
        } catch (RuntimeException failure) {
            return taskError(failure);
        }
    }

    private static ResponseEntity<Map<String, Object>> taskError(RuntimeException failure) {
        if (failure instanceof OptimisticLockingFailureException) {
            return ResponseEntity.status(409).body(Map.of("success", false, "message", "核对内容已变化，请刷新后重新核对"));
        }
        if (failure instanceof ScheduledDeliveryService.Rejected) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", failure.getMessage()));
        }
        if (failure instanceof IllegalArgumentException) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "请求参数无效，请重新核对岗位或定时配置"));
        }
        log.warn("任务请求异常：{}", failure.getClass().getSimpleName());
        return ResponseEntity.internalServerError().body(Map.of("success", false, "message", "无法确认操作结果，请先刷新核实，勿重复提交"));
    }

    /** 一键全平台队列巡航（scan=只抓岗打分 / deliver=定量自动投递）。 */
    @PostMapping("/run-all")
    public ResponseEntity<Map<String, Object>> runAllPlatforms(@RequestBody(required = false) Map<String, Object> body) {
        String mode = (body != null && body.get("mode") != null) ? String.valueOf(body.get("mode")) : "scan";
        boolean deliver = "deliver".equals(mode);
        if (deliver && !Boolean.TRUE.equals(body.get("confirmed"))) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "未启动：请先确认自动投递范围"));
        }
        if (body != null && body.containsKey("platforms") && !(body.get("platforms") instanceof List<?>)) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "请选择有效的招聘平台"));
        }
        List<String> platforms = (body != null && body.get("platforms") instanceof List<?> l)
                ? l.stream().map(String::valueOf).toList() : null;
        Integer maxPerKeyword = body != null ? parseNullableInt(body.get("maxPerKeyword")) : null;
        if (body != null && body.containsKey("dailyLimit") && !(body.get("dailyLimit") instanceof Integer)) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "每日上限必须为 1–80 的整数"));
        }
        Integer dailyLimit = body != null ? (Integer) body.get("dailyLimit") : null;

        String scope = platforms == null ? "全平台" :
                String.join("、", platforms.stream().map(ResumeMatchService::platformLabel).distinct().toList());
        String label = scope + (deliver ? " · 自动投递" : " · 抓岗预览");
        boolean started;
        try {
            started = scheduledDeliveryService.startQueueRun(mode, platforms, dailyLimit, maxPerKeyword, label, null);
        } catch (RuntimeException failure) {
            return taskError(failure);
        }
        if (!started) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", "当前已有平台或队列任务正在运行，请先停止或等待完成"
            ));
        }
        return ResponseEntity.ok(Map.of(
                "success", true,
                "message", "已受理：" + label + (deliver ? "。按已保存条件重新找岗，实际操作请查看运行结果。" : "。只筛选岗位，不发起沟通。")
        ));
    }

    @PostMapping("/run-all/stop")
    public ResponseEntity<Map<String, Object>> stopAllPlatforms() {
        scheduledDeliveryService.stopQueueAndWorkers();
        return ResponseEntity.ok(Map.of("success", true, "message", "已发送全部停止指令"));
    }

    @GetMapping("/schedule")
    public ResponseEntity<Map<String, Object>> getSchedule() {
        try {
            return ResponseEntity.ok(Map.of("success", true, "data", scheduledDeliveryService.getStatusMap()));
        } catch (RuntimeException failure) {
            return taskError(failure);
        }
    }

    @PutMapping("/schedule")
    public ResponseEntity<Map<String, Object>> updateSchedule(@RequestBody Map<String, Object> body) {
        try {
            if (java.util.Set.of("scheduleRevision", "confirmed").containsAll(body.keySet())) {
                throw new IllegalArgumentException("缺少定时设置");
            }
            for (var field : body.entrySet()) {
                Object value = field.getValue();
                boolean valid = switch (field.getKey()) {
                    case "enabled", "weekdaysOnly", "confirmed" -> value instanceof Boolean;
                    case "mode", "timesText", "scheduleRevision" -> value instanceof String;
                    case "dailyLimit" -> value instanceof Integer;
                    case "platforms" -> value instanceof List<?> items && items.stream().allMatch(String.class::isInstance);
                    default -> false;
                };
                if (!valid) throw new IllegalArgumentException("定时设置格式无效，请核对开关、时间、平台和每日上限");
            }
            List<String> platforms = body.get("platforms") instanceof List<?> items ? items.stream().map(String.class::cast).toList() : null;
            var saved = scheduledDeliveryService.updateIfCurrent((String) body.get("scheduleRevision"),
                    (Boolean) body.get("enabled"), (String) body.get("timesText"), (Boolean) body.get("weekdaysOnly"),
                    platforms, (Integer) body.get("dailyLimit"), (String) body.get("mode"),
                    Boolean.TRUE.equals(body.get("confirmed")));
            return ResponseEntity.ok(Map.of("success", true, "data", saved));
        } catch (RuntimeException failure) {
            return taskError(failure);
        }
    }

    @PostMapping("/schedule/run-now")
    public ResponseEntity<Map<String, Object>> triggerScheduleNow(@RequestBody(required = false) Map<String, Object> body) {
        if (body != null && !(body.get("scheduleRevision") instanceof String)) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "请刷新定时规则后再试跑"));
        }
        try {
            String revision = body == null ? null : (String) body.get("scheduleRevision");
            return scheduleResponse(scheduledDeliveryService.triggerNow(revision), "试跑已受理：只抓岗和评分，不发起沟通或投递");
        } catch (RuntimeException failure) {
            return taskError(failure);
        }
    }

    @PostMapping("/schedule/deliver-now")
    public ResponseEntity<Map<String, Object>> deliverScheduleNow(@RequestBody Map<String, Object> body) {
        if (!Boolean.TRUE.equals(body.get("confirmed")) || !(body.get("scheduleRevision") instanceof String revision)) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "请先核对并确认已保存的真实投递规则"));
        }
        try {
            return scheduleResponse(scheduledDeliveryService.deliverNow(revision), "自动投递已受理，请在原平台核实结果");
        } catch (RuntimeException failure) {
            return taskError(failure);
        }
    }

    private static ResponseEntity<Map<String, Object>> scheduleResponse(boolean started, String message) {
        if (!started) return ResponseEntity.badRequest().body(Map.of("success", false, "message", "已有任务仍在执行，本次未启动"));
        return ResponseEntity.ok(Map.of("success", true, "message", message));
    }

    @PostMapping("/ack-delivery")
    public ResponseEntity<Map<String, Object>> acknowledgeDelivery(@RequestBody Map<String, Object> body) {
        if (!Boolean.TRUE.equals(body.get("reviewed")) || !(body.get("id") instanceof String id) || id.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", "请先在原平台逐项核实本次操作"));
        }
        try {
            scheduledDeliveryService.acknowledgeDelivery(id);
            return ResponseEntity.ok(Map.of("success", true, "message", "已解除本次暂停，已用额度保留，未启动或重试任务"));
        } catch (RuntimeException failure) {
            return taskError(failure);
        }
    }

    private static Integer parseNullableInt(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        if (raw instanceof String s && !s.isBlank()) {
            try { return Integer.parseInt(s.trim()); } catch (NumberFormatException ignored) {}
        }
        return null;
    }
}
