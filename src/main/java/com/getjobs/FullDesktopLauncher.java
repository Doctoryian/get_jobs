package com.getjobs;

import com.getjobs.application.service.AccountRiskService;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.application.service.ScheduledDeliveryService;
import com.getjobs.worker.common.DeliverySafetyGuard;
import com.getjobs.worker.dto.JobProgressMessage;
import com.getjobs.worker.manager.PlaywrightManager;
import com.getjobs.worker.service.BossJobService;
import com.getjobs.worker.service.Job51JobService;
import com.getjobs.worker.service.LiepinJobService;
import com.getjobs.worker.service.ZhilianJobService;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import javax.swing.border.EmptyBorder;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.GridLayout;
import java.awt.Image;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.awt.Window;
import java.awt.datatransfer.StringSelection;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.event.WindowFocusListener;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Get Job 全功能 Windows 桌面控制中心：
 * - 单窗口秒开（<0.5s 立即显示），重复双击静默唤起已有窗口（零干扰弹窗）；
 * - 零原生 JOptionPane：关闭/退出/报错/风控人工接管全部使用与深墨绿主界面统一的自绘圆角 FlatDialog + 柔和遮罩；
 * - 自定义现代扁平托盘右键菜单 + 三态色点动态托盘图标（青绿空闲 / 橙色运行 / 红色人工接管告警）；
 * - 四平台全对称「抓岗打分」+ 顶部「全平台抓岗」一键巡航；
 * - 风控健康度实时指标（本小时/今日配额 + 待投高分计数徽章）+ AI 门槛 ±5 + 3 档节奏 + 跨平台去重；
 * - 快捷入口直达「候选总池」「AI 求职助理」「简历核对」「AI 与通知」+ 可折叠深色实时日志抽屉。
 */
public final class FullDesktopLauncher {
    private static final String APP_TITLE = "Get Job · 智能求职工作台";
    private static final int DEFAULT_PORT = 9527;
    private static final String WAKEUP_FILE = "desktop-wakeup.info";
    private static final String PREFS_FILE = "desktop-prefs.properties";
    private static final String PREF_CLOSE_ACTION = "closeAction"; // ask | tray | exit

    // 现代扁平配色规范（Teal + Deep Slate + Soft Surface，均满足 WCAG 4.5:1 对比度）
    private static final Color HEADER_START = new Color(11, 38, 35);
    private static final Color HEADER_END = new Color(19, 78, 74);
    private static final Color SURFACE_BG = new Color(244, 247, 248);
    private static final Color CARD_BG = Color.WHITE;
    private static final Color CARD_BORDER = new Color(226, 232, 240);
    private static final Color SUBTLE_ROW_BG = new Color(248, 250, 252);
    private static final Color TEXT_PRIMARY = new Color(15, 23, 42);
    private static final Color TEXT_MUTED = new Color(71, 85, 105);
    private static final Color TEAL_PRIMARY = new Color(15, 118, 100);
    private static final Color TEAL_HOVER = new Color(11, 93, 81);
    private static final Color TEAL_SOFT = new Color(240, 253, 250);
    private static final Color TEAL_BORDER = new Color(153, 246, 228);
    private static final Color ORANGE_ACCENT = new Color(234, 88, 12);
    private static final Color ORANGE_HOVER = new Color(194, 65, 12);
    private static final Color DANGER_RED = new Color(220, 38, 38);
    private static final Color DANGER_HOVER = new Color(185, 28, 28);
    private static final Color DANGER_SOFT = new Color(254, 242, 242);
    private static final Color DANGER_BORDER = new Color(252, 165, 165);
    private static final Color STATUS_GREEN_BG = new Color(220, 252, 231);
    private static final Color STATUS_GREEN_FG = new Color(21, 128, 61);
    private static final Color STATUS_ORANGE_BG = new Color(255, 237, 213);
    private static final Color STATUS_ORANGE_FG = new Color(194, 65, 12);
    private static final Color STATUS_BLUE_BG = new Color(224, 242, 254);
    private static final Color STATUS_BLUE_FG = new Color(3, 105, 161);
    private static final Color STATUS_GRAY_BG = new Color(241, 245, 249);
    private static final Color STATUS_GRAY_FG = new Color(100, 116, 139);
    private static final Color TERM_BG = new Color(15, 23, 42);
    private static final Color TERM_HEADER_BG = new Color(30, 41, 59);
    private static final Color TERM_FG = new Color(226, 232, 240);

    private FullDesktopLauncher() {}

    public static void main(String[] args) {
        boolean headless = false;
        boolean startMinimized = false;
        for (String arg : args) {
            if ("--headless".equals(arg)) {
                headless = true;
            } else if ("--minimized".equals(arg)) {
                startMinimized = true;
            } else {
                System.err.println("Unsupported argument: " + arg);
                System.exit(2);
                return;
            }
        }

        if (!headless && GraphicsEnvironment.isHeadless()) {
            System.err.println("当前 Windows 会话不可显示桌面窗口。");
            System.exit(1);
            return;
        }
        System.setProperty("java.awt.headless", Boolean.toString(headless));
        System.setProperty("awt.useSystemAAFontSettings", "on");
        System.setProperty("swing.aatext", "true");

        try {
            Path dataDir = resolveDataDir();
            Files.createDirectories(dataDir.resolve("db"));
            Files.createDirectories(dataDir.resolve("logs"));
            Files.createDirectories(dataDir.resolve("data").resolve("boss").resolve("resume"));

            SingleInstanceLock lock = SingleInstanceLock.tryAcquire(dataDir.resolve("getjob.lock"));
            if (lock == null) {
                boolean woke = tryWakeExistingInstance(dataDir);
                if (!woke && headless) {
                    System.out.println("Get Job 已在运行中。");
                }
                return;
            }

            Path installDir = resolveInstallDir();
            configurePatchrightDriver(installDir);
            ensureDatabaseFile(dataDir, installDir);

            System.setProperty("user.dir", dataDir.toAbsolutePath().normalize().toString());
            if (System.getProperty("jdk.net.unixdomain.tmpdir") == null) {
                String winRoot = System.getenv("SystemRoot");
                if (winRoot != null && !winRoot.isBlank()) {
                    System.setProperty("jdk.net.unixdomain.tmpdir", Path.of(winRoot, "Temp").toString());
                }
            }

            int port = resolvePort();
            String accessCode = resolveAccessCode(dataDir);
            URI homeUrl = URI.create("http://127.0.0.1:" + port + "/");
            String version = System.getProperty("getjobs.desktop.version", "2.6.0");

            AtomicReference<ConfigurableApplicationContext> contextRef = new AtomicReference<>();
            AtomicReference<ControlWindow> windowRef = new AtomicReference<>();
            AtomicReference<DesktopWakeupServer> wakeupRef = new AtomicReference<>();
            AtomicBoolean shuttingDown = new AtomicBoolean(false);

            Consumer<ProcessBuilder> shutdown = uninstall -> {
                if (!shuttingDown.compareAndSet(false, true)) return;
                Thread stopper = new Thread(() -> {
                    int exitCode = 0;
                    try {
                        DesktopWakeupServer ws = wakeupRef.get();
                        if (ws != null) ws.close();
                        ConfigurableApplicationContext ctx = contextRef.get();
                        stopAllRunningPlatforms(ctx);
                        if (ctx != null && ctx.isActive()) {
                            ctx.close();
                        }
                        if (uninstall != null) uninstall.start();
                    } catch (Exception failure) {
                        exitCode = 1;
                        System.err.println("Get Job shutdown failed: " + failure.getClass().getSimpleName());
                        if (uninstall != null) {
                            showError(false, "未能安全交给 Windows 卸载。请确认程序已退出后，从「设置 → 应用 → 已安装的应用」卸载 GetJob。");
                        }
                    } finally {
                        lock.close();
                        System.exit(exitCode);
                    }
                }, "getjob-shutdown");
                stopper.setDaemon(false);
                stopper.start();
            };

            if (!headless) {
                DesktopWakeupServer wakeup = DesktopWakeupServer.start(dataDir.resolve(WAKEUP_FILE), () -> {
                    ControlWindow w = windowRef.get();
                    if (w != null) {
                        SwingUtilities.invokeLater(w::bringToFrontWithHint);
                    }
                });
                wakeupRef.set(wakeup);

                boolean minimized = startMinimized;
                SwingUtilities.invokeAndWait(() -> {
                    ControlWindow win = new ControlWindow(version, homeUrl, accessCode, dataDir, installDir, shutdown);
                    win.installSystemTray();
                    windowRef.set(win);
                    if (minimized) {
                        win.startInTray();
                    } else {
                        win.showWindow();
                    }
                });
            }

            String dbUrl = "jdbc:sqlite:" + dataDir.resolve("db").resolve("getjobs.db").toAbsolutePath().normalize()
                    + "?busy_timeout=5000&foreign_keys=on&synchronous=NORMAL";

            List<String> springArgs = new ArrayList<>();
            springArgs.add("--server.address=127.0.0.1");
            springArgs.add("--server.port=" + port);
            springArgs.add("--getjobs.static.port=-1");
            // 安装版不信任启动目录里的前端文件，也不继承源码开发代理的跨端口例外。
            springArgs.add("--getjobs.static.packaged-only=true");
            springArgs.add("--getjobs.local-access.dev-proxy-enabled=false");
            springArgs.add("--spring.datasource.url=" + dbUrl);
            springArgs.add("--getjobs.local-access.code=" + accessCode);
            springArgs.add("--logging.file.name=" + dataDir.resolve("logs").resolve("get-jobs.log"));
            springArgs.add("--spring.main.headless=" + headless);
            springArgs.add("--getjobs.startup.auto-open=false");
            if (headless) {
                springArgs.add("--getjobs.startup.init-playwright=false");
            }

            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    DesktopWakeupServer ws = wakeupRef.get();
                    if (ws != null) ws.close();
                    ConfigurableApplicationContext ctx = contextRef.get();
                    stopAllRunningPlatforms(ctx);
                    if (ctx != null && ctx.isActive()) ctx.close();
                } catch (Exception ignored) {
                }
                lock.close();
            }, "getjob-shutdown-hook"));

            try {
                SpringApplication app = new SpringApplication(GetJobsApplication.class);
                app.setHeadless(headless);
                ConfigurableApplicationContext context = app.run(springArgs.toArray(String[]::new));
                contextRef.set(context);
                ControlWindow win = windowRef.get();
                if (win != null) {
                    win.onBackendReady(context);
                }
            } catch (Exception e) {
                e.printStackTrace();
                ControlWindow win = windowRef.get();
                String msg = (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                if (win != null) {
                    SwingUtilities.invokeLater(() -> win.onBackendFailed("启动本地服务失败（请检查端口 " + port + " 是否被占用）：" + msg));
                } else {
                    showError(headless, "启动 Get Job 失败：" + msg + "\n请检查端口 " + port + " 是否已被占用。");
                    lock.close();
                    System.exit(1);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
            showError(headless, "启动 Get Job 失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            System.exit(1);
        }
    }

    private static boolean tryWakeExistingInstance(Path dataDir) {
        Path infoFile = dataDir.resolve(WAKEUP_FILE);
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                if (Files.isRegularFile(infoFile)) {
                    String raw = Files.readString(infoFile, StandardCharsets.UTF_8).trim();
                    int sep = raw.indexOf(':');
                    if (sep > 0) {
                        int wakePort = Integer.parseInt(raw.substring(0, sep).trim());
                        String token = raw.substring(sep + 1).trim();
                        if (wakePort > 1024 && wakePort <= 65535 && !token.isEmpty()) {
                            try (Socket sock = new Socket()) {
                                sock.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), wakePort), 600);
                                sock.setSoTimeout(600);
                                PrintWriter out = new PrintWriter(new OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8), true);
                                out.println(token);
                                BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
                                if ("OK".equals(in.readLine())) {
                                    return true;
                                }
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            try {
                Thread.sleep(350);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return false;
    }

    private static void stopAllRunningPlatforms(ConfigurableApplicationContext ctx) {
        if (ctx == null || !ctx.isActive()) return;
        try {
            ctx.getBean(ScheduledDeliveryService.class).stopQueueAndWorkers();
            return;
        } catch (Exception ignored) {}
        try {
            BossJobService b = ctx.getBean(BossJobService.class);
            if (b.isRunning()) b.stopDelivery();
        } catch (Exception ignored) {}
        try {
            LiepinJobService l = ctx.getBean(LiepinJobService.class);
            if (l.isRunning()) l.stopDelivery();
        } catch (Exception ignored) {}
        try {
            Job51JobService j = ctx.getBean(Job51JobService.class);
            if (j.isRunning()) j.stopDelivery();
        } catch (Exception ignored) {}
        try {
            ZhilianJobService z = ctx.getBean(ZhilianJobService.class);
            if (z.isRunning()) z.stopDelivery();
        } catch (Exception ignored) {}
    }

    private static Path resolveDataDir() {
        String override = System.getenv("GETJOBS_DATA_DIR");
        if (override != null && !override.isBlank()) {
            return Path.of(override.trim()).toAbsolutePath().normalize();
        }
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isBlank() && !appData.startsWith("\\\\")) {
            return Path.of(appData, "GetJob").toAbsolutePath().normalize();
        }
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData != null && !localAppData.isBlank() && !localAppData.startsWith("\\\\")) {
            return Path.of(localAppData, "GetJobData").toAbsolutePath().normalize();
        }
        return Path.of(System.getProperty("user.home"), ".getjob").toAbsolutePath().normalize();
    }

    private static Path resolveInstallDir() {
        String explicit = System.getProperty("getjobs.app.dir");
        if (explicit != null && !explicit.isBlank()) {
            Path appDir = Path.of(explicit.trim()).toAbsolutePath().normalize();
            return "app".equalsIgnoreCase(String.valueOf(appDir.getFileName())) && appDir.getParent() != null
                    ? appDir.getParent()
                    : appDir;
        }
        String cp = System.getProperty("java.class.path", "");
        if (!cp.isBlank()) {
            String first = cp.split(java.io.File.pathSeparator)[0].trim();
            if (!first.isEmpty()) {
                Path p = Path.of(first).toAbsolutePath().normalize();
                Path dir = Files.isRegularFile(p) ? p.getParent() : p;
                if (dir != null && "app".equalsIgnoreCase(String.valueOf(dir.getFileName())) && dir.getParent() != null) {
                    return dir.getParent();
                }
                if (dir != null) return dir;
            }
        }
        return Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
    }

    private static void configurePatchrightDriver(Path installDir) {
        if (System.getProperty("playwright.cli.dir") != null) return;
        List<Path> candidates = List.of(
                installDir.resolve("patchright-driver"),
                installDir.resolve("app").resolve("patchright-driver"),
                installDir.resolve("build").resolve("patchright-driver")
        );
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate.resolve("package").resolve("cli.js"))) {
                System.setProperty("playwright.cli.dir", candidate.toAbsolutePath().normalize().toString());
                return;
            }
        }
    }

    private static void ensureDatabaseFile(Path dataDir, Path installDir) throws IOException {
        Path dbFile = dataDir.resolve("db").resolve("getjobs.db");
        if (Files.isRegularFile(dbFile) && Files.size(dbFile) > 0) {
            return;
        }
        List<Path> templates = List.of(
                installDir.resolve("app").resolve("getjobs.db.template"),
                installDir.resolve("getjobs.db.template")
        );
        for (Path tpl : templates) {
            if (Files.isRegularFile(tpl)) {
                Files.copy(tpl, dbFile, StandardCopyOption.REPLACE_EXISTING);
                return;
            }
        }
        throw new IOException("缺少初始数据库文件：" + dbFile);
    }

    private static int resolvePort() {
        String raw = System.getenv("GETJOBS_DESKTOP_PORT");
        if (raw == null || raw.isBlank()) return DEFAULT_PORT;
        int parsed = Integer.parseInt(raw.trim());
        if (parsed < 1024 || parsed > 65535) {
            throw new IllegalArgumentException("端口必须在 1024–65535 之间");
        }
        return parsed;
    }

    private static String resolveAccessCode(Path dataDir) throws IOException {
        String envCode = System.getenv("GETJOBS_LOCAL_ACCESS_CODE");
        if (envCode != null && envCode.trim().length() >= 32) {
            return envCode.trim();
        }
        Path codeFile = dataDir.resolve("local-access-code.txt");
        if (Files.isRegularFile(codeFile)) {
            String saved = Files.readString(codeFile, StandardCharsets.UTF_8).trim();
            if (saved.length() >= 32 && saved.length() <= 128 && !saved.contains(" ")) {
                return saved;
            }
        }
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        String generated = HexFormat.of().formatHex(bytes);
        Files.writeString(codeFile, generated + System.lineSeparator(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        return generated;
    }

    private static void showError(boolean headless, String message) {
        if (headless) {
            System.err.println(message);
        } else {
            Runnable r = () -> FlatDialog.show(
                    null, "Get Job 异常提醒", message, true, null,
                    new String[]{"我知道了"}, new ButtonStyle[]{ButtonStyle.DANGER}
            );
            if (SwingUtilities.isEventDispatchThread()) {
                r.run();
            } else {
                try { SwingUtilities.invokeAndWait(r); } catch (Exception ignored) { System.err.println(message); }
            }
        }
    }

    static Image createCloverIconWithDot(int size, Color dotColor) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setPaint(new GradientPaint(0, 0, new Color(20, 184, 166), size, size, new Color(13, 148, 136)));
            g.fillRoundRect(0, 0, size, size, size / 3, size / 3);
            g.setColor(Color.WHITE);
            int r = Math.max(3, size / 4);
            int c = size / 2;
            g.fillOval(c - r - 1, c - r - 1, r + 1, r + 1);
            g.fillOval(c, c - r - 1, r + 1, r + 1);
            g.fillOval(c - r - 1, c, r + 1, r + 1);
            g.fillOval(c, c, r + 1, r + 1);
            if (dotColor != null) {
                int dotD = Math.max(5, (int) Math.round(size * 0.36));
                int dx = size - dotD;
                int dy = size - dotD;
                g.setColor(Color.WHITE);
                g.fillOval(dx - 1, dy - 1, dotD + 2, dotD + 2);
                g.setColor(dotColor);
                g.fillOval(dx, dy, dotD, dotD);
            }
        } finally {
            g.dispose();
        }
        return img;
    }

    private static Image createCloverIcon(int size) {
        return createCloverIconWithDot(size, null);
    }

    private static Image createAlertIcon(int size, boolean danger) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(danger ? new Color(254, 226, 226) : new Color(204, 251, 241));
            g.fillOval(0, 0, size, size);
            g.setColor(danger ? DANGER_RED : TEAL_PRIMARY);
            g.setStroke(new BasicStroke(Math.max(2f, size / 11f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            int cx = size / 2;
            if (danger) {
                g.drawLine(cx, (int) (size * 0.28), cx, (int) (size * 0.56));
                g.fillOval(cx - 2, (int) (size * 0.67), 4, 4);
            } else {
                // 优雅的最小化/托盘电源环图标
                int r = (int) (size * 0.22);
                g.drawArc(cx - r, cx - r, r * 2, r * 2, 130, 280);
                g.drawLine(cx, (int) (size * 0.24), cx, cx);
            }
        } finally {
            g.dispose();
        }
        return img;
    }

    private static String readClosePreference(Path dataDir) {
        Path file = dataDir.resolve(PREFS_FILE);
        if (!Files.isRegularFile(file)) return "ask";
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
            String val = p.getProperty(PREF_CLOSE_ACTION, "ask").trim().toLowerCase();
            return ("tray".equals(val) || "exit".equals(val)) ? val : "ask";
        } catch (Exception ignored) {
            return "ask";
        }
    }

    private static void saveClosePreference(Path dataDir, String action) {
        Path file = dataDir.resolve(PREFS_FILE);
        Properties p = new Properties();
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) { p.load(in); } catch (Exception ignored) {}
        }
        String safe = ("tray".equals(action) || "exit".equals(action)) ? action : "ask";
        p.setProperty(PREF_CLOSE_ACTION, safe);
        try (OutputStream out = Files.newOutputStream(file)) {
            p.store(out, "Get Job Desktop Preferences");
        } catch (Exception ignored) {}
    }

    static JLabel versionBadge(String version) {
        String caption = "全功能版 v" + version + " · GitHub 手动更新";
        StatusPill badge = new StatusPill(caption);
        badge.setTone(caption, new Color(255, 255, 255, 28), new Color(204, 251, 241));
        return badge;
    }

    static List<JButton> workspaceShortcuts(Consumer<String> open) {
        List<JButton> shortcuts = new ArrayList<>();
        for (String[] target : new String[][]{
                {"查看本轮结果", "/candidates?radar=ROUND"}, {"打开待核实", "/#verify"}, {"回到今天", "/#today"}}) {
            var shortcut = new FlatButton(target[0], ButtonStyle.SECONDARY, 7, true);
            shortcut.setEnabled(false);
            shortcut.addActionListener(event -> open.accept(target[1]));
            shortcuts.add(shortcut);
        }
        return shortcuts;
    }

    record BossAvailability(boolean preview, boolean deliver, String caption, String explanation) {}

    static BossAvailability bossAvailability(Map<String, Object> risk) {
        int cards = ((Number) risk.get("remainingCardClicks")).intValue();
        int deliveries = ((Number) risk.get("remainingDeliveries")).intValue();
        boolean alert = Boolean.TRUE.equals(risk.get("activeAlert"));
        int reserve = risk.get("previewReserve") instanceof Number n ? Math.max(0, n.intValue()) : 0;
        boolean preview = !alert && cards > reserve;
        boolean deliver = !alert && cards > 0 && deliveries > 0;
        String caption = "余量：详情 " + cards + " · 沟通 " + deliveries;
        if (alert) return new BossAvailability(false, false, "需人工核实", "请先处理人工接管提醒");
        if (!preview && cards > 0) return new BossAvailability(false, deliver, caption,
                "预览与投递共用详情额度，已预留 " + reserve + " 次复核；可在候选岗位调整");
        if (deliver) return new BossAvailability(true, true, caption, "预览不发消息；自动投递会按已保存的条件发起沟通");
        long cardTime = ((Number) risk.get("cardRetryAt")).longValue();
        long deliveryTime = ((Number) risk.get("deliveryRetryAt")).longValue();
        String message = cards == 0 ? "详情额度已用完" : "投递额度已用完，仍可预览";
        var format = java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
                .withZone(java.time.ZoneId.systemDefault());
        if (cards == 0 && cardTime > 0) message += " · 预计 " + format.format(java.time.Instant.ofEpochMilli(cardTime)) + " 可看详情";
        if (deliveries == 0 && deliveryTime > 0) message += " · 预计 "
                + format.format(java.time.Instant.ofEpochMilli(Math.max(cardTime, deliveryTime))) + " 可联系";
        return new BossAvailability(preview, false, caption, message);
    }

    static String readLogTail(Path logFile, int maxLines) {
        if (logFile == null || !Files.isRegularFile(logFile)) {
            return "尚未生成日志文件，服务启动后将自动写入：" + logFile;
        }
        final long maxTailBytes = 65_536L;
        int safeMaxLines = Math.max(1, maxLines);
        try (RandomAccessFile raf = new RandomAccessFile(logFile.toFile(), "r")) {
            long len = raf.length();
            if (len <= 0L) {
                return "日志文件当前为空。";
            }
            long offset = Math.max(0L, len - maxTailBytes);
            raf.seek(offset);
            byte[] buf = new byte[(int) (len - offset)];
            raf.readFully(buf);

            int startIdx = 0;
            if (offset > 0L) {
                // 跳过被截断的 UTF-8 多字节续字节 (10xxxxxx)，杜绝出现 U+FFFD 乱码
                while (startIdx < buf.length && (buf[startIdx] & 0xC0) == 0x80) {
                    startIdx++;
                }
            }
            String chunk = new String(buf, startIdx, buf.length - startIdx, StandardCharsets.UTF_8);
            String[] rawLines = chunk.split("\\r?\\n", -1);
            int endExclusive = rawLines.length;
            if (endExclusive > 0 && rawLines[endExclusive - 1].isEmpty()) {
                endExclusive--;
            }
            if (endExclusive <= 0) {
                return "日志文件当前为空。";
            }
            int firstValidIdx = (offset > 0L && endExclusive > 1) ? 1 : 0;
            int from = Math.max(firstValidIdx, endExclusive - safeMaxLines);
            StringBuilder sb = new StringBuilder();
            for (int i = from; i < endExclusive; i++) {
                if (i > from) sb.append('\n');
                sb.append(rawLines[i]);
            }
            return sb.toString();
        } catch (Exception e) {
            return "读取日志中…（" + e.getMessage() + "）";
        }
    }

    // ==================== 同机静默唤起服务 ====================

    private static final class DesktopWakeupServer implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final Path infoFile;
        private volatile boolean running = true;

        private DesktopWakeupServer(ServerSocket serverSocket, Path infoFile, String token, Runnable onWake) {
            this.serverSocket = serverSocket;
            this.infoFile = infoFile;
            Thread listener = new Thread(() -> {
                while (running && !serverSocket.isClosed()) {
                    try (Socket client = serverSocket.accept()) {
                        client.setSoTimeout(600);
                        BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                        String line = in.readLine();
                        if (token.equals(line)) {
                            PrintWriter out = new PrintWriter(new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8), true);
                            out.println("OK");
                            onWake.run();
                        }
                    } catch (Exception ignored) {
                    }
                }
            }, "getjob-wakeup-listener");
            listener.setDaemon(true);
            listener.start();
        }

        static DesktopWakeupServer start(Path infoFile, Runnable onWake) {
            try {
                ServerSocket ss = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
                byte[] bytes = new byte[16];
                new SecureRandom().nextBytes(bytes);
                String tok = HexFormat.of().formatHex(bytes);
                Files.writeString(infoFile, ss.getLocalPort() + ":" + tok, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
                return new DesktopWakeupServer(ss, infoFile, tok, onWake);
            } catch (Exception e) {
                return null;
            }
        }

        @Override
        public void close() {
            running = false;
            try { serverSocket.close(); } catch (Exception ignored) {}
            try { Files.deleteIfExists(infoFile); } catch (Exception ignored) {}
        }
    }

    // ==================== 自定义现代扁平圆角组件 ====================

    private enum ButtonStyle {
        PRIMARY, SECONDARY, ORANGE, DANGER, DANGER_OUTLINE, HEADER_PRIMARY, HEADER_GHOST, HEADER_ORANGE, PILL_ACTIVE, PILL_IDLE
    }

    private static final class FlatButton extends JButton {
        @java.io.Serial
        private static final long serialVersionUID = -1810201987759643686L;
        private ButtonStyle style;
        private boolean hovered = false;
        private boolean pressed = false;
        private final int radius;
        private final boolean compact;

        FlatButton(String text, ButtonStyle style) {
            this(text, style, 9, false);
        }

        FlatButton(String text, ButtonStyle style, int radius) {
            this(text, style, radius, false);
        }

        FlatButton(String text, ButtonStyle style, int radius, boolean compact) {
            super(text);
            this.style = style;
            this.radius = radius;
            this.compact = compact;
            applyFont(style);
            setFocusPainted(false);
            setBorderPainted(false);
            setContentAreaFilled(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hovered = false; pressed = false; repaint(); }
                @Override public void mousePressed(MouseEvent e) { pressed = true; repaint(); }
                @Override public void mouseReleased(MouseEvent e) { pressed = false; repaint(); }
            });
        }

        private void applyFont(ButtonStyle s) {
            boolean bold = s == ButtonStyle.PRIMARY || s == ButtonStyle.HEADER_PRIMARY || s == ButtonStyle.HEADER_ORANGE
                    || s == ButtonStyle.DANGER || s == ButtonStyle.ORANGE || s == ButtonStyle.PILL_ACTIVE;
            setFont(new Font("Microsoft YaHei UI", bold ? Font.BOLD : Font.PLAIN, compact ? 11 : 12));
        }

        void setButtonStyle(ButtonStyle next) {
            if (this.style != next) {
                this.style = next;
                applyFont(next);
                repaint();
            }
        }

        @Override
        public void setEnabled(boolean b) {
            super.setEnabled(b);
            setCursor(Cursor.getPredefinedCursor(b ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
            if (!b) {
                hovered = false;
                pressed = false;
            }
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            int padX = compact ? 16 : 24;
            int minH = compact ? 25 : 31;
            int w = fm.stringWidth(getText()) + padX;
            int h = Math.max(minH, fm.getHeight() + (compact ? 8 : 13));
            return new Dimension(w, h);
        }

        @Override
        public Dimension getMaximumSize() {
            return getPreferredSize();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);

            Color bg;
            Color fg;
            Color border = null;
            if (!isEnabled()) {
                if (style == ButtonStyle.HEADER_PRIMARY || style == ButtonStyle.HEADER_GHOST || style == ButtonStyle.HEADER_ORANGE) {
                    bg = new Color(255, 255, 255, 16);
                    fg = new Color(153, 246, 228, 145);
                    border = new Color(255, 255, 255, 28);
                } else {
                    bg = new Color(241, 245, 249);
                    fg = new Color(148, 163, 184);
                    border = new Color(226, 232, 240);
                }
            } else {
                switch (style) {
                    case PRIMARY -> {
                        bg = pressed ? new Color(17, 94, 89) : (hovered ? TEAL_HOVER : TEAL_PRIMARY);
                        fg = Color.WHITE;
                    }
                    case HEADER_PRIMARY -> {
                        bg = pressed ? new Color(15, 118, 110) : (hovered ? new Color(45, 212, 191) : new Color(20, 184, 166));
                        fg = new Color(6, 29, 27);
                    }
                    case HEADER_ORANGE -> {
                        bg = pressed ? new Color(154, 52, 18) : (hovered ? new Color(251, 146, 60) : ORANGE_ACCENT);
                        fg = Color.WHITE;
                    }
                    case HEADER_GHOST -> {
                        bg = hovered ? new Color(255, 255, 255, 34) : new Color(255, 255, 255, 18);
                        fg = new Color(240, 253, 250);
                        border = new Color(255, 255, 255, 45);
                    }
                    case ORANGE -> {
                        bg = pressed ? new Color(154, 52, 18) : (hovered ? ORANGE_HOVER : ORANGE_ACCENT);
                        fg = Color.WHITE;
                    }
                    case DANGER -> {
                        bg = pressed ? new Color(153, 27, 27) : (hovered ? DANGER_HOVER : DANGER_RED);
                        fg = Color.WHITE;
                    }
                    case DANGER_OUTLINE -> {
                        bg = hovered ? new Color(254, 226, 226) : DANGER_SOFT;
                        fg = DANGER_RED;
                        border = DANGER_BORDER;
                    }
                    case PILL_ACTIVE -> {
                        bg = hovered ? TEAL_HOVER : TEAL_PRIMARY;
                        fg = Color.WHITE;
                    }
                    case PILL_IDLE -> {
                        bg = hovered ? new Color(226, 232, 240) : Color.WHITE;
                        fg = TEXT_MUTED;
                        border = new Color(203, 213, 225);
                    }
                    default -> {
                        bg = pressed ? new Color(226, 232, 240) : (hovered ? new Color(241, 245, 249) : Color.WHITE);
                        fg = TEXT_PRIMARY;
                        border = new Color(203, 213, 225);
                    }
                }
            }

            g2.setColor(bg);
            g2.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), radius, radius));
            if (border != null) {
                g2.setColor(border);
                g2.setStroke(new BasicStroke(1f));
                g2.draw(new RoundRectangle2D.Double(0.5, 0.5, getWidth() - 1, getHeight() - 1, radius, radius));
            }

            g2.setFont(getFont());
            g2.setColor(fg);
            FontMetrics fm = g2.getFontMetrics();
            int tx = (getWidth() - fm.stringWidth(getText())) / 2;
            int ty = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
            g2.drawString(getText(), tx, ty);
            if (hasFocus() && isEnabled()) {
                g2.setColor(fg);
                g2.setStroke(new BasicStroke(1.5f));
                g2.drawRoundRect(3, 3, getWidth() - 7, getHeight() - 7, radius, radius);
            }
            g2.dispose();
        }
    }

    private static class RoundedCard extends JPanel {
        @java.io.Serial
        private static final long serialVersionUID = 5192295343059572719L;
        private Color fill;
        private Color stroke;
        private final int radius;

        RoundedCard(Color fill, Color stroke, int radius) {
            this.fill = fill;
            this.stroke = stroke;
            this.radius = radius;
            setOpaque(false);
        }

        void setColors(Color fill, Color stroke) {
            this.fill = fill;
            this.stroke = stroke;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(fill);
            g2.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), radius, radius));
            if (stroke != null) {
                g2.setColor(stroke);
                g2.setStroke(new BasicStroke(1f));
                g2.draw(new RoundRectangle2D.Double(0.5, 0.5, getWidth() - 1, getHeight() - 1, radius, radius));
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }

    private static final class FlatProgressBar extends JComponent {
        @java.io.Serial
        private static final long serialVersionUID = -1538639892433537466L;
        private boolean indeterminate = true;
        private int value = 0;
        private float slidePhase = 0f;
        private Color trackColor = new Color(186, 230, 253);
        private Color fillColor = TEAL_PRIMARY;
        private final Timer animTimer;

        FlatProgressBar() {
            setOpaque(false);
            setPreferredSize(new Dimension(780, 6));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 6));
            animTimer = new Timer(35, e -> {
                if (isVisible() && indeterminate) {
                    slidePhase = (slidePhase + 0.025f) % 1.35f;
                    repaint();
                }
            });
            animTimer.start();
        }

        void setColors(Color track, Color fill) {
            this.trackColor = track;
            this.fillColor = fill;
            repaint();
        }

        void setIndeterminate(boolean ind) {
            this.indeterminate = ind;
            repaint();
        }

        void setValue(int pct) {
            this.value = Math.max(0, Math.min(100, pct));
            repaint();
        }

        void stopAnimation() {
            animTimer.stop();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth();
            int h = getHeight();
            g2.setColor(trackColor);
            g2.fill(new RoundRectangle2D.Double(0, 0, w, h, h, h));

            g2.setColor(fillColor);
            if (indeterminate) {
                double barW = Math.max(60, w * 0.28);
                double x = (slidePhase - 0.28) * w;
                double drawX = Math.max(0, x);
                double drawRight = Math.min(w, x + barW);
                if (drawRight > drawX) {
                    g2.fill(new RoundRectangle2D.Double(drawX, 0, drawRight - drawX, h, h, h));
                }
            } else if (value > 0) {
                double fillW = Math.max(h, (w * value) / 100.0);
                g2.fill(new RoundRectangle2D.Double(0, 0, Math.min(w, fillW), h, h, h));
            }
            g2.dispose();
        }
    }

    private static final class StatusPill extends JLabel {
        @java.io.Serial
        private static final long serialVersionUID = -1457710644842686371L;
        private Color bgColor = STATUS_GRAY_BG;
        private Color fgColor = STATUS_GRAY_FG;

        StatusPill(String text) {
            super(text);
            setFont(new Font("Microsoft YaHei UI", Font.BOLD, 11));
            setBorder(new EmptyBorder(3, 9, 3, 9));
            setOpaque(false);
        }

        void setTone(String text, Color bg, Color fg) {
            setText(text);
            this.bgColor = bg;
            this.fgColor = fg;
            setForeground(fg);
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(bgColor);
            g2.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), getHeight(), getHeight()));
            g2.dispose();
            setForeground(fgColor);
            super.paintComponent(g);
        }
    }

    // ==================== 自定义深墨绿圆角模态弹窗（彻底替代原生丑陋 JOptionPane） ====================

    record DialogResult(int buttonIndex, boolean checked) {}

    static final class FlatDialog {
        static JPanel buildContentPanel(
                String heading,
                String bodyText,
                boolean dangerTone,
                String checkboxText,
                String[] buttonLabels,
                ButtonStyle[] buttonStyles,
                AtomicInteger selectedOut,
                AtomicBoolean checkedOut,
                Runnable onClose,
                Window dragTarget
        ) {
            final int shadowPad = 10;
            JPanel shell = new JPanel(new BorderLayout()) {
                @Override
                protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    int w = getWidth();
                    int h = getHeight();
                    for (int i = shadowPad; i >= 1; i--) {
                        int alpha = (int) (18.0 * (shadowPad - i + 1) / shadowPad);
                        g2.setColor(new Color(15, 23, 42, alpha));
                        g2.fill(new RoundRectangle2D.Double(
                                shadowPad - i + 1, shadowPad - i + 2,
                                w - (shadowPad - i + 1) * 2, h - (shadowPad - i + 1) * 2,
                                18 + i / 2.0, 18 + i / 2.0));
                    }
                    g2.setColor(Color.WHITE);
                    g2.fill(new RoundRectangle2D.Double(shadowPad, shadowPad, w - shadowPad * 2, h - shadowPad * 2, 16, 16));
                    g2.setColor(dangerTone ? DANGER_BORDER : new Color(203, 213, 225));
                    g2.setStroke(new BasicStroke(1f));
                    g2.draw(new RoundRectangle2D.Double(shadowPad + 0.5, shadowPad + 0.5, w - shadowPad * 2 - 1, h - shadowPad * 2 - 1, 16, 16));
                    g2.dispose();
                }
            };
            shell.setOpaque(false);
            shell.setBorder(new EmptyBorder(shadowPad, shadowPad, shadowPad, shadowPad));

            // 顶部品牌细条
            JPanel topBar = new JPanel(new BorderLayout()) {
                @Override
                protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    Color c1 = dangerTone ? new Color(153, 27, 27) : HEADER_START;
                    Color c2 = dangerTone ? DANGER_RED : HEADER_END;
                    g2.setPaint(new GradientPaint(0, 0, c1, getWidth(), 0, c2));
                    g2.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight() + 14, 15, 15));
                    g2.dispose();
                }
            };
            topBar.setOpaque(false);
            topBar.setBorder(new EmptyBorder(10, 16, 10, 12));

            JPanel brand = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            brand.setOpaque(false);
            brand.add(new JLabel(new javax.swing.ImageIcon(createCloverIcon(18))));
            JLabel brandTitle = new JLabel(APP_TITLE);
            brandTitle.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 12));
            brandTitle.setForeground(new Color(240, 253, 250));
            brand.add(brandTitle);

            FlatButton closeX = new FlatButton("×", ButtonStyle.HEADER_GHOST, 7, true);
            closeX.setToolTipText("取消 (Esc)");
            closeX.addActionListener(e -> {
                selectedOut.set(-1);
                onClose.run();
            });
            topBar.add(brand, BorderLayout.WEST);
            topBar.add(closeX, BorderLayout.EAST);

            if (dragTarget != null) {
                Point dragOrigin = new Point();
                MouseAdapter dragger = new MouseAdapter() {
                    @Override public void mousePressed(MouseEvent e) { dragOrigin.setLocation(e.getPoint()); }
                    @Override public void mouseDragged(MouseEvent e) {
                        Point loc = dragTarget.getLocation();
                        dragTarget.setLocation(loc.x + e.getX() - dragOrigin.x, loc.y + e.getY() - dragOrigin.y);
                    }
                };
                topBar.addMouseListener(dragger);
                topBar.addMouseMotionListener(dragger);
            }

            // 中间内容区
            JPanel center = new JPanel(new BorderLayout(14, 0));
            center.setOpaque(false);
            center.setBorder(new EmptyBorder(20, 22, 14, 22));

            JLabel iconLbl = new JLabel(new javax.swing.ImageIcon(createAlertIcon(40, dangerTone)));
            iconLbl.setVerticalAlignment(JLabel.TOP);
            center.add(iconLbl, BorderLayout.WEST);

            JPanel textCol = new JPanel();
            textCol.setOpaque(false);
            textCol.setLayout(new BoxLayout(textCol, BoxLayout.Y_AXIS));

            JLabel headLbl = new JLabel(heading);
            headLbl.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 15));
            headLbl.setForeground(TEXT_PRIMARY);
            headLbl.setAlignmentX(0f);
            textCol.add(headLbl);
            textCol.add(Box.createVerticalStrut(7));

            String htmlBody = "<html><div style='width:340px;line-height:1.55;'>"
                    + escapeHtml(bodyText).replace("\n", "<br/>")
                    + "</div></html>";
            JLabel bodyLbl = new JLabel(htmlBody);
            bodyLbl.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 12));
            bodyLbl.setForeground(TEXT_MUTED);
            bodyLbl.setAlignmentX(0f);
            textCol.add(bodyLbl);

            if (checkboxText != null && !checkboxText.isBlank()) {
                textCol.add(Box.createVerticalStrut(12));
                JCheckBox remember = new JCheckBox(checkboxText);
                remember.setOpaque(false);
                remember.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 12));
                remember.setForeground(new Color(51, 65, 85));
                remember.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                remember.setAlignmentX(0f);
                remember.addActionListener(e -> checkedOut.set(remember.isSelected()));
                textCol.add(remember);
            }

            center.add(textCol, BorderLayout.CENTER);

            // 底部按钮行
            JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
            btnRow.setOpaque(false);
            btnRow.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(241, 245, 249)),
                    new EmptyBorder(12, 20, 14, 20)
            ));
            for (int i = 0; i < buttonLabels.length; i++) {
                final int idx = i;
                FlatButton b = new FlatButton(buttonLabels[i], buttonStyles[i], 9);
                b.addActionListener(e -> {
                    selectedOut.set(idx);
                    onClose.run();
                });
                btnRow.add(b);
            }

            shell.add(topBar, BorderLayout.NORTH);
            shell.add(center, BorderLayout.CENTER);
            shell.add(btnRow, BorderLayout.SOUTH);
            return shell;
        }

        static DialogResult show(
                JFrame owner,
                String heading,
                String bodyText,
                boolean dangerTone,
                String checkboxText,
                String[] buttonLabels,
                ButtonStyle[] buttonStyles
        ) {
            AtomicInteger selected = new AtomicInteger(-1);
            AtomicBoolean checked = new AtomicBoolean(false);
            JDialog dialog = new JDialog(owner, heading, true);
            dialog.setUndecorated(true);
            dialog.setBackground(new Color(0, 0, 0, 0));

            JPanel panel = buildContentPanel(
                    heading, bodyText, dangerTone, checkboxText,
                    buttonLabels, buttonStyles, selected, checked, dialog::dispose, dialog
            );
            dialog.setContentPane(panel);
            dialog.getRootPane().registerKeyboardAction(
                    e -> { selected.set(-1); dialog.dispose(); },
                    KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                    JComponent.WHEN_IN_FOCUSED_WINDOW
            );
            dialog.pack();
            dialog.setLocationRelativeTo(owner);

            Component prevGlass = null;
            boolean prevGlassVisible = false;
            if (owner != null && owner.isShowing()) {
                prevGlass = owner.getGlassPane();
                prevGlassVisible = prevGlass != null && prevGlass.isVisible();
                JPanel dimmer = new JPanel() {
                    @Override
                    protected void paintComponent(Graphics g) {
                        g.setColor(new Color(15, 23, 42, 82));
                        g.fillRect(0, 0, getWidth(), getHeight());
                    }
                };
                dimmer.setOpaque(false);
                owner.setGlassPane(dimmer);
                dimmer.setVisible(true);
            }
            try {
                dialog.setVisible(true);
            } finally {
                if (owner != null && prevGlass != null) {
                    owner.getGlassPane().setVisible(false);
                    owner.setGlassPane(prevGlass);
                    prevGlass.setVisible(prevGlassVisible);
                }
            }
            return new DialogResult(selected.get(), checked.get());
        }

        private static String escapeHtml(String raw) {
            if (raw == null) return "";
            return raw.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        }
    }

    // ==================== 自定义现代扁平托盘右键菜单 ====================

    private static final class FlatTrayMenu extends JDialog {
        @java.io.Serial
        private static final long serialVersionUID = 7423212550895028097L;
        private final JPanel listPanel;

        FlatTrayMenu() {
            setUndecorated(true);
            setAlwaysOnTop(true);
            setBackground(new Color(0, 0, 0, 0));

            RoundedCard card = new RoundedCard(Color.WHITE, new Color(203, 213, 225), 12);
            card.setLayout(new BorderLayout());
            card.setBorder(new EmptyBorder(6, 6, 6, 6));

            listPanel = new JPanel();
            listPanel.setOpaque(false);
            listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.Y_AXIS));
            card.add(listPanel, BorderLayout.CENTER);
            setContentPane(card);

            addWindowFocusListener(new WindowFocusListener() {
                @Override public void windowGainedFocus(WindowEvent e) {}
                @Override public void windowLostFocus(WindowEvent e) { setVisible(false); }
            });
        }

        void addItem(String label, boolean danger, boolean bold, Runnable action) {
            JPanel row = new JPanel(new BorderLayout()) {
                private boolean hover = false;
                {
                    setOpaque(false);
                    setBorder(new EmptyBorder(6, 12, 6, 14));
                    setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                    JLabel lbl = new JLabel(label);
                    lbl.setFont(new Font("Microsoft YaHei UI", bold ? Font.BOLD : Font.PLAIN, 12));
                    lbl.setForeground(danger ? DANGER_RED : TEXT_PRIMARY);
                    add(lbl, BorderLayout.WEST);
                    addMouseListener(new MouseAdapter() {
                        @Override public void mouseEntered(MouseEvent e) {
                            hover = true;
                            lbl.setForeground(danger ? DANGER_HOVER : TEAL_HOVER);
                            repaint();
                        }
                        @Override public void mouseExited(MouseEvent e) {
                            hover = false;
                            lbl.setForeground(danger ? DANGER_RED : TEXT_PRIMARY);
                            repaint();
                        }
                        @Override public void mousePressed(MouseEvent e) {
                            setVisible(false);
                            action.run();
                        }
                    });
                }
                @Override
                protected void paintComponent(Graphics g) {
                    if (hover) {
                        Graphics2D g2 = (Graphics2D) g.create();
                        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        g2.setColor(danger ? DANGER_SOFT : TEAL_SOFT);
                        g2.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), 8, 8));
                        g2.dispose();
                    }
                    super.paintComponent(g);
                }
                @Override
                public Dimension getMaximumSize() {
                    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
                }
            };
            listPanel.add(row);
        }

        void addDivider() {
            JPanel wrap = new JPanel(new BorderLayout());
            wrap.setOpaque(false);
            wrap.setBorder(new EmptyBorder(4, 8, 4, 8));
            JPanel line = new JPanel();
            line.setBackground(new Color(226, 232, 240));
            line.setPreferredSize(new Dimension(170, 1));
            wrap.add(line, BorderLayout.CENTER);
            wrap.setMaximumSize(new Dimension(Integer.MAX_VALUE, 9));
            listPanel.add(wrap);
        }

        void popupAt(int x, int y) {
            pack();
            int w = Math.max(196, getWidth());
            int h = getHeight();
            setSize(w, h);
            Dimension scr = Toolkit.getDefaultToolkit().getScreenSize();
            int px = Math.min(Math.max(8, x), scr.width - w - 12);
            int py = (y - h > 8) ? (y - h) : Math.min(y, scr.height - h - 48);
            setLocation(px, py);
            setVisible(true);
            toFront();
            requestFocus();
        }
    }

    private static final class SingleInstanceLock implements AutoCloseable {
        private final FileChannel channel;
        private final FileLock lock;

        private SingleInstanceLock(FileChannel channel, FileLock lock) {
            this.channel = channel;
            this.lock = lock;
        }

        static SingleInstanceLock tryAcquire(Path file) throws IOException {
            FileChannel ch = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock fl = ch.tryLock();
            if (fl == null) {
                ch.close();
                return null;
            }
            return new SingleInstanceLock(ch, fl);
        }

        @Override
        public void close() {
            try { if (lock != null && lock.isValid()) lock.release(); } catch (Exception ignored) {}
            try { channel.close(); } catch (Exception ignored) {}
        }
    }

    // ==================== 现代桌面控制中心主窗口（v2.3.0） ====================

    private static final class ControlWindow {
        private final JFrame frame;
        private final URI homeUrl;
        private final String accessCode;
        private final Path dataDir;
        private final Path installDir;
        private final Consumer<ProcessBuilder> shutdown;
        private final int baseWindowWidth;
        private final int baseWindowHeight;
        private static final int LOG_DRAWER_HEIGHT = 178;

        private volatile ConfigurableApplicationContext context;
        private volatile boolean backendReady = false;
        private volatile boolean shuttingDownUi = false;
        private volatile boolean browserWarmupDoneNotified = false;
        private volatile boolean anyRunningNow = false;
        private volatile int currentMinScore = 70;
        private volatile String currentPacePreset = "balanced";
        private volatile boolean currentDedupEnabled = true;
        private volatile String closePref;
        private volatile String pendingActionPlatform = null;
        private volatile String pendingActionLabel = null;
        private volatile long lastAlertIdShown = 0L;
        private boolean alertDialogShowing = false;
        private volatile String lastTrayTone = "";

        private final JLabel headerLiveLabel;
        private final FlatButton scanAllHeaderBtn;
        private final FlatButton openMainBtn;

        private final RoundedCard progressBanner;
        private final JLabel progressTextLabel;
        private final FlatProgressBar progressBar;

        private final JLabel feedbackLabel;
        private final JLabel resumeMetricValue;
        private final JLabel scheduleMetricValue;
        private final JLabel quotaMetricValue;
        private final FlatButton toggleScheduleBtn;
        private final FlatButton stopAllBtn;

        // 策略微调控件（AI 门槛 ±5 + 风控节奏 4 档 + 跨平台去重）
        private final FlatButton scoreMinusBtn;
        private final JLabel scoreValuePill;
        private final FlatButton scorePlusBtn;
        private final FlatButton paceRecoveryBtn;
        private final FlatButton paceConservativeBtn;
        private final FlatButton paceBalancedBtn;
        private final FlatButton paceFastBtn;
        private final FlatButton dedupToggleBtn;

        private final FlatButton poolBtn;
        private final List<JButton> shortcuts;
        private final FlatButton assistantBtn;
        private final FlatButton resumeBtn;
        private final FlatButton aiBtn;
        private final FlatButton copyBtn;
        private final FlatButton logToggleBtn;
        private final FlatButton dirBtn;

        // 可折叠内嵌实时日志抽屉
        private final RoundedCard logDrawer;
        private final JTextArea logTextArea;
        private final Component logDrawerSpacer;
        private boolean logDrawerOpen = false;

        private final JCheckBox autoStartBox;
        private final FlatButton closePrefCycleBtn;
        private final FlatButton trayBtn;
        private final FlatButton uninstallBtn;
        private final FlatButton quitBtn;

        private final PlatformCard bossCard;
        private final PlatformCard liepinCard;
        private final PlatformCard job51Card;
        private final PlatformCard zhilianCard;

        private final ScheduledExecutorService poller;
        private final ExecutorService actionExecutor;
        private final AtomicBoolean refreshInFlight = new AtomicBoolean(false);
        private final AtomicLong lastOpenRouteMs = new AtomicLong(0);
        private TrayIcon trayIcon;
        private FlatTrayMenu flatTrayMenu;

        ControlWindow(
                String version,
                URI homeUrl,
                String accessCode,
                Path dataDir,
                Path installDir,
                Consumer<ProcessBuilder> shutdown
        ) {
            this.homeUrl = homeUrl;
            this.accessCode = accessCode;
            this.dataDir = dataDir;
            this.installDir = installDir;
            this.shutdown = shutdown;
            this.closePref = readClosePreference(dataDir);

            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {}

            frame = new JFrame(APP_TITLE + "  v" + version);
            frame.setIconImage(createCloverIcon(32));
            frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
            frame.setResizable(false);

            JPanel container = new JPanel(new BorderLayout());
            container.setBackground(SURFACE_BG);

            // ---------- 1. 顶部深墨绿品牌状态栏 ----------
            JPanel header = new JPanel(new BorderLayout(16, 0)) {
                @Override
                protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setPaint(new GradientPaint(0, 0, HEADER_START, getWidth(), 0, HEADER_END));
                    g2.fillRect(0, 0, getWidth(), getHeight());
                    g2.dispose();
                }
            };
            header.setBorder(new EmptyBorder(15, 22, 15, 22));

            JPanel brandLeft = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
            brandLeft.setOpaque(false);
            brandLeft.add(new JLabel(new javax.swing.ImageIcon(createCloverIcon(40))));

            JPanel brandText = new JPanel();
            brandText.setOpaque(false);
            brandText.setLayout(new BoxLayout(brandText, BoxLayout.Y_AXIS));

            JPanel titleLine = new JPanel();
            titleLine.setOpaque(false);
            titleLine.setLayout(new BoxLayout(titleLine, BoxLayout.X_AXIS));
            titleLine.setAlignmentX(0f);
            JLabel appTitle = new JLabel("Get Job");
            appTitle.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 20));
            appTitle.setForeground(Color.WHITE);

            titleLine.add(appTitle);
            titleLine.add(Box.createHorizontalStrut(8));
            titleLine.add(versionBadge(version));

            headerLiveLabel = new JLabel("● 正在启动本地服务与数据库（约 5 秒），请稍候…");
            headerLiveLabel.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 12));
            headerLiveLabel.setForeground(new Color(153, 246, 228));
            headerLiveLabel.setBorder(new EmptyBorder(4, 0, 0, 0));
            headerLiveLabel.setAlignmentX(0f);

            brandText.add(titleLine);
            brandText.add(headerLiveLabel);
            brandLeft.add(brandText);

            JPanel headerActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 4));
            headerActions.setOpaque(false);
            scanAllHeaderBtn = new FlatButton("全平台预览", ButtonStyle.HEADER_GHOST, 10);
            scanAllHeaderBtn.setEnabled(false);
            scanAllHeaderBtn.setToolTipText("依次查看已登录平台的岗位并评分，不向招聘方发送消息");
            scanAllHeaderBtn.addActionListener(e -> startAllPlatformsScan());
            openMainBtn = new FlatButton("启动中…", ButtonStyle.HEADER_PRIMARY, 10);
            openMainBtn.setEnabled(false);
            openMainBtn.addActionListener(e -> openRoute("/", true));
            FlatButton headerTrayBtn = new FlatButton("收进托盘", ButtonStyle.HEADER_GHOST, 10);
            headerTrayBtn.addActionListener(e -> minimizeToTray());
            headerActions.add(scanAllHeaderBtn);
            headerActions.add(openMainBtn);
            headerActions.add(headerTrayBtn);

            header.add(brandLeft, BorderLayout.WEST);
            header.add(headerActions, BorderLayout.EAST);
            container.add(header, BorderLayout.NORTH);

            // ---------- 2. 主体内容区 ----------
            JPanel body = new JPanel();
            body.setBackground(SURFACE_BG);
            body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
            body.setBorder(new EmptyBorder(13, 20, 12, 20));

            // 2.0 实时进度引导条
            progressBanner = new RoundedCard(STATUS_BLUE_BG, new Color(125, 211, 252), 10);
            progressBanner.setLayout(new BorderLayout(0, 6));
            progressBanner.setBorder(new EmptyBorder(8, 14, 8, 14));
            progressBanner.setAlignmentX(0f);

            progressTextLabel = new JLabel("步骤 1/2：正在启动本地服务与简历数据库，请稍候约 5 秒（无需重复双击）…");
            progressTextLabel.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 12));
            progressTextLabel.setForeground(STATUS_BLUE_FG);

            progressBar = new FlatProgressBar();
            progressBar.setIndeterminate(true);
            progressBar.setColors(new Color(186, 230, 253), TEAL_PRIMARY);

            progressBanner.add(progressTextLabel, BorderLayout.CENTER);
            progressBanner.add(progressBar, BorderLayout.SOUTH);
            clampHeight(progressBanner);
            body.add(progressBanner);
            body.add(Box.createVerticalStrut(11));

            // 2.1 四大招聘平台实时状态与操作卡片（2x2 全对称，4 个平台均支持「抓岗打分」）
            JLabel secPlatforms = sectionHeading("招聘平台     预览只评分，不发消息。自动投递按已保存的条件启动；只想联系指定岗位，请选「勾选投递」。");
            body.add(secPlatforms);
            body.add(Box.createVerticalStrut(7));

            JPanel platformGrid = new JPanel(new GridLayout(2, 2, 12, 11));
            platformGrid.setOpaque(false);
            platformGrid.setAlignmentX(0f);

            bossCard = new PlatformCard("BOSS 直聘", "boss", "/boss");
            liepinCard = new PlatformCard("猎聘", "liepin", "/liepin");
            job51Card = new PlatformCard("前程无忧 (51job)", "51job", "/51job");
            zhilianCard = new PlatformCard("智联招聘", "zhilian", "/zhilian");

            platformGrid.add(bossCard);
            platformGrid.add(liepinCard);
            platformGrid.add(job51Card);
            platformGrid.add(zhilianCard);
            clampHeight(platformGrid);
            body.add(platformGrid);
            body.add(Box.createVerticalStrut(11));

            // 2.2 简历匹配 + 定时定量 + 紧急停止 + 快捷策略微调一体卡片
            RoundedCard statusCard = new RoundedCard(CARD_BG, CARD_BORDER, 12);
            statusCard.setLayout(new BorderLayout(0, 10));
            statusCard.setBorder(new EmptyBorder(12, 16, 11, 16));
            statusCard.setAlignmentX(0f);

            JPanel topMetricsRow = new JPanel(new BorderLayout(16, 0));
            topMetricsRow.setOpaque(false);

            JPanel metricsGrid = new JPanel(new GridLayout(1, 3, 14, 0));
            metricsGrid.setOpaque(false);
            resumeMetricValue = new JLabel("加载中…");
            scheduleMetricValue = new JLabel("加载中…");
            quotaMetricValue = new JLabel("加载中…");
            metricsGrid.add(metricBlock("使用的简历", resumeMetricValue));
            metricsGrid.add(metricBlock("定时计划", scheduleMetricValue));
            metricsGrid.add(metricBlock("投递用量 · 近一小时 / 今天", quotaMetricValue));

            JPanel emergencyRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 3));
            emergencyRight.setOpaque(false);
            toggleScheduleBtn = new FlatButton("开启定时", ButtonStyle.PRIMARY, 9);
            toggleScheduleBtn.setEnabled(false);
            toggleScheduleBtn.addActionListener(e -> toggleScheduleEnabled());
            stopAllBtn = new FlatButton("全部停止", ButtonStyle.DANGER, 9);
            stopAllBtn.setEnabled(false);
            stopAllBtn.addActionListener(e -> stopAllNow());
            emergencyRight.add(toggleScheduleBtn);
            emergencyRight.add(stopAllBtn);

            topMetricsRow.add(metricsGrid, BorderLayout.CENTER);
            topMetricsRow.add(emergencyRight, BorderLayout.EAST);

            // 策略微调细条（AI 门槛 ±5 + 风控节奏 3 档 + 跨平台去重开关）
            RoundedCard strategyRow = new RoundedCard(SUBTLE_ROW_BG, new Color(226, 232, 240), 9);
            strategyRow.setLayout(new BoxLayout(strategyRow, BoxLayout.X_AXIS));
            strategyRow.setBorder(new EmptyBorder(6, 12, 6, 12));

            JLabel scoreLbl = new JLabel("AI 门槛:");
            scoreLbl.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 11));
            scoreLbl.setForeground(TEXT_MUTED);
            scoreMinusBtn = new FlatButton("-5", ButtonStyle.PILL_IDLE, 7, true);
            scoreMinusBtn.setEnabled(false);
            scoreMinusBtn.addActionListener(e -> adjustMinScore(-5));
            scoreValuePill = new JLabel("70 分");
            scoreValuePill.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 12));
            scoreValuePill.setForeground(TEAL_HOVER);
            scoreValuePill.setBorder(new EmptyBorder(0, 6, 0, 6));
            scorePlusBtn = new FlatButton("+5", ButtonStyle.PILL_IDLE, 7, true);
            scorePlusBtn.setEnabled(false);
            scorePlusBtn.addActionListener(e -> adjustMinScore(5));

            JLabel sep1 = new JLabel("|");
            sep1.setForeground(new Color(203, 213, 225));
            sep1.setBorder(new EmptyBorder(0, 12, 0, 12));

            JLabel paceLbl = new JLabel("风控节奏:");
            paceLbl.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 11));
            paceLbl.setForeground(TEXT_MUTED);
            paceRecoveryBtn = new FlatButton("养号恢复期", ButtonStyle.PILL_IDLE, 7, true);
            paceRecoveryBtn.setToolTipText("25–55秒慢节奏 · 每小时详情点击≤25 · 每日≤6投 · 暂停首句发图");
            paceRecoveryBtn.setEnabled(false);
            paceRecoveryBtn.addActionListener(e -> changePacePreset("recovery"));
            paceConservativeBtn = new FlatButton("保守护号", ButtonStyle.PILL_IDLE, 7, true);
            paceConservativeBtn.setToolTipText("14–28秒随机停顿 · 详情点击≤45/时 · 投递≤12/时 · 连续异常2次熔断");
            paceConservativeBtn.setEnabled(false);
            paceConservativeBtn.addActionListener(e -> changePacePreset("conservative"));
            paceBalancedBtn = new FlatButton("标准均衡", ButtonStyle.PILL_ACTIVE, 7, true);
            paceBalancedBtn.setToolTipText("8–18秒随机停顿 · 详情点击≤70/时 · 投递≤20/时 · 连续异常3次熔断");
            paceBalancedBtn.setEnabled(false);
            paceBalancedBtn.addActionListener(e -> changePacePreset("balanced"));
            paceFastBtn = new FlatButton("高效冲刺", ButtonStyle.PILL_IDLE, 7, true);
            paceFastBtn.setToolTipText("4–10秒随机停顿 · 详情点击≤110/时 · 投递≤35/时 · 连续异常3次熔断");
            paceFastBtn.setEnabled(false);
            paceFastBtn.addActionListener(e -> changePacePreset("fast"));

            dedupToggleBtn = new FlatButton("跨平台去重: 开", ButtonStyle.PILL_ACTIVE, 7, true);
            dedupToggleBtn.setToolTipText("在某平台投过同公司同类岗位后，其余平台自动跳过不重复骚扰");
            dedupToggleBtn.setEnabled(false);
            dedupToggleBtn.addActionListener(e -> toggleCrossPlatformDedup());

            strategyRow.add(scoreLbl);
            strategyRow.add(Box.createHorizontalStrut(6));
            strategyRow.add(scoreMinusBtn);
            strategyRow.add(scoreValuePill);
            strategyRow.add(scorePlusBtn);
            strategyRow.add(sep1);
            strategyRow.add(paceLbl);
            strategyRow.add(Box.createHorizontalStrut(6));
            strategyRow.add(paceRecoveryBtn);
            strategyRow.add(Box.createHorizontalStrut(5));
            strategyRow.add(paceConservativeBtn);
            strategyRow.add(Box.createHorizontalStrut(5));
            strategyRow.add(paceBalancedBtn);
            strategyRow.add(Box.createHorizontalStrut(5));
            strategyRow.add(paceFastBtn);
            strategyRow.add(Box.createHorizontalGlue());
            strategyRow.add(dedupToggleBtn);

            statusCard.add(topMetricsRow, BorderLayout.NORTH);
            statusCard.add(strategyRow, BorderLayout.SOUTH);
            clampHeight(statusCard);
            body.add(statusCard);
            body.add(Box.createVerticalStrut(11));

            // 2.3 常用快捷功能栏
            JPanel secQuick = new JPanel();
            secQuick.setOpaque(false);
            secQuick.setAlignmentX(0f);
            secQuick.setLayout(new BoxLayout(secQuick, BoxLayout.X_AXIS));
            secQuick.add(sectionHeading("常用工具     需要解锁时，点「复制访问码」后按 Ctrl+V"));
            secQuick.add(Box.createHorizontalGlue());
            shortcuts = workspaceShortcuts(path -> openRoute(path, false));
            for (var shortcut : shortcuts) {
                secQuick.add(Box.createHorizontalStrut(6));
                secQuick.add(shortcut);
            }
            clampHeight(secQuick);
            body.add(secQuick);
            body.add(Box.createVerticalStrut(7));

            RoundedCard quickCard = new RoundedCard(CARD_BG, CARD_BORDER, 12);
            quickCard.setLayout(new BoxLayout(quickCard, BoxLayout.X_AXIS));
            quickCard.setBorder(new EmptyBorder(9, 14, 9, 14));
            quickCard.setAlignmentX(0f);

            poolBtn = new FlatButton("候选岗位 ↗", ButtonStyle.PRIMARY);
            poolBtn.setEnabled(false);
            poolBtn.setToolTipText("查看 HR 活跃记录、用工风险和筛选原因；可选 Jev 单岗复评");
            poolBtn.addActionListener(e -> openRoute("/candidates", true));
            assistantBtn = new FlatButton("AI 求职助理 ↗", ButtonStyle.SECONDARY);
            assistantBtn.setEnabled(false);
            assistantBtn.setToolTipText("单岗零编造改简历、HR 高情商 3 风格回复器、AI 模拟面试官");
            assistantBtn.addActionListener(e -> openRoute("/assistant", true));
            resumeBtn = new FlatButton("简历核对", ButtonStyle.SECONDARY);
            resumeBtn.setEnabled(false);
            resumeBtn.addActionListener(e -> openRoute("/resume-import", true));
            aiBtn = new FlatButton("AI 与通知", ButtonStyle.SECONDARY);
            aiBtn.setEnabled(false);
            aiBtn.addActionListener(e -> openRoute("/ai-config", true));
            copyBtn = new FlatButton("复制访问码", ButtonStyle.SECONDARY);
            copyBtn.addActionListener(e -> copyToClipboard(accessCode, "已复制本地访问码，在浏览器解锁框按 Ctrl+V 即可解锁（有效 12 小时）。"));
            logToggleBtn = new FlatButton("实时日志", ButtonStyle.SECONDARY);
            logToggleBtn.setToolTipText("在窗口内展开/收起实时运行日志");
            logToggleBtn.addActionListener(e -> toggleLogDrawer());
            dirBtn = new FlatButton("资料目录", ButtonStyle.SECONDARY);
            dirBtn.setToolTipText("本机资料：" + dataDir + "；个人进度和消息分类保存在原浏览器");
            dirBtn.addActionListener(e -> openDataDir());

            quickCard.add(poolBtn);
            quickCard.add(Box.createHorizontalStrut(7));
            quickCard.add(assistantBtn);
            quickCard.add(Box.createHorizontalStrut(7));
            quickCard.add(resumeBtn);
            quickCard.add(Box.createHorizontalStrut(7));
            quickCard.add(aiBtn);
            quickCard.add(Box.createHorizontalStrut(7));
            quickCard.add(copyBtn);
            quickCard.add(Box.createHorizontalStrut(7));
            quickCard.add(logToggleBtn);
            quickCard.add(Box.createHorizontalStrut(7));
            quickCard.add(dirBtn);
            quickCard.add(Box.createHorizontalGlue());
            clampHeight(quickCard);
            body.add(quickCard);

            // 2.35 可折叠内嵌深色实时日志抽屉（默认收起）
            logDrawerSpacer = Box.createVerticalStrut(10);
            logDrawerSpacer.setVisible(false);
            body.add(logDrawerSpacer);

            logDrawer = new RoundedCard(TERM_BG, new Color(51, 65, 85), 11);
            logDrawer.setLayout(new BorderLayout());
            logDrawer.setAlignmentX(0f);
            logDrawer.setPreferredSize(new Dimension(840, LOG_DRAWER_HEIGHT));
            logDrawer.setMaximumSize(new Dimension(Integer.MAX_VALUE, LOG_DRAWER_HEIGHT));
            logDrawer.setVisible(false);

            JPanel drawerHead = new JPanel(new BorderLayout());
            drawerHead.setBackground(TERM_HEADER_BG);
            drawerHead.setBorder(new EmptyBorder(6, 12, 6, 10));
            JLabel drawerTitle = new JLabel("● 实时运行日志（最近 120 行 · 自动刷新）");
            drawerTitle.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 11));
            drawerTitle.setForeground(new Color(153, 246, 228));
            JPanel drawerBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
            drawerBtns.setOpaque(false);
            FlatButton openExtLogBtn = new FlatButton("打开完整文件", ButtonStyle.HEADER_GHOST, 6, true);
            openExtLogBtn.addActionListener(e -> openLogFileExternal());
            FlatButton collapseLogBtn = new FlatButton("收起", ButtonStyle.HEADER_GHOST, 6, true);
            collapseLogBtn.addActionListener(e -> toggleLogDrawer());
            drawerBtns.add(openExtLogBtn);
            drawerBtns.add(collapseLogBtn);
            drawerHead.add(drawerTitle, BorderLayout.WEST);
            drawerHead.add(drawerBtns, BorderLayout.EAST);

            logTextArea = new JTextArea();
            logTextArea.setEditable(false);
            logTextArea.setBackground(TERM_BG);
            logTextArea.setForeground(TERM_FG);
            logTextArea.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 11));
            logTextArea.setLineWrap(true);
            logTextArea.setWrapStyleWord(false);
            logTextArea.setBorder(new EmptyBorder(6, 10, 6, 10));
            JScrollPane logScroll = new JScrollPane(logTextArea);
            logScroll.setBorder(BorderFactory.createEmptyBorder());
            logScroll.setOpaque(false);
            logScroll.getViewport().setBackground(TERM_BG);

            logDrawer.add(drawerHead, BorderLayout.NORTH);
            logDrawer.add(logScroll, BorderLayout.CENTER);
            body.add(logDrawer);

            body.add(Box.createVerticalStrut(10));

            // 2.4 实时提示条
            RoundedCard tipBar = new RoundedCard(TEAL_SOFT, TEAL_BORDER, 10);
            tipBar.setLayout(new BorderLayout());
            tipBar.setBorder(new EmptyBorder(8, 13, 8, 13));
            tipBar.setAlignmentX(0f);
            feedbackLabel = new JLabel("个人资料保存在本机。点击「资料目录」查看文件；向平台发起沟通后，请核实简历是否送达。");
            feedbackLabel.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 12));
            feedbackLabel.setForeground(new Color(17, 94, 89));
            tipBar.add(feedbackLabel, BorderLayout.CENTER);
            clampHeight(tipBar);
            body.add(tipBar);

            container.add(body, BorderLayout.CENTER);

            // ---------- 3. 底部栏（开机自启 + 关闭动作偏好 + 托盘 + 安全退出） ----------
            JPanel footer = new JPanel(new BorderLayout(12, 0));
            footer.setBackground(Color.WHITE);
            footer.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createMatteBorder(1, 0, 0, 0, CARD_BORDER),
                    new EmptyBorder(9, 20, 9, 20)
            ));

            JPanel footerLeft = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
            footerLeft.setOpaque(false);
            autoStartBox = new JCheckBox("开机自启并驻留托盘");
            autoStartBox.setOpaque(false);
            autoStartBox.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 12));
            autoStartBox.setForeground(TEXT_MUTED);
            autoStartBox.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            boolean installedExeAvailable = Files.isRegularFile(installDir.resolve("GetJob.exe"));
            autoStartBox.setEnabled(installedExeAvailable);

            closePrefCycleBtn = new FlatButton(closePrefLabel(closePref), ButtonStyle.PILL_IDLE, 7, true);
            closePrefCycleBtn.setToolTipText("点击切换点右上角 X 时的默认行为（每次询问 / 最小化到托盘 / 直接退出）");
            closePrefCycleBtn.addActionListener(e -> cycleClosePreference());
            footerLeft.add(autoStartBox);
            footerLeft.add(closePrefCycleBtn);

            JPanel footerBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
            footerBtns.setOpaque(false);
            uninstallBtn = new FlatButton("安全卸载", ButtonStyle.SECONDARY, 9);
            uninstallBtn.setEnabled(false);
            uninstallBtn.setToolTipText("仅卸载本机安装版，保留个人资料。也可退出后从 Windows 设置卸载。");
            uninstallBtn.addActionListener(e -> confirmUninstall(version));
            trayBtn = new FlatButton("最小化到托盘", ButtonStyle.SECONDARY, 9);
            trayBtn.addActionListener(e -> minimizeToTray());
            quitBtn = new FlatButton("安全退出 Get Job", ButtonStyle.DANGER_OUTLINE, 9);
            quitBtn.addActionListener(e -> confirmAndExit());
            footerBtns.add(uninstallBtn);
            footerBtns.add(trayBtn);
            footerBtns.add(quitBtn);

            footer.add(footerLeft, BorderLayout.WEST);
            footer.add(footerBtns, BorderLayout.EAST);
            container.add(footer, BorderLayout.SOUTH);

            frame.setContentPane(container);
            frame.pack();
            this.baseWindowWidth = Math.max(910, frame.getWidth());
            this.baseWindowHeight = frame.getHeight() + 6;
            frame.setMinimumSize(new Dimension(baseWindowWidth, baseWindowHeight));
            frame.setSize(new Dimension(baseWindowWidth, baseWindowHeight));
            frame.setLocationRelativeTo(null);

            frame.addWindowListener(new WindowAdapter() {
                @Override
                public void windowClosing(WindowEvent e) {
                    onCloseRequested();
                }
            });

            actionExecutor = Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "getjob-ui-action");
                t.setDaemon(true);
                return t;
            });

            if (installedExeAvailable) {
                actionExecutor.execute(() -> {
                    boolean enabled = isWindowsAutoStartEnabled();
                    SwingUtilities.invokeLater(() -> {
                        autoStartBox.setSelected(enabled);
                        autoStartBox.addActionListener(e -> toggleWindowsAutoStart(autoStartBox.isSelected()));
                    });
                });
            } else {
                autoStartBox.setToolTipText("安装版 GetJob.exe 可启用开机自启");
            }

            poller = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "getjob-ui-poller");
                t.setDaemon(true);
                return t;
            });
            poller.scheduleWithFixedDelay(this::refreshLiveStateAsync, 600, 1500, TimeUnit.MILLISECONDS);
        }

        private static String closePrefLabel(String pref) {
            return switch (pref) {
                case "tray" -> "关闭时: 最小化到托盘";
                case "exit" -> "关闭时: 直接安全退出";
                default -> "关闭时: 每次询问";
            };
        }

        private void cycleClosePreference() {
            String next = switch (closePref) {
                case "ask" -> "tray";
                case "tray" -> "exit";
                default -> "ask";
            };
            closePref = next;
            closePrefCycleBtn.setText(closePrefLabel(next));
            actionExecutor.execute(() -> saveClosePreference(dataDir, next));
            setFeedback("已更新关闭按钮默认动作：" + closePrefLabel(next));
        }

        void toggleLogDrawer() {
            logDrawerOpen = !logDrawerOpen;
            logDrawerSpacer.setVisible(logDrawerOpen);
            logDrawer.setVisible(logDrawerOpen);
            logToggleBtn.setText(logDrawerOpen ? "收起日志" : "实时日志");
            logToggleBtn.setButtonStyle(logDrawerOpen ? ButtonStyle.PILL_ACTIVE : ButtonStyle.SECONDARY);
            int targetH = baseWindowHeight + (logDrawerOpen ? (LOG_DRAWER_HEIGHT + 10) : 0);
            frame.setSize(new Dimension(baseWindowWidth, targetH));
            frame.revalidate();
            frame.repaint();
            if (logDrawerOpen) {
                refreshLogDrawerAsync();
            }
        }

        private void refreshLogDrawerAsync() {
            if (!logDrawerOpen || shuttingDownUi) return;
            Path logFile = dataDir.resolve("logs").resolve("get-jobs.log");
            actionExecutor.execute(() -> {
                String tail = readLogTail(logFile, 120);
                SwingUtilities.invokeLater(() -> {
                    if (!logDrawerOpen) return;
                    if (!tail.equals(logTextArea.getText())) {
                        logTextArea.setText(tail);
                        logTextArea.setCaretPosition(logTextArea.getDocument().getLength());
                    }
                });
            });
        }

        void onBackendReady(ConfigurableApplicationContext ctx) {
            this.context = ctx;
            this.backendReady = true;
            SwingUtilities.invokeLater(() -> {
                headerLiveLabel.setText("● 本机服务已就绪   ·   " + homeUrl.getHost() + ":" + homeUrl.getPort());
                openMainBtn.setText("打开工作台 ↗");
                openMainBtn.setEnabled(true);
                uninstallBtn.setEnabled(Files.isRegularFile(installDir.resolve("app/.package")));
                scanAllHeaderBtn.setEnabled(true);
                poolBtn.setEnabled(true);
                shortcuts.forEach(button -> button.setEnabled(true));
                assistantBtn.setEnabled(true);
                resumeBtn.setEnabled(true);
                aiBtn.setEnabled(true);
                toggleScheduleBtn.setEnabled(true);
                scoreMinusBtn.setEnabled(true);
                scorePlusBtn.setEnabled(true);
                paceRecoveryBtn.setEnabled(true);
                paceConservativeBtn.setEnabled(true);
                paceBalancedBtn.setEnabled(true);
                paceFastBtn.setEnabled(true);
                dedupToggleBtn.setEnabled(true);
                bossCard.setConfigEnabled(true);
                liepinCard.setConfigEnabled(true);
                job51Card.setConfigEnabled(true);
                zhilianCard.setConfigEnabled(true);
                setBannerState(STATUS_BLUE_BG, new Color(125, 211, 252), STATUS_BLUE_FG,
                        "步骤 2/2：本地服务已就绪，正在后台预热 4 平台浏览器（约 8–12 秒）… 您现在已可先打开网页配置",
                        true, 10);
            });
            refreshLiveState();
        }

        void onBackendFailed(String errorMsg) {
            this.backendReady = false;
            setBannerState(DANGER_SOFT, DANGER_BORDER, DANGER_RED, errorMsg, false, 0);
            headerLiveLabel.setText("× 启动失败，请查看下方提示或点击「实时日志」");
            setFeedback(errorMsg);
            openMainBtn.setText("启动失败");
            openMainBtn.setEnabled(false);
        }

        private void setBannerState(Color bg, Color border, Color fg, String text, boolean showBar, int percent) {
            progressBanner.setColors(bg, border);
            progressTextLabel.setForeground(fg);
            progressTextLabel.setText(text);
            progressBar.setVisible(showBar);
            if (showBar) {
                if (bg.equals(STATUS_ORANGE_BG)) {
                    progressBar.setColors(new Color(254, 215, 170), ORANGE_ACCENT);
                } else if (bg.equals(DANGER_SOFT)) {
                    progressBar.setColors(new Color(254, 202, 202), DANGER_RED);
                } else {
                    progressBar.setColors(new Color(186, 230, 253), TEAL_PRIMARY);
                }
                if (percent < 0) {
                    progressBar.setIndeterminate(true);
                } else {
                    progressBar.setIndeterminate(false);
                    progressBar.setValue(Math.max(0, Math.min(100, percent)));
                }
            }
            progressBanner.revalidate();
            progressBanner.repaint();
        }

        private static void clampHeight(JComponent comp) {
            Dimension pref = comp.getPreferredSize();
            comp.setMaximumSize(new Dimension(Integer.MAX_VALUE, pref.height));
        }

        private JLabel sectionHeading(String text) {
            JLabel lbl = new JLabel(text);
            lbl.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 12));
            lbl.setForeground(TEXT_MUTED);
            lbl.setAlignmentX(0f);
            return lbl;
        }

        private JPanel metricBlock(String label, JLabel valueLabel) {
            JPanel p = new JPanel();
            p.setOpaque(false);
            p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
            JLabel l = new JLabel(label);
            l.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 11));
            l.setForeground(TEXT_MUTED);
            valueLabel.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 13));
            valueLabel.setForeground(TEXT_PRIMARY);
            p.add(l);
            p.add(Box.createVerticalStrut(3));
            p.add(valueLabel);
            return p;
        }

        private final class PlatformCard extends RoundedCard {
            @java.io.Serial
            private static final long serialVersionUID = -7819639629578206813L;
            private final String key;
            private final String title;
            private final String route;
            private final StatusPill statusPill;
            private final FlatButton configBtn;
            private final FlatButton scanBtn;
            private final FlatButton selectBtn;
            private final JLabel capacity = new JLabel();
            private final FlatButton actionBtn;
            private boolean loggedIn = false;
            private boolean running = false;

            PlatformCard(String title, String key, String route) {
                super(CARD_BG, CARD_BORDER, 12);
                this.key = key;
                this.title = title;
                this.route = route;
                setLayout(new BorderLayout(0, 10));
                setBorder(new EmptyBorder(12, 15, 12, 15));

                JPanel top = new JPanel(new BorderLayout(8, 0));
                top.setOpaque(false);
                JLabel nameLbl = new JLabel(title);
                nameLbl.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 14));
                nameLbl.setForeground(TEXT_PRIMARY);
                statusPill = new StatusPill("● 等待启动…");
                statusPill.setTone("● 等待启动…", STATUS_BLUE_BG, STATUS_BLUE_FG);
                top.add(nameLbl, BorderLayout.WEST);
                capacity.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 12));
                capacity.setForeground(TEXT_MUTED);
                capacity.setHorizontalAlignment(JLabel.CENTER);
                top.add(capacity, BorderLayout.CENTER);
                top.add(statusPill, BorderLayout.EAST);

                JPanel actions = new JPanel();
                actions.setLayout(new BoxLayout(actions, BoxLayout.X_AXIS));
                actions.setOpaque(false);

                configBtn = new FlatButton("设置 ↗", ButtonStyle.SECONDARY, 8);
                configBtn.setEnabled(false);
                configBtn.addActionListener(e -> openRoute(route, true));
                actions.add(configBtn);
                actions.add(Box.createHorizontalStrut(8));

                scanBtn = new FlatButton("抓岗预览", ButtonStyle.SECONDARY, 8);
                scanBtn.setEnabled(false);
                scanBtn.setToolTipText("仅抓取 " + title + " 岗位并 AI 评分（不投递），完成后在候选总池勾选投递");
                scanBtn.addActionListener(e -> startPlatformScan(key, title));
                actions.add(scanBtn);
                actions.add(Box.createHorizontalStrut(8));

                selectBtn = new FlatButton("勾选投递 ↗", ButtonStyle.SECONDARY, 8);
                selectBtn.setEnabled(false);
                selectBtn.setToolTipText("打开该平台候选列表，核对后手动勾选；打开列表不会投递");
                selectBtn.addActionListener(e -> openRoute("/candidates?platform=" + key, true));
                actions.add(selectBtn);
                actions.add(Box.createHorizontalStrut(8));

                actionBtn = new FlatButton("等待启动…", ButtonStyle.SECONDARY, 8);
                actionBtn.setEnabled(false);
                actionBtn.addActionListener(e -> onPrimaryAction());
                actions.add(actionBtn);
                actions.add(Box.createHorizontalGlue());

                add(top, BorderLayout.NORTH);
                add(actions, BorderLayout.SOUTH);
            }

            void setConfigEnabled(boolean enabled) {
                configBtn.setEnabled(enabled);
                selectBtn.setEnabled(enabled);
            }

            void applyBossCapacity(BossAvailability state) {
                capacity.setText(state.caption());
                capacity.setToolTipText(state.explanation());
                capacity.setForeground(state.deliver() ? TEXT_MUTED : STATUS_ORANGE_FG);
                if (running || !loggedIn) return;
                if (!state.preview()) scanBtn.setEnabled(false);
                if (!state.deliver()) actionBtn.setEnabled(false);
                scanBtn.setToolTipText(state.preview() ? "只查看岗位并评分，不发送消息" : state.explanation());
                if (!state.deliver()) actionBtn.setToolTipText(state.explanation());
            }

            void updateState(
                    boolean platformReady,
                    boolean browserWarming,
                    boolean isLoggedIn,
                    boolean isRunning,
                    boolean anotherPlatformBusy,
                    String transitionText
            ) {
                this.loggedIn = isLoggedIn;
                this.running = isRunning;

                if (transitionText != null) {
                    statusPill.setTone("● " + transitionText.replace("…", ""), STATUS_ORANGE_BG, STATUS_ORANGE_FG);
                    actionBtn.setText(transitionText);
                    actionBtn.setButtonStyle(transitionText.contains("停止") ? ButtonStyle.DANGER : ButtonStyle.ORANGE);
                    actionBtn.setEnabled(false);
                    scanBtn.setEnabled(false);
                } else if (isRunning) {
                    statusPill.setTone("● 运行中", STATUS_ORANGE_BG, STATUS_ORANGE_FG);
                    actionBtn.setText("停止");
                    actionBtn.setButtonStyle(ButtonStyle.DANGER);
                    actionBtn.setEnabled(true);
                    actionBtn.setToolTipText("点击安全停止当前平台任务");
                    scanBtn.setEnabled(false);
                } else if (!platformReady && browserWarming) {
                    statusPill.setTone("● 预热中…", STATUS_BLUE_BG, STATUS_BLUE_FG);
                    actionBtn.setText("预热中…");
                    actionBtn.setButtonStyle(ButtonStyle.SECONDARY);
                    actionBtn.setEnabled(false);
                    scanBtn.setEnabled(false);
                } else if (isLoggedIn) {
                    statusPill.setTone("● 已登录", STATUS_GREEN_BG, STATUS_GREEN_FG);
                    if (anotherPlatformBusy) {
                        actionBtn.setText("等待空闲");
                        actionBtn.setButtonStyle(ButtonStyle.SECONDARY);
                        actionBtn.setEnabled(false);
                        actionBtn.setToolTipText("另一平台或队列正在使用受控浏览器，请先点击「停止」再切换");
                        scanBtn.setEnabled(false);
                    } else {
                        actionBtn.setText("自动投递");
                        actionBtn.setButtonStyle(ButtonStyle.PRIMARY);
                        actionBtn.setEnabled(true);
                        actionBtn.setToolTipText("按已保存的筛选条件和投递设置运行，会向招聘方发起操作");
                        scanBtn.setEnabled(true);
                    }
                } else {
                    statusPill.setTone("○ 未登录", STATUS_GRAY_BG, STATUS_GRAY_FG);
                    actionBtn.setText("去扫码登录");
                    actionBtn.setButtonStyle(ButtonStyle.SECONDARY);
                    actionBtn.setEnabled(backendReady);
                    actionBtn.setToolTipText("打开该平台页面进行扫码登录");
                    scanBtn.setEnabled(false);
                }
                revalidate();
                repaint();
            }

            private void onPrimaryAction() {
                if (shuttingDownUi || !backendReady) return;
                if (running) {
                    stopPlatform(key, title);
                } else if (loggedIn) {
                    startPlatform(key, title);
                } else {
                    openRoute(route, true);
                }
            }
        }

        private void refreshLiveState() {
            poller.execute(this::refreshLiveStateAsync);
        }

        private void refreshLiveStateAsync() {
            if (logDrawerOpen) {
                refreshLogDrawerAsync();
            }
            ConfigurableApplicationContext ctx = this.context;
            if (!backendReady || ctx == null || !ctx.isActive() || shuttingDownUi) return;
            if (!refreshInFlight.compareAndSet(false, true)) return;
            try {
                PlaywrightManager pm = ctx.getBean(PlaywrightManager.class);
                BossJobService bossSvc = ctx.getBean(BossJobService.class);
                LiepinJobService lpSvc = ctx.getBean(LiepinJobService.class);
                Job51JobService j51Svc = ctx.getBean(Job51JobService.class);
                ZhilianJobService zlSvc = ctx.getBean(ZhilianJobService.class);
                ScheduledDeliveryService schedSvc = ctx.getBean(ScheduledDeliveryService.class);

                boolean warming = pm.isInitializing();
                int doneSteps = pm.getInitDoneSteps();
                int totalSteps = Math.max(1, pm.getInitTotalSteps());
                String stageText = pm.getInitStageText();
                String initErr = pm.getInitError();

                boolean bReady = pm.isPlatformReady("boss") || pm.isInitialized();
                boolean lReady = pm.isPlatformReady("liepin") || pm.isInitialized();
                boolean jReady = pm.isPlatformReady("51job") || pm.isInitialized();
                boolean zReady = pm.isPlatformReady("zhilian") || pm.isInitialized();

                boolean bLogin = pm.isLoggedIn("boss");
                boolean lLogin = pm.isLoggedIn("liepin");
                boolean jLogin = pm.isLoggedIn("51job");
                boolean zLogin = pm.isLoggedIn("zhilian");

                boolean bRun = bossSvc.isRunning();
                boolean lRun = lpSvc.isRunning();
                boolean jRun = j51Svc.isRunning();
                boolean zRun = zlSvc.isRunning();
                boolean queueRun = schedSvc.isQueueRunning();
                String queueLbl = schedSvc.getActiveQueueLabel();
                boolean anyRun = bRun || lRun || jRun || zRun || queueRun;
                this.anyRunningNow = anyRun;

                String pendingKey = this.pendingActionPlatform;
                String pendingLbl = this.pendingActionLabel;
                if (pendingKey != null) {
                    boolean keyRunning = switch (pendingKey) {
                        case "boss" -> bRun;
                        case "liepin" -> lRun;
                        case "51job" -> jRun;
                        case "zhilian" -> zRun;
                        case "ALL_SCAN" -> anyRun;
                        default -> false;
                    };
                    if ("ALL_STOP".equals(pendingKey) && !anyRun) {
                        this.pendingActionPlatform = null;
                        this.pendingActionLabel = null;
                        pendingKey = null;
                        pendingLbl = null;
                    } else if (pendingLbl != null && pendingLbl.contains("停止") && !keyRunning) {
                        this.pendingActionPlatform = null;
                        this.pendingActionLabel = null;
                        pendingKey = null;
                        pendingLbl = null;
                    } else if (pendingLbl != null && (pendingLbl.contains("启动") || pendingLbl.contains("打分")) && keyRunning) {
                        this.pendingActionPlatform = null;
                        this.pendingActionLabel = null;
                        pendingKey = null;
                        pendingLbl = null;
                    }
                }

                ResumeMatchService matchSvc = ctx.getBean(ResumeMatchService.class);
                Map<String, Object> prof = matchSvc.getProfile();
                String boundId = String.valueOf(prof.getOrDefault("boundVersionId", ""));
                int minScore = (prof.get("minScore") instanceof Number n) ? n.intValue() : 70;
                String pace = String.valueOf(prof.getOrDefault("pacePreset", "balanced"));
                boolean autoRoute = !Boolean.FALSE.equals(prof.get("autoRouteResume"));
                boolean dedup = !Boolean.FALSE.equals(prof.get("crossPlatformDedup"));
                this.currentMinScore = minScore;
                this.currentPacePreset = pace;
                this.currentDedupEnabled = dedup;

                int verCount = 0;
                String label = "AI 简历简介";
                if (prof.get("versions") instanceof List<?> vers) {
                    verCount = vers.size();
                    for (Object o : vers) {
                        if (o instanceof Map<?, ?> m && boundId.equals(String.valueOf(m.get("id")))) {
                            label = String.valueOf(m.get("label"));
                            break;
                        }
                    }
                }
                final String boundLabel = label;
                String resumeText = (autoRoute && verCount >= 2) ? ("自动路由 (" + verCount + "份简历)") : boundLabel;

                Map<String, Object> sched = schedSvc.getStatusMap();
                boolean enabled = Boolean.TRUE.equals(sched.get("enabled"));
                String timesText = String.valueOf(sched.getOrDefault("timesText", "09:30"));
                String modeStr = "deliver".equals(sched.get("mode")) ? "自动投递" : "仅预览";
                int todayCount = (sched.get("todayDeliveredCount") instanceof Number n) ? n.intValue() : 0;
                int dailyLimit = (sched.get("dailyLimit") instanceof Number n) ? n.intValue() : 15;
                int pendingHigh = (prof.get("pendingHighScoreCount") instanceof Number n) ? n.intValue() : 0;
                String schedText = enabled ? (timesText + " · " + modeStr) : "未开启 · " + modeStr;

                AccountRiskService riskSvc = ctx.getBean(AccountRiskService.class);
                int hourlyLimit = DeliverySafetyGuard.PacePreset.parse(pace).maxPerHour;
                Map<String, Object> risk = riskSvc.buildStatusSnapshot(todayCount, dailyLimit, hourlyLimit, pendingHigh, pace);
                String healthLevel = String.valueOf(risk.getOrDefault("healthLevel", "healthy"));
                risk.put("previewReserve", prof.getOrDefault("previewReserve", 0));
                BossAvailability availability = bossAvailability(risk);
                var lastBossRun = bossSvc.lastRun();
                int hourlyCount = (risk.get("hourlyCount") instanceof Number n) ? n.intValue() : 0;
                boolean hasAlert = Boolean.TRUE.equals(risk.get("activeAlert"));
                long alertId = (risk.get("alertId") instanceof Number n) ? n.longValue() : 0L;
                String alertPlatform = String.valueOf(risk.getOrDefault("alertPlatform", ""));
                String alertReason = String.valueOf(risk.getOrDefault("alertReason", ""));
                String alertAt = String.valueOf(risk.getOrDefault("alertAt", ""));

                String quotaText = hourlyCount + " / " + hourlyLimit + "     ·     " + todayCount + " / " + dailyLimit;

                final String finalPendingKey = pendingKey;
                final String finalPendingLbl = pendingLbl;
                String activeName = (queueRun && queueLbl != null && !queueLbl.isBlank())
                        ? queueLbl
                        : (bRun ? "BOSS 直聘" : (lRun ? "猎聘" : (jRun ? "前程无忧" : (zRun ? "智联招聘" : "队列任务"))));
                boolean anyLoggedIn = bLogin || lLogin || jLogin || zLogin;

                SwingUtilities.invokeLater(() -> {
                    if (shuttingDownUi) return;
                    boolean busyLock = anyRun || finalPendingKey != null;
                    bossCard.updateState(bReady, warming, bLogin, bRun, busyLock && !bRun,
                            "boss".equals(finalPendingKey) ? finalPendingLbl : null);
                    bossCard.applyBossCapacity(availability);
                    liepinCard.updateState(lReady, warming, lLogin, lRun, busyLock && !lRun,
                            "liepin".equals(finalPendingKey) ? finalPendingLbl : null);
                    job51Card.updateState(jReady, warming, jLogin, jRun, busyLock && !jRun,
                            "51job".equals(finalPendingKey) ? finalPendingLbl : null);
                    zhilianCard.updateState(zReady, warming, zLogin, zRun, busyLock && !zRun,
                            "zhilian".equals(finalPendingKey) ? finalPendingLbl : null);

                    scanAllHeaderBtn.setEnabled(!busyLock && !warming && anyLoggedIn
                            && (availability.preview() || lLogin || jLogin || zLogin));
                    stopAllBtn.setEnabled(anyRun && !"ALL_STOP".equals(finalPendingKey));
                    stopAllBtn.setText("ALL_STOP".equals(finalPendingKey) ? "停止中…" : "全部停止");

                    resumeMetricValue.setText(resumeText);
                    resumeMetricValue.setToolTipText("默认绑定：" + boundLabel + "（多简历自动路由：" + (autoRoute ? "开启" : "关闭") + "）");
                    scheduleMetricValue.setText(schedText);
                    scheduleMetricValue.setForeground(enabled ? STATUS_GREEN_FG : TEXT_MUTED);
                    quotaMetricValue.setText(quotaText);
                    quotaMetricValue.setForeground("alert".equals(healthLevel) ? DANGER_RED
                            : ("caution".equals(healthLevel) ? ORANGE_ACCENT : STATUS_GREEN_FG));
                    quotaMetricValue.setToolTipText(String.valueOf(risk.getOrDefault("healthSummary", "")));
                    poolBtn.setText(pendingHigh > 0 ? ("候选岗位 (" + pendingHigh + ") ↗") : "候选岗位 ↗");
                    progressTextLabel.setToolTipText(lastBossRun == null ? null : lastBossRun.summary());

                    toggleScheduleBtn.setText(enabled ? "暂停定时" : "开启定时");
                    toggleScheduleBtn.setButtonStyle(enabled ? ButtonStyle.SECONDARY : ButtonStyle.PRIMARY);
                    toggleScheduleBtn.setEnabled(true);

                    scoreValuePill.setText(minScore + " 分");
                    paceRecoveryBtn.setButtonStyle("recovery".equals(pace) ? ButtonStyle.PILL_ACTIVE : ButtonStyle.PILL_IDLE);
                    paceConservativeBtn.setButtonStyle("conservative".equals(pace) ? ButtonStyle.PILL_ACTIVE : ButtonStyle.PILL_IDLE);
                    paceBalancedBtn.setButtonStyle("balanced".equals(pace) ? ButtonStyle.PILL_ACTIVE : ButtonStyle.PILL_IDLE);
                    paceFastBtn.setButtonStyle("fast".equals(pace) ? ButtonStyle.PILL_ACTIVE : ButtonStyle.PILL_IDLE);
                    dedupToggleBtn.setText(dedup ? "跨平台去重: 开" : "跨平台去重: 关");
                    dedupToggleBtn.setButtonStyle(dedup ? ButtonStyle.PILL_ACTIVE : ButtonStyle.PILL_IDLE);

                    updateTrayIconTone(hasAlert ? "alert" : (anyRun ? "running" : "idle"));

                    if (hasAlert) {
                        setBannerState(DANGER_SOFT, DANGER_BORDER, DANGER_RED,
                                "● 需人工接管（" + alertPlatform + "）：" + alertReason,
                                false, 0);
                        if (alertId > 0 && alertId != lastAlertIdShown && !alertDialogShowing) {
                            lastAlertIdShown = alertId;
                            showHumanTakeoverAlertDialog(alertPlatform, alertReason, alertAt);
                        }
                    } else if (finalPendingKey != null) {
                        setBannerState(STATUS_ORANGE_BG, new Color(253, 186, 116), STATUS_ORANGE_FG,
                                "正在处理操作（" + (finalPendingLbl == null ? "请稍候" : finalPendingLbl) + "），通常 1–3 秒完成，请勿重复点击…",
                                true, -1);
                    } else if (anyRun) {
                        setBannerState(STATUS_ORANGE_BG, new Color(253, 186, 116), STATUS_ORANGE_FG,
                                "运行中：" + activeName + "（已锁定其他平台防浏览器冲突，随时可点「停止」或「全部停止」）",
                                true, -1);
                    } else if (warming) {
                        int pct = Math.min(95, Math.max(12, (doneSteps * 100) / totalSteps));
                        setBannerState(STATUS_BLUE_BG, new Color(125, 211, 252), STATUS_BLUE_FG,
                                "步骤 2/2：本地服务已就绪 · " + stageText + "（已变绿的平台现在即可点击）",
                                true, pct);
                    } else if (initErr != null && !initErr.isBlank()) {
                        setBannerState(DANGER_SOFT, DANGER_BORDER, DANGER_RED,
                                "浏览器引擎预热提醒：" + initErr + "（点击平台操作时会自动重试）",
                                false, 0);
                    } else {
                        String readyMsg = pendingHigh > 0 ? "有 " + pendingHigh + " 个达标候选，打开「候选岗位」核对后勾选投递。"
                                : "先登录招聘平台，再用「抓岗预览」查看岗位。预览不会发出消息。";
                        if (!availability.deliver()) {
                            setBannerState(STATUS_ORANGE_BG, new Color(253, 186, 116), STATUS_ORANGE_FG,
                                    "BOSS · " + availability.explanation(), false, 0);
                        } else if (lastBossRun != null) {
                            String summary = "上次 BOSS " + lastBossRun.brief();
                            boolean paused = lastBossRun.stopReason() != null;
                            setBannerState(paused ? STATUS_ORANGE_BG : TEAL_SOFT, paused ? new Color(253, 186, 116) : TEAL_BORDER,
                                    paused ? STATUS_ORANGE_FG : TEAL_HOVER, summary, false, 100);
                        } else {
                            setBannerState(TEAL_SOFT, TEAL_BORDER, TEAL_HOVER, readyMsg, false, 100);
                        }
                        if (!browserWarmupDoneNotified) {
                            browserWarmupDoneNotified = true;
                            if (frame.isVisible()) {
                                frame.toFront();
                            }
                        }
                    }
                });
            } catch (Exception failure) {
                SwingUtilities.invokeLater(() -> {
                    if (!shuttingDownUi) setFeedback("状态刷新失败，显示上一次结果。请检查本机服务后重试。");
                });
            } finally {
                refreshInFlight.set(false);
            }
        }

        private void adjustMinScore(int delta) {
            ConfigurableApplicationContext ctx = this.context;
            if (ctx == null || !backendReady) return;
            int next = Math.max(40, Math.min(95, currentMinScore + delta));
            scoreValuePill.setText(next + " 分");
            actionExecutor.execute(() -> {
                try {
                    ctx.getBean(ResumeMatchService.class).updateSettings(null, next, null, null, null);
                    SwingUtilities.invokeLater(() -> setFeedback("AI 最低匹配分门槛已调整为 ≥" + next + " 分（四平台即时生效）。"));
                } catch (Exception e) {
                    SwingUtilities.invokeLater(() -> setFeedback("更新 AI 门槛失败：" + e.getMessage()));
                } finally {
                    refreshLiveState();
                }
            });
        }

        private void changePacePreset(String preset) {
            ConfigurableApplicationContext ctx = this.context;
            if (ctx == null || !backendReady) return;
            actionExecutor.execute(() -> {
                try {
                    ctx.getBean(ResumeMatchService.class).updateSettings(null, null, preset, null, null);
                    String label = switch (preset) {
                        case "recovery" -> "养号恢复期（25–55s / 详情≤25次/时 / 暂停首句发图）";
                        case "conservative" -> "保守护号（14–28s / 详情≤45次/时 / 12条每小时）";
                        case "fast" -> "高效冲刺（4–10s / 详情≤110次/时 / 35条每小时）";
                        default -> "标准均衡（8–18s / 详情≤70次/时 / 20条每小时）";
                    };
                    SwingUtilities.invokeLater(() -> setFeedback("风控节奏已切换为：" + label));
                } catch (Exception e) {
                    SwingUtilities.invokeLater(() -> setFeedback("切换风控节奏失败：" + e.getMessage()));
                } finally {
                    refreshLiveState();
                }
            });
        }

        private void toggleCrossPlatformDedup() {
            ConfigurableApplicationContext ctx = this.context;
            if (ctx == null || !backendReady) return;
            boolean next = !currentDedupEnabled;
            actionExecutor.execute(() -> {
                try {
                    ctx.getBean(ResumeMatchService.class).updateSettings(null, null, null, null, next);
                    SwingUtilities.invokeLater(() -> setFeedback(next
                            ? "已开启跨平台去重（同一公司同类岗位在任一平台投过，其余平台自动跳过）。"
                            : "已关闭跨平台去重。"));
                } catch (Exception e) {
                    SwingUtilities.invokeLater(() -> setFeedback("更新跨平台去重开关失败：" + e.getMessage()));
                } finally {
                    refreshLiveState();
                }
            });
        }

        private void startAllPlatformsScan() {
            ConfigurableApplicationContext ctx = this.context;
            if (ctx == null || !backendReady || pendingActionPlatform != null) return;
            pendingActionPlatform = "ALL_SCAN";
            pendingActionLabel = "启动全平台抓岗…";
            setBannerState(STATUS_ORANGE_BG, new Color(253, 186, 116), STATUS_ORANGE_FG,
                    "正在按顺序抓岗预览。仅评分，不向招聘方发消息。", true, -1);
            setFeedback("可点击「实时日志」或「候选岗位」查看运行结果。");
            actionExecutor.execute(() -> {
                boolean started = ctx.getBean(ScheduledDeliveryService.class).startQueueRun(
                        "scan",
                        List.of("boss", "liepin", "51job", "zhilian"),
                        null,
                        20,
                        "桌面一键全平台抓岗",
                        msg -> SwingUtilities.invokeLater(() -> setFeedback(msg))
                );
                if (!started) {
                    pendingActionPlatform = null;
                    pendingActionLabel = null;
                    SwingUtilities.invokeLater(() -> setFeedback("当前已有任务运行中，请先停止后再启动全平台抓岗。"));
                }
                refreshLiveState();
            });
        }

        private void startBossTask(ConfigurableApplicationContext ctx, boolean preview, Consumer<JobProgressMessage> callback) {
            try {
                if (!ctx.getBean(BossJobService.class).startAsync(preview, preview ? 20 : null, null, callback)) {
                    setFeedback("已有 BOSS 任务或工作台正在退出，本次未启动。");
                }
            } catch (RuntimeException failure) {
                setFeedback("BOSS 任务未能启动，请检查本机服务后重试。");
            } finally {
                pendingActionPlatform = null;
                pendingActionLabel = null;
                refreshLiveState();
            }
        }

        private void startPlatformScan(String key, String label) {
            ConfigurableApplicationContext ctx = this.context;
            if (ctx == null || !backendReady || pendingActionPlatform != null) return;
            pendingActionPlatform = key;
            pendingActionLabel = "打分中…";
            setBannerState(STATUS_ORANGE_BG, new Color(253, 186, 116), STATUS_ORANGE_FG,
                    "正在启动 " + label + " 抓岗与 AI 打分（仅预览不投递），期间请勿重复点击…", true, -1);
            setFeedback("正在启动 " + label + " 抓岗打分，完成后可在「候选总池与漏斗 ↗」或平台页勾选投递。");
            Consumer<JobProgressMessage> cb = msg -> SwingUtilities.invokeLater(() -> setFeedback("[" + label + " 抓岗] " + msg.getMessage()));
            if ("boss".equals(key)) {
                startBossTask(ctx, true, cb);
                return;
            }
            CompletableFuture.runAsync(() -> {
                try {
                    switch (key) {
                        case "liepin" -> ctx.getBean(LiepinJobService.class).executeScan(20, cb);
                        case "51job" -> ctx.getBean(Job51JobService.class).executeScan(20, cb);
                        case "zhilian" -> ctx.getBean(ZhilianJobService.class).executeScan(20, cb);
                        default -> {}
                    }
                } finally {
                    if (key.equals(pendingActionPlatform)) {
                        pendingActionPlatform = null;
                        pendingActionLabel = null;
                    }
                    refreshLiveState();
                }
            }, actionExecutor);
            refreshLiveState();
        }

        private void startPlatform(String key, String label) {
            ConfigurableApplicationContext ctx = this.context;
            if (ctx == null || !backendReady || pendingActionPlatform != null) return;
            pendingActionPlatform = key;
            pendingActionLabel = "启动中…";
            setBannerState(STATUS_ORANGE_BG, new Color(253, 186, 116), STATUS_ORANGE_FG,
                    "正在按已保存的条件启动 " + label + " 自动投递，请稍候…", true, -1);
            setFeedback("正在启动 " + label + " 自动投递，其他平台已自动锁定防冲突。");
            Consumer<JobProgressMessage> cb = msg -> SwingUtilities.invokeLater(() -> setFeedback("[" + label + "] " + msg.getMessage()));
            if ("boss".equals(key)) {
                startBossTask(ctx, false, cb);
                return;
            }
            CompletableFuture.runAsync(() -> {
                try {
                    switch (key) {
                        case "liepin" -> ctx.getBean(LiepinJobService.class).executeDelivery(cb);
                        case "51job" -> ctx.getBean(Job51JobService.class).executeDelivery(cb);
                        case "zhilian" -> ctx.getBean(ZhilianJobService.class).executeDelivery(cb);
                        default -> {}
                    }
                } finally {
                    if (key.equals(pendingActionPlatform)) {
                        pendingActionPlatform = null;
                        pendingActionLabel = null;
                    }
                    refreshLiveState();
                }
            }, actionExecutor);
            refreshLiveState();
        }

        private void stopPlatform(String key, String label) {
            ConfigurableApplicationContext ctx = this.context;
            if (ctx == null || !backendReady) return;
            pendingActionPlatform = key;
            pendingActionLabel = "停止中…";
            setBannerState(STATUS_ORANGE_BG, new Color(253, 186, 116), STATUS_ORANGE_FG,
                    "正在安全停止 " + label + "（等待当前一步结束，通常 1–3 秒），请稍候勿重复点击…", true, -1);
            setFeedback("已向 " + label + " 发送安全停止指令。");
            actionExecutor.execute(() -> {
                try {
                    switch (key) {
                        case "boss" -> ctx.getBean(BossJobService.class).stopDelivery();
                        case "liepin" -> ctx.getBean(LiepinJobService.class).stopDelivery();
                        case "51job" -> ctx.getBean(Job51JobService.class).stopDelivery();
                        case "zhilian" -> ctx.getBean(ZhilianJobService.class).stopDelivery();
                        default -> {}
                    }
                } catch (Exception ignored) {
                } finally {
                    refreshLiveState();
                }
            });
            refreshLiveState();
        }

        private void stopAllNow() {
            ConfigurableApplicationContext ctx = this.context;
            if (ctx == null || !backendReady) return;
            pendingActionPlatform = "ALL_STOP";
            pendingActionLabel = "停止中…";
            stopAllBtn.setEnabled(false);
            stopAllBtn.setText("停止中…");
            setBannerState(STATUS_ORANGE_BG, new Color(253, 186, 116), STATUS_ORANGE_FG,
                    "正在向队列与所有运行中平台发送紧急停止指令（通常 1–3 秒），请稍候…", true, -1);
            setFeedback("已发送全部停止指令！");
            actionExecutor.execute(() -> {
                stopAllRunningPlatforms(ctx);
                refreshLiveState();
            });
        }

        private void toggleScheduleEnabled() {
            ConfigurableApplicationContext ctx = this.context;
            if (ctx == null || !backendReady) return;
            toggleScheduleBtn.setEnabled(false);
            toggleScheduleBtn.setText("保存中…");
            actionExecutor.execute(() -> {
                try {
                    ScheduledDeliveryService schedSvc = ctx.getBean(ScheduledDeliveryService.class);
                    boolean current = schedSvc.loadConfig().enabled();
                    schedSvc.updateSchedule(!current, null, null, null, null, null);
                    SwingUtilities.invokeLater(() -> setFeedback(!current
                            ? "已开启每日定时定量任务！保持 Get Job 最小化在托盘即可每天按点自动运行。"
                            : "已暂停每日定时定量任务。"));
                } catch (Exception e) {
                    SwingUtilities.invokeLater(() -> setFeedback("切换定时任务状态失败：" + e.getMessage()));
                } finally {
                    refreshLiveState();
                }
            });
        }

        private boolean isWindowsAutoStartEnabled() {
            try {
                Process p = new ProcessBuilder("reg", "query",
                        "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run", "/v", "GetJob")
                        .redirectErrorStream(true).start();
                return p.waitFor() == 0;
            } catch (Exception e) {
                return false;
            }
        }

        private void toggleWindowsAutoStart(boolean enable) {
            autoStartBox.setEnabled(false);
            setFeedback(enable ? "正在写入 Windows 开机自启配置…" : "正在取消 Windows 开机自启配置…");
            actionExecutor.execute(() -> {
                int rc = -1;
                String err = null;
                try {
                    Path exe = installDir.resolve("GetJob.exe").toAbsolutePath().normalize();
                    Process p;
                    if (enable) {
                        String cmd = "\"" + exe + "\" --minimized";
                        p = new ProcessBuilder("reg", "add",
                                "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run",
                                "/v", "GetJob", "/t", "REG_SZ", "/d", cmd, "/f")
                                .redirectErrorStream(true).start();
                    } else {
                        p = new ProcessBuilder("reg", "delete",
                                "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run",
                                "/v", "GetJob", "/f")
                                .redirectErrorStream(true).start();
                    }
                    rc = p.waitFor();
                } catch (Exception e) {
                    err = e.getMessage();
                }
                final int finalRc = rc;
                final String finalErr = err;
                SwingUtilities.invokeLater(() -> {
                    autoStartBox.setEnabled(true);
                    if (finalErr != null) {
                        autoStartBox.setSelected(!enable);
                        setFeedback("更新开机自启失败：" + finalErr);
                    } else if (finalRc == 0) {
                        setFeedback(enable ? "已开启开机自启（开机后静默驻留托盘并按点执行定时任务）。" : "已关闭开机自启。");
                    } else {
                        autoStartBox.setSelected(!enable);
                        setFeedback("更新开机自启失败（退出码 " + finalRc + "）。");
                    }
                });
            });
        }

        void showWindow() {
            frame.setVisible(true);
            frame.setExtendedState(JFrame.NORMAL);
            frame.toFront();
            frame.requestFocus();
            refreshLiveState();
        }

        void bringToFrontWithHint() {
            showWindow();
            setFeedback("Get Job 已在运行中，已为您唤起当前控制中心（无需重复双击图标）。");
        }

        void startInTray() {
            refreshLiveState();
            if (trayIcon != null) {
                frame.setVisible(false);
            } else {
                showWindow();
            }
        }

        private void setFeedback(String text) {
            feedbackLabel.setText(text);
            feedbackLabel.setToolTipText(text);
        }

        private void updateTrayIconTone(String tone) {
            if (trayIcon == null || tone.equals(lastTrayTone)) return;
            lastTrayTone = tone;
            Color dot = switch (tone) {
                case "alert" -> DANGER_RED;
                case "running" -> ORANGE_ACCENT;
                default -> new Color(16, 185, 129);
            };
            String tip = switch (tone) {
                case "alert" -> APP_TITLE + "（需人工接管验证）";
                case "running" -> APP_TITLE + "（抓岗/投递运行中）";
                default -> APP_TITLE + "（风控健康 · 就绪）";
            };
            trayIcon.setImage(createCloverIconWithDot(16, dot));
            trayIcon.setToolTip(tip);
        }

        private void showHumanTakeoverAlertDialog(String platform, String reason, String alertAt) {
            if (shuttingDownUi || alertDialogShowing) return;
            alertDialogShowing = true;
            try {
                if (trayIcon != null) {
                    trayIcon.displayMessage(
                            "Get Job 需人工接管 · " + platform,
                            reason + "（系统绝不会自动绕过验证码）",
                            TrayIcon.MessageType.WARNING
                    );
                }
                if (!frame.isVisible()) {
                    frame.setVisible(true);
                    frame.setExtendedState(JFrame.NORMAL);
                }
                frame.toFront();
                String body = "触发平台：" + platform + "\n触发时间：" + alertAt
                        + "\n原因：" + reason
                        + "\n\n为保护账号安全，Get Job 已立刻暂停当前任务且绝不会自动绕过验证码。\n请在本机受控浏览器中手动完成验证或重新登录后，点击下方「已手动处理，解除暂停」。";
                DialogResult res = FlatDialog.show(
                        frame,
                        "检测到安全验证 · 需人工接管",
                        body,
                        true,
                        null,
                        new String[]{"稍后处理", "打开候选总池 ↗", "已手动处理，解除暂停"},
                        new ButtonStyle[]{ButtonStyle.SECONDARY, ButtonStyle.ORANGE, ButtonStyle.PRIMARY}
                );
                if (res.buttonIndex() == 1) {
                    openRoute("/candidates", true);
                } else if (res.buttonIndex() == 2) {
                    ConfigurableApplicationContext ctx = this.context;
                    if (ctx != null && backendReady) {
                        actionExecutor.execute(() -> {
                            try {
                                ctx.getBean(AccountRiskService.class).acknowledgeAlert();
                                SwingUtilities.invokeLater(() -> setFeedback("已解除人工接管告警，可恢复抓岗与投递任务。"));
                            } finally {
                                refreshLiveState();
                            }
                        });
                    }
                }
            } finally {
                alertDialogShowing = false;
            }
        }

        private void installSystemTray() {
            if (!SystemTray.isSupported()) return;
            try {
                TrayIcon icon = new TrayIcon(createCloverIconWithDot(16, new Color(16, 185, 129)), APP_TITLE);
                icon.setImageAutoSize(true);
                flatTrayMenu = new FlatTrayMenu();
                flatTrayMenu.addItem("显示桌面控制中心", false, true, this::showWindow);
                flatTrayMenu.addItem("打开候选总池与漏斗 ↗", false, false, () -> openRoute("/candidates", true));
                flatTrayMenu.addItem("打开 AI 求职助理 ↗", false, true, () -> openRoute("/assistant", true));
                flatTrayMenu.addItem("打开主工作台 ↗", false, false, () -> openRoute("/", true));
                flatTrayMenu.addDivider();
                flatTrayMenu.addItem("全平台一键抓岗打分", false, true, this::startAllPlatformsScan);
                flatTrayMenu.addDivider();
                flatTrayMenu.addItem("直达 BOSS 直聘", false, false, () -> openRoute("/boss", true));
                flatTrayMenu.addItem("直达 猎聘", false, false, () -> openRoute("/liepin", true));
                flatTrayMenu.addItem("直达 前程无忧 (51job)", false, false, () -> openRoute("/51job", true));
                flatTrayMenu.addItem("直达 智联招聘", false, false, () -> openRoute("/zhilian", true));
                flatTrayMenu.addDivider();
                flatTrayMenu.addItem("全部停止投递", true, false, this::stopAllNow);
                flatTrayMenu.addItem("复制本地访问码", false, false, () -> copyToClipboard(accessCode, "已复制本地访问码。"));
                flatTrayMenu.addDivider();
                flatTrayMenu.addItem("安全退出 Get Job", true, true, this::shutdownNow);

                icon.addMouseListener(new MouseAdapter() {
                    @Override
                    public void mouseClicked(MouseEvent e) {
                        if (e.getButton() == MouseEvent.BUTTON1 && e.getClickCount() >= 2) {
                            SwingUtilities.invokeLater(ControlWindow.this::showWindow);
                        }
                    }

                    @Override
                    public void mouseReleased(MouseEvent e) {
                        if (e.isPopupTrigger() || e.getButton() == MouseEvent.BUTTON3) {
                            final int mx = e.getX();
                            final int my = e.getY();
                            SwingUtilities.invokeLater(() -> flatTrayMenu.popupAt(mx, my));
                        }
                    }
                });
                SystemTray.getSystemTray().add(icon);
                trayIcon = icon;
            } catch (Exception ignored) {}
        }

        private void onCloseRequested() {
            if (trayIcon == null) {
                confirmAndExit();
                return;
            }
            if ("tray".equals(closePref)) {
                minimizeToTray();
                return;
            }
            if ("exit".equals(closePref)) {
                shutdownNow();
                return;
            }
            String body = anyRunningNow
                    ? "当前仍有抓岗或投递任务正在运行。\n最小化到托盘可让任务与每日定时计划在后台继续稳定执行；选择安全退出则会先停止任务并关闭受控浏览器。"
                    : "若开启了每日定时定量任务，推荐最小化到托盘后台驻留。\n随时双击托盘图标或桌面快捷方式即可恢复控制中心。";
            DialogResult res = FlatDialog.show(
                    frame,
                    "关闭窗口时如何处理 Get Job 服务？",
                    body,
                    false,
                    "记住我的选择，下次直接执行（可在窗口底部随时改回）",
                    new String[]{"取消", "安全退出 Get Job", "最小化到托盘（推荐）"},
                    new ButtonStyle[]{ButtonStyle.SECONDARY, ButtonStyle.DANGER_OUTLINE, ButtonStyle.PRIMARY}
            );
            if (res.buttonIndex() == 2) {
                if (res.checked()) {
                    closePref = "tray";
                    closePrefCycleBtn.setText(closePrefLabel("tray"));
                    actionExecutor.execute(() -> saveClosePreference(dataDir, "tray"));
                }
                minimizeToTray();
            } else if (res.buttonIndex() == 1) {
                if (res.checked()) {
                    closePref = "exit";
                    closePrefCycleBtn.setText(closePrefLabel("exit"));
                    actionExecutor.execute(() -> saveClosePreference(dataDir, "exit"));
                }
                shutdownNow();
            }
        }

        private void minimizeToTray() {
            if (trayIcon != null) {
                frame.setVisible(false);
                trayIcon.displayMessage("Get Job 已最小化到托盘", "双击托盘图标或桌面快捷方式均可随时恢复控制中心。", TrayIcon.MessageType.INFO);
            } else {
                frame.setState(JFrame.ICONIFIED);
            }
        }

        private void confirmUninstall(String version) {
            if (shuttingDownUi || !backendReady || context == null || !context.isActive()) return;
            ScheduledDeliveryService tasks = context.getBean(ScheduledDeliveryService.class);
            if (pendingActionPlatform != null || tasks.isQueueRunning() || tasks.anyWorkerRunning() || !autoStartBox.isEnabled()) {
                setFeedback("当前有任务或设置正在处理。请等待完成，或点「全部停止」并等任务退出后再卸载。");
                return;
            }
            DialogResult choice = FlatDialog.show(frame, "安全卸载 Get Job？",
                    "程序将先退出，再由 Windows 请你确认是否卸载。卸载会移除程序、快捷方式及本安装的开机自启项。\n\n"
                    + "保留简历、投递记录、配置、API 密钥和登录资料。卸载不等于清除隐私数据。\n"
                    + "建议先从工作台导出 JSON，并备份本机资料。若在 Windows 中取消，可重新打开 Get Job。",
                    true, null, new String[]{"取消", "退出并继续卸载"},
                    new ButtonStyle[]{ButtonStyle.SECONDARY, ButtonStyle.DANGER});
            if (choice.buttonIndex() != 1 || shuttingDownUi) return;
            uninstallBtn.setEnabled(false);
            setFeedback("正在核对 Windows 安装记录…");
            actionExecutor.execute(() -> {
                try {
                    ProcessBuilder uninstall = WindowsUninstall.prepare(installDir, version);
                    SwingUtilities.invokeLater(() -> {
                        if (shuttingDownUi) return;
                        if (!context.isActive() || pendingActionPlatform != null || !autoStartBox.isEnabled()
                                || !tasks.prepareForUninstall()) {
                            uninstallBtn.setEnabled(true);
                            setFeedback("检测到新任务或状态变化，已取消卸载。请等任务结束后再试。");
                            return;
                        }
                        shutdownNow(uninstall);
                    });
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (IOException | RuntimeException failure) {
                    SwingUtilities.invokeLater(() -> {
                        if (shuttingDownUi) return;
                        uninstallBtn.setEnabled(true);
                        setFeedback("无法核实当前安装，未启动卸载。请退出后到 Windows「已安装的应用」核对 GetJob。");
                    });
                }
            });
        }

        private void confirmAndExit() {
            if (shuttingDownUi) return;
            String body = anyRunningNow
                    ? "检测到当前有任务正在执行，退出前将自动发送安全停止指令并关闭受控 Chrome 浏览器。\n你的个人简历、黑名单、候选打分与配置均保存在本机，不会丢失。"
                    : "退出将关闭本地服务与受控 Chrome 浏览器，每日定时任务也会随之暂停。\n你的个人简历、黑名单、候选打分与配置不会丢失。";
            DialogResult res = FlatDialog.show(
                    frame,
                    "确定要安全退出 Get Job 吗？",
                    body,
                    true,
                    null,
                    new String[]{"取消", "安全退出"},
                    new ButtonStyle[]{ButtonStyle.SECONDARY, ButtonStyle.DANGER}
            );
            if (res.buttonIndex() == 1) {
                shutdownNow();
            }
        }

        private void shutdownNow() {
            shutdownNow(null);
        }

        private void shutdownNow(ProcessBuilder uninstall) {
            if (shuttingDownUi) return;
            shuttingDownUi = true;
            setBannerState(DANGER_SOFT, DANGER_BORDER, DANGER_RED,
                    "正在安全停止投递任务并关闭本地服务与受控浏览器（约 2–3 秒），请稍候…", true, -1);
            quitBtn.setEnabled(false);
            uninstallBtn.setEnabled(false);
            autoStartBox.setEnabled(false);
            quitBtn.setText("退出中…");
            trayBtn.setEnabled(false);
            stopAllBtn.setEnabled(false);
            scanAllHeaderBtn.setEnabled(false);
            poller.shutdownNow();
            actionExecutor.shutdownNow();
            progressBar.stopAnimation();
            if (trayIcon != null) {
                try { SystemTray.getSystemTray().remove(trayIcon); } catch (Exception ignored) {}
            }
            if (flatTrayMenu != null) flatTrayMenu.dispose();
            CompletableFuture.delayedExecutor(200, TimeUnit.MILLISECONDS).execute(() -> {
                SwingUtilities.invokeLater(frame::dispose);
                shutdown.accept(uninstall);
            });
        }

        private void openRoute(String routePath, boolean autoCopyAccessCode) {
            if (!backendReady || shuttingDownUi) {
                setFeedback("本地服务尚未启动完成，请稍候约 2–3 秒再打开网页。");
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastOpenRouteMs.get() < 700) return;
            lastOpenRouteMs.set(now);

            URI target = homeUrl.resolve(routePath.startsWith("/") ? routePath : "/" + routePath);
            setFeedback("正在打开 " + target + (autoCopyAccessCode ? "（已自动复制访问码，若弹解锁框按 Ctrl+V 即可）" : ""));
            actionExecutor.execute(() -> {
                if (autoCopyAccessCode) {
                    try {
                        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(accessCode), null);
                    } catch (Exception ignored) {}
                }
                try {
                    if (Desktop.isDesktopSupported()) {
                        Desktop.getDesktop().browse(target);
                    } else {
                        new ProcessBuilder("cmd", "/c", "start", "", target.toString()).start();
                    }
                } catch (Exception e) {
                    SwingUtilities.invokeLater(() -> setFeedback("无法自动打开浏览器，请手动访问：" + target));
                }
            });
        }

        private void openLogFileExternal() {
            Path logFile = dataDir.resolve("logs").resolve("get-jobs.log");
            setFeedback("正在后台打开完整日志文件…");
            actionExecutor.execute(() -> {
                try {
                    if (Files.isRegularFile(logFile)) {
                        if (Desktop.isDesktopSupported()) {
                            Desktop.getDesktop().open(logFile.toFile());
                        } else {
                            new ProcessBuilder("notepad.exe", logFile.toString()).start();
                        }
                    } else {
                        openDataDir();
                    }
                } catch (Exception e) {
                    SwingUtilities.invokeLater(() -> setFeedback("无法打开日志文件：" + logFile));
                }
            });
        }

        private void openDataDir() {
            setFeedback("正在后台打开个人资料目录…");
            actionExecutor.execute(() -> {
                try {
                    if (Desktop.isDesktopSupported()) {
                        Desktop.getDesktop().open(dataDir.toFile());
                    } else {
                        new ProcessBuilder("explorer.exe", dataDir.toString()).start();
                    }
                    SwingUtilities.invokeLater(() -> setFeedback("已打开个人资料目录：" + dataDir));
                } catch (Exception e) {
                    SwingUtilities.invokeLater(() -> setFeedback("无法打开目录：" + dataDir));
                }
            });
        }

        private void copyToClipboard(String text, String tip) {
            try {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
                setFeedback(tip);
            } catch (Exception e) {
                setFeedback("复制失败，请检查剪贴板权限。");
            }
        }
    }
}
