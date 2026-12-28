package com.getjobs.application.controller;

import com.getjobs.application.service.DeliverySelection;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.worker.dto.JobProgressMessage;
import com.getjobs.worker.manager.PlaywrightManager;
import com.getjobs.worker.service.JobPlatformService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.ResponseEntity;

import java.util.Map;
import java.util.function.Consumer;

/** 四平台的 HTTP 入口只负责校验与受理；执行和停止归同一任务席位管理。 */
@Slf4j
record PlatformTaskRequest(String platform, JobPlatformService worker, PlaywrightManager browser,
                           ResumeMatchService pool, Consumer<JobProgressMessage> progress) {
    ResponseEntity<Map<String, Object>> scan(Map<String, Object> body) {
        int cap = body != null && body.get("maxPerKeyword") instanceof Number n
                ? Math.clamp(n.longValue(), 5, "boss".equals(platform) ? 80 : 50) : 20;
        return start(cap, null);
    }

    ResponseEntity<Map<String, Object>> auto(Map<String, Object> body) {
        if (body == null || !Boolean.TRUE.equals(body.get("confirmed"))) {
            return rejected("unconfirmed", "请先确认按已保存条件自动投递");
        }
        return start(null, null);
    }

    ResponseEntity<Map<String, Object>> selected(Map<String, Object> body) {
        if (body == null || !Boolean.TRUE.equals(body.get("sameAccount"))) {
            return rejected("account_unconfirmed", "请先核对原登录账号和本次岗位、材料");
        }
        return start(null, body);
    }

    private ResponseEntity<Map<String, Object>> start(Integer cap, Map<String, Object> selection) {
        boolean scan = cap != null;
        String label = ResumeMatchService.platformLabel(platform);
        try {
            if (!browser.isLoggedIn(platform)) return rejected("not_logged_in", "请先登录" + label);
            if (worker.isRunning()) return rejected("running", label + "任务仍在执行，请等待退出");
            String reason = !scan && selection == null ? pool.automaticStartBlock() : null;
            if (reason == null) reason = worker.startBlock(scan);
            if (reason != null) return rejected("blocked", reason);
            var rows = selection == null ? null : DeliverySelection.parse(selection).resolve(pool, platform);
            if (rows != null) {
                reason = pool.deliveryBlock(rows.size());
                if (reason == null && "boss".equals(platform)) reason = pool.bossSelectionBlock(rows.size());
                if (reason != null) return rejected("blocked", reason);
            }
            if (!worker.startAsync(scan, cap, rows, message -> {
                if (progress != null) progress.accept(message);
                log.info("[{}] {}", message.getPlatform(), message.getMessage());
            })) return rejected("blocked", "已有其他任务或工作台正在退出");
            if (rows != null) return ResponseEntity.ok(Map.of("success", true, "status", "accepted",
                    "accepted", rows.size(), "count", rows.size(),
                    "message", label + "已受理 " + rows.size() + " 个岗位，请在原平台核实结果"));
            return ResponseEntity.ok(Map.of("success", true, "status", "accepted", "message", label + (scan
                    ? "抓岗预览已受理，每词最多 " + cap + " 条，不会发送消息或投递"
                    : "自动投递已受理，实际操作请查看运行结果")));
        } catch (IllegalArgumentException | OptimisticLockingFailureException stale) {
            return ResponseEntity.status(409).body(Map.of("success", false, "status", "blocked",
                    "message", "岗位、门槛或材料已变化，本批未启动。请刷新后重新核对"));
        } catch (RuntimeException failure) {
            log.error("{} 任务受理异常：{}", platform, failure.getClass().getSimpleName());
            return ResponseEntity.internalServerError().body(Map.of("success", false, "status", "failed",
                    "message", "未能受理任务，请先核实运行状态和本机存储"));
        }
    }

    private static ResponseEntity<Map<String, Object>> rejected(String status, String message) {
        return ResponseEntity.badRequest().body(Map.of("success", false, "status", status, "message", "未启动：" + message));
    }
}
