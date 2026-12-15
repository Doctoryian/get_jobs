package com.getjobs.application.service;

import com.getjobs.worker.common.DeliverySafetyGuard;
import com.getjobs.worker.manager.PlaywrightManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 微信 ClawBot 双向远程遥控服务（v2.4.0）：
 * - 默认关闭，需在「AI 与微信通知」显式开启；
 * - 严格身份白名单：仅响应 from_user_id 与已绑定本人 NOTIFY_CLAWBOT_TO_USER_ID 完全一致的入站文本指令；
 * - 支持指令：帮助 / 状态 / 抓岗 / 停止 / 日报；
 * - 受安全工作时段与人工接管告警保护，绝不绕过风控护栏。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClawbotRemoteCommandService {

    private final NotificationService notificationService;
    private final AccountRiskService accountRiskService;
    private final ResumeMatchService resumeMatchService;
    private final ScheduledDeliveryService scheduledDeliveryService;
    private final PlaywrightManager playwrightManager;

    private final AtomicBoolean polling = new AtomicBoolean(false);
    private final Set<String> processedMessageIds = Collections.newSetFromMap(
            Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > 200;
                }
            })
    );

    @Scheduled(fixedDelay = 12_000L, initialDelay = 20_000L)
    public void pollRemoteCommands() {
        if (!notificationService.isClawbotRemoteEnabled()) {
            return;
        }
        if (!polling.compareAndSet(false, true)) {
            return;
        }
        try {
            String boundOwner = notificationService.getBoundClawbotUserId();
            if (boundOwner == null || boundOwner.isBlank()) {
                return;
            }
            List<NotificationService.ClawbotInboundMessage> messages = notificationService.pollInboundClawbotMessages(6);
            for (NotificationService.ClawbotInboundMessage msg : messages) {
                if (msg == null || msg.text() == null || msg.text().isBlank()) continue;
                // 严格本人鉴权：忽略非绑定发送人
                if (!boundOwner.equals(msg.fromUserId())) {
                    log.debug("[微信遥控] 忽略非绑定发送人消息");
                    continue;
                }
                if (msg.messageId() != null && !processedMessageIds.add(msg.messageId())) {
                    continue;
                }
                String reply = handleCommand(msg.text());
                if (reply != null && !reply.isBlank()) {
                    notificationService.replyClawbotText(reply);
                }
            }
        } catch (Exception e) {
            log.debug("[微信遥控] 轮询处理跳过: {}", e.getMessage());
        } finally {
            polling.set(false);
        }
    }

    /** 解析并执行本人发来的微信指令（非指令普通闲聊返回 null，避免误打扰）。 */
    public String handleCommand(String rawText) {
        if (rawText == null || rawText.isBlank()) return null;
        String cmd = rawText.trim().toLowerCase(Locale.ROOT)
                .replaceAll("^[/!！#]+", "")
                .trim();

        return switch (cmd) {
            case "帮助", "help", "?", "？", "菜单", "指令" -> buildHelpText();
            case "状态", "status", "查状态", "进度" -> buildStatusText();
            case "抓岗", "全平台抓岗", "scan", "打分" -> handleRemoteScan();
            case "停止", "stop", "全部停止", "暂停" -> handleRemoteStop();
            case "日报", "digest", "精选", "高分" -> scheduledDeliveryService.buildWeChatDigest("微信远程查询当前候选总池", "scan");
            default -> null;
        };
    }

    private String buildHelpText() {
        return """
                【GetJob 微信遥控指令】
                - 状态：查看 4 平台登录态、风控健康度与待投高分数量
                - 抓岗：启动全平台抓岗打分巡航（不自动投递，遵守安全时段）
                - 停止：立刻中止当前运行中的抓岗或投递队列
                - 日报：查看最近轮次的变化、操作数与候选池累计，岗位详情请在电脑查看
                - 帮助：显示本指令列表""";
    }

    private String buildStatusText() {
        String today = LocalDate.now().toString();
        int todayCount = resumeMatchService.getTodayDeliveredCount(today);
        int dailyLimit = scheduledDeliveryService.loadConfig().dailyLimit();
        String pace = resumeMatchService.getPacePreset();
        int hourlyLimit = DeliverySafetyGuard.PacePreset.parse(pace).maxPerHour;
        int pendingHigh = resumeMatchService.countPendingMatchedCandidates();
        Map<String, Object> risk = accountRiskService.buildStatusSnapshot(todayCount, dailyLimit, hourlyLimit, pendingHigh, pace);

        String platforms = String.format("BOSS:%s | 猎聘:%s | 51job:%s | 智联:%s",
                loginFlag("boss"), loginFlag("liepin"), loginFlag("51job"), loginFlag("zhilian"));
        String runText = scheduledDeliveryService.isQueueRunning()
                ? ("运行中（" + scheduledDeliveryService.getActiveQueueLabel() + "）")
                : (scheduledDeliveryService.anyWorkerRunning() ? "单平台任务运行中" : "空闲就绪");

        StringBuilder sb = new StringBuilder();
        sb.append("【GetJob 实时状态】\n");
        sb.append("风控健康：").append(risk.get("healthLabel")).append("（").append(risk.get("healthSummary")).append("）\n");
        sb.append("当前任务：").append(runText).append("\n");
        sb.append("平台登录：").append(platforms).append("\n");
        sb.append("投递配额：本小时 ").append(risk.get("hourlyCount")).append("/").append(risk.get("hourlyLimit"))
                .append(" ｜ 今日 ").append(todayCount).append("/").append(dailyLimit).append("\n");
        sb.append("待投高分：").append(pendingHigh).append(" 个（回复「日报」看汇总，清单见电脑端候选岗位）");
        return sb.toString();
    }

    private String handleRemoteScan() {
        if (accountRiskService.hasActiveAlert()) {
            return "【GetJob 无法启动】当前存在未解除的人工接管告警（"
                    + accountRiskService.getActiveAlertPlatform() + "：" + accountRiskService.getActiveAlertReason()
                    + "），请先在本机处理验证后解除暂停。";
        }
        if (!accountRiskService.isWithinActiveHoursNow()) {
            return "【GetJob 安全时段避让】当前不在安全工作时段（"
                    + accountRiskService.getActiveStart() + "–" + accountRiskService.getActiveEnd()
                    + "），为保护账号安全未启动远程抓岗。";
        }
        boolean started = scheduledDeliveryService.startQueueRun("scan", null, null, 20, "微信远程抓岗", null);
        if (!started) {
            return "【GetJob 提示】当前已有抓岗或投递任务正在运行中，回复「停止」可中止当前任务。";
        }
        return "【GetJob 已受理】全平台抓岗打分已排队（只抓岗不投递），完成后按通知设置发送本轮变化和候选池汇总。";
    }

    private String handleRemoteStop() {
        scheduledDeliveryService.stopQueueAndWorkers();
        return "【GetJob 已发送停止指令】正在优雅停止所有运行中的抓岗/投递队列与浏览器任务。";
    }

    private String loginFlag(String platform) {
        try {
            return playwrightManager != null && playwrightManager.isLoggedIn(platform) ? "已登录" : "未登录";
        } catch (Exception ignored) {
            return "未知";
        }
    }
}
