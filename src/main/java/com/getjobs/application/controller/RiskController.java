package com.getjobs.application.controller;

import com.getjobs.application.service.AccountRiskService;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.application.service.ScheduledDeliveryService;
import com.getjobs.worker.common.DeliverySafetyGuard;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.Map;

/**
 * 账号风控健康度与护号策略接口（v2.4.0）。
 */
@Slf4j
@RestController
@RequestMapping("/api/risk")
@RequiredArgsConstructor
public class RiskController {

    private final AccountRiskService accountRiskService;
    private final ResumeMatchService resumeMatchService;
    private final ScheduledDeliveryService scheduledDeliveryService;

    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> getStatus() {
        return ResponseEntity.ok(Map.of("success", true, "data", buildCurrentStatus()));
    }

    @PutMapping("/config")
    public ResponseEntity<Map<String, Object>> updateConfig(@RequestBody(required = false) Map<String, Object> body) {
        try {
            Map<String, Object> payload = body != null ? body : Map.of();
            Boolean activeHoursEnabled = payload.get("activeHoursEnabled") instanceof Boolean b ? b : null;
            String activeStart = payload.get("activeStart") != null ? String.valueOf(payload.get("activeStart")) : null;
            String activeEnd = payload.get("activeEnd") != null ? String.valueOf(payload.get("activeEnd")) : null;
            Boolean aiFailClosed = payload.get("aiFailClosed") instanceof Boolean b ? b : null;
            accountRiskService.updateConfig(activeHoursEnabled, activeStart, activeEnd, aiFailClosed);
            return ResponseEntity.ok(Map.of("success", true, "data", buildCurrentStatus(), "message", "风控护号策略已保存"));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    @PostMapping("/ack-alert")
    public ResponseEntity<Map<String, Object>> acknowledgeAlert() {
        boolean cleared = accountRiskService.acknowledgeAlert();
        return ResponseEntity.ok(Map.of(
                "success", true,
                "cleared", cleared,
                "data", buildCurrentStatus(),
                "message", cleared ? "已解除人工接管告警，可恢复任务" : "当前无活跃告警"
        ));
    }

    private Map<String, Object> buildCurrentStatus() {
        String today = LocalDate.now().toString();
        int todayCount = resumeMatchService.getTodayDeliveredCount(today);
        int dailyLimit = scheduledDeliveryService.loadConfig().dailyLimit();
        String pace = resumeMatchService.getPacePreset();
        int hourlyLimit = DeliverySafetyGuard.PacePreset.parse(pace).maxPerHour;
        int pendingHigh = resumeMatchService.countPendingMatchedCandidates();
        return accountRiskService.buildStatusSnapshot(todayCount, dailyLimit, hourlyLimit, pendingHigh, pace);
    }
}
