package com.getjobs.application.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import com.getjobs.worker.manager.PlaywrightManager;

import java.io.IOException;

/**
 * 应用启动后自动打开管理页面
 * 开发入口仅在显式启用本机开发代理时使用。
 */
@Slf4j
@Component
public class StartupRunner implements ApplicationRunner {

    @Value("${server.port:9527}")
    private int backendPort;

    @Value("${getjobs.local-access.dev-proxy-enabled:false}")
    private boolean devProxyEnabled;

    @Value("${getjobs.startup.auto-open:true}")
    private boolean autoOpenBrowser;

    @Value("${getjobs.startup.init-playwright:true}")
    private boolean initPlaywright;

    private static final String DEV_URL = "http://127.0.0.1:6866";

    @Autowired
    private PlaywrightManager playwrightManager;

    @Override
    public void run(ApplicationArguments args) throws Exception {
        if (autoOpenBrowser) {
            String urlToOpen = determineUrlToOpen();
            if (urlToOpen != null) {
                openBrowser(urlToOpen);
            } else {
                log.info("未找到可用的管理页面，跳过自动打开浏览器");
            }
        }

        if (!initPlaywright) {
            log.info("已按启动参数跳过自动初始化 Playwright");
            return;
        }

        // 改为后台异步预热浏览器引擎，避免同步阻塞 Spring 启动与桌面控制中心展示长达数十秒
        try {
            playwrightManager.initAsync();
        } catch (Exception e) {
            log.error("触发 Playwright 后台初始化失败: {}", e.getMessage());
        }
    }

    private String determineUrlToOpen() {
        if (devProxyEnabled) {
            return DEV_URL;
        }
        return StaticResourceConfiguration.hasEntryPoint() ? "http://127.0.0.1:" + backendPort : null;
    }

    /**
     * 打开默认浏览器
     */
    private void openBrowser(String url) {
        try {
            String os = System.getProperty("os.name").toLowerCase();
            ProcessBuilder processBuilder;

            if (os.contains("win")) {
                processBuilder = new ProcessBuilder("cmd", "/c", "start", "", url);
            } else if (os.contains("mac")) {
                processBuilder = new ProcessBuilder("open", url);
            } else if (os.contains("nix") || os.contains("nux")) {
                processBuilder = new ProcessBuilder("xdg-open", url);
            } else {
                log.warn("未知操作系统类型，无法自动打开浏览器，请手动访问: {}", url);
                return;
            }

            processBuilder.start();
            log.info("已打开浏览器: {}", url);
        } catch (IOException e) {
            log.error("打开浏览器失败: {}", e.getMessage());
            log.info("请手动访问管理页面: {}", url);
        }
    }
}
