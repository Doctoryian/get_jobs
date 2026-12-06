package com.getjobspreview;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 桌面版轻量健康检查端点，避免侧边栏误报「未连接平台服务」。 */
@RestController
final class DesktopHealthController {

    @GetMapping("/api/health")
    Map<String, Object> health() {
        return Map.of("status", "UP", "mode", "desktop");
    }
}
