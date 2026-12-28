package com.getjobs;

import com.getjobs.application.service.AccountRiskService;
import com.getjobs.application.service.ResumeMatchService;
import com.getjobs.application.service.ScheduledDeliveryService;
import com.getjobs.desktop.DesktopIcon;
import com.getjobs.desktop.FullUpdateChecks;
import com.getjobspreview.DesktopReleaseCheck;
import com.getjobs.worker.dto.JobProgressMessage;
import com.getjobs.worker.manager.PlaywrightManager;
import com.getjobs.worker.service.BossJobService;
import com.getjobs.worker.service.Job51JobService;
import com.getjobs.worker.service.JobPlatformService;
import com.getjobs.worker.service.LiepinJobService;
import com.getjobs.worker.service.ZhilianJobService;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.ImageIcon;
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
import javax.swing.plaf.basic.BasicScrollBarUI;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Frame;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.HeadlessException;
import java.awt.Insets;
import java.awt.RadialGradientPaint;
import java.awt.Rectangle;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.awt.Window;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.StringSelection;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.event.WindowFocusListener;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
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
import java.util.function.Supplier;

import static com.getjobs.DesktopTone.*;

/** Get Job 全功能 Windows 控制中心。工作台、确认弹窗和托盘共用主题，不共享浏览器偏好。 */
public final class FullDesktopLauncher {
    private static final String APP_TITLE = "Get Job · 智能求职工作台";
    private static final int DEFAULT_PORT = 9527;
    private static final String WAKEUP_FILE = "desktop-wakeup.info";
    private static final Color TRAY_IDLE = new Color(0x10b981);
    private static final Color TRAY_RUNNING = new Color(0xef8a20);
    private static final Color TRAY_ALERT = new Color(0xe32f51);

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
            String version = System.getProperty("getjobs.desktop.version", "2.6.3");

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

    static JLabel versionBadge(String version) {
        String caption = "全功能版 v" + version;
        StatusPill badge = new StatusPill(caption);
        badge.setAlignmentX(0f);
        badge.setBorder(new EmptyBorder(1, 0, 1, 0));
        badge.setTone(caption, CARD, MUTED);
        return badge;
    }

    static List<JButton> workspaceShortcuts(Consumer<String> open) {
        List<JButton> shortcuts = new ArrayList<>();
        for (String[] target : new String[][]{
                {"查看本轮结果", "/candidates?radar=ROUND"}, {"打开待核实", "/#verify"}}) {
            var shortcut = new FlatButton(target[0], ButtonStyle.SECONDARY, 7, true);
            shortcut.setEnabled(false);
            shortcut.addActionListener(event -> open.accept(target[1]));
            shortcuts.add(shortcut);
        }
        return shortcuts;
    }

    static String copyAccessCode(String code, Supplier<Clipboard> clipboard) {
        try {
            clipboard.get().setContents(new StringSelection(code), null);
            return "已复制本机访问码，请在浏览器解锁框按 Ctrl+V。";
        } catch (HeadlessException unavailable) {
            return "访问码复制失败：当前会话没有桌面剪贴板。请切换到本机桌面后点「复制访问码」重试。";
        } catch (IllegalStateException busy) {
            return "访问码复制失败：剪贴板暂时被占用。请稍后点「复制访问码」重试。";
        } catch (RuntimeException unavailable) {
            return "访问码复制失败：请检查剪贴板权限，再点「复制访问码」重试。";
        }
    }

    record PlatformAction(String label, String effect) {}

    static PlatformAction platformAction(String key) {
        return switch (key) {
            case "boss" -> new PlatformAction("自动沟通", "可能发起或继续沟通，并按设置发送消息或图片。沟通不等于简历送达。");
            case "liepin" -> new PlatformAction("自动沟通", "可能点击「聊一聊」发起沟通。沟通不等于简历送达。");
            case "51job", "zhilian" -> new PlatformAction("自动申请", "可能提交职位申请。是否受理请到原平台核实。");
            default -> throw new IllegalArgumentException("未知招聘平台");
        };
    }

    record PlatformAvailability(boolean preview, boolean deliver, String caption, String explanation) {}

    static PlatformAvailability platformAvailability(Map<String, Object> schedule, Map<String, Object> risk, boolean boss) {
        boolean preview = schedule.get("previewBlockedReason") == null && !Boolean.TRUE.equals(risk.get("activeAlert"));
        int slots = schedule.get("deliverySlots") instanceof Number n ? n.intValue() : 0;
        String reason = schedule.get("deliveryBlockedReason") instanceof String text ? text : null;
        if (reason == null && schedule.get("aiConfigError") instanceof String issue) reason = issue;
        boolean manual = Boolean.TRUE.equals(schedule.get("noAiKey"));
        if (boss) {
            var available = bossAvailability(risk);
            if (manual && reason == null && preview && available.deliver()) {
                return new PlatformAvailability(available.preview(), false, "无 AI · 核对候选",
                        available.preview() ? ResumeMatchService.MANUAL_REVIEW_REQUIRED
                                : available.explanation() + "；请到候选岗位本人核对");
            }
            if (reason == null && slots > 0 && preview) return available;
            return new PlatformAvailability(preview && available.preview(), false, available.caption(),
                    reason != null ? reason : available.explanation());
        }
        if (manual && preview && reason == null) {
            return new PlatformAvailability(true, false, "无 AI · 核对候选", ResumeMatchService.MANUAL_REVIEW_REQUIRED);
        }
        boolean deliver = preview && reason == null && slots > 0;
        return new PlatformAvailability(preview, deliver, "共享对外操作余量 " + slots,
                deliver ? "预览不联系招聘方；沟通或申请前请核对已保存的条件" : reason != null ? reason : "请先核实当前额度和人工接管状态");
    }

    static PlatformAvailability bossAvailability(Map<String, Object> risk) {
        int cards = ((Number) risk.get("remainingCardClicks")).intValue();
        int deliveries = ((Number) risk.get("remainingDeliveries")).intValue();
        boolean alert = Boolean.TRUE.equals(risk.get("activeAlert"));
        int reserve = risk.get("previewReserve") instanceof Number n ? Math.max(0, n.intValue()) : 0;
        boolean preview = !alert && cards > reserve;
        boolean deliver = !alert && cards > 0 && deliveries > 0;
        String caption = "余量：详情 " + cards + " · 沟通 " + deliveries;
        if (alert) return new PlatformAvailability(false, false, "需人工核实", "请先处理人工接管提醒");
        if (risk.get("cardQuotaError") instanceof String reason) {
            return new PlatformAvailability(false, false, "详情额度待核实", reason);
        }
        if (!preview && cards > 0) return new PlatformAvailability(false, deliver, caption,
                "预览与沟通共用详情额度，已预留 " + reserve + " 次复核；可在候选岗位调整");
        if (deliver) return new PlatformAvailability(true, true, caption, "预览不发消息；自动沟通会按已保存的条件联系招聘方");
        long cardTime = ((Number) risk.get("cardRetryAt")).longValue();
        long deliveryTime = ((Number) risk.get("deliveryRetryAt")).longValue();
        String message = cards == 0 ? "详情额度已用完" : "沟通额度已用完，仍可预览";
        var format = java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
                .withZone(java.time.ZoneId.systemDefault());
        if (cards == 0 && cardTime > 0) message += " · 预计 " + format.format(java.time.Instant.ofEpochMilli(cardTime)) + " 可看详情";
        if (deliveries == 0 && deliveryTime > 0) message += " · 预计 "
                + format.format(java.time.Instant.ofEpochMilli(Math.max(cardTime, deliveryTime))) + " 可联系";
        return new PlatformAvailability(preview, false, caption, message);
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
        PRIMARY, SECONDARY, TINT, ORANGE, DANGER, DANGER_OUTLINE, PILL_ACTIVE, PILL_IDLE, NAV, GHOST, PLATFORM
    }

    private static final class FlatButton extends JButton {
        @java.io.Serial
        private static final long serialVersionUID = -1810201987759643686L;
        private ButtonStyle style;
        private final int radius;
        private final boolean compact;

        FlatButton(String text, ButtonStyle style) {
            this(text, style, 10, false);
        }

        FlatButton(String text, ButtonStyle style, DesktopGlyph glyph) {
            this(text, style);
            setIcon(glyph);
        }

        FlatButton(String text, ButtonStyle style, int radius) {
            this(text, style, radius, false);
        }

        FlatButton(String text, ButtonStyle style, int radius, boolean compact) {
            super(text);
            this.radius = radius;
            this.compact = compact;
            setButtonStyle(style);
            setFocusPainted(false);
            setBorderPainted(false);
            setContentAreaFilled(false);
            setRolloverEnabled(true);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        void setButtonStyle(ButtonStyle next) {
            if (style == next) return;
            style = next;
            boolean bold = switch (next) {
                case PRIMARY, DANGER, TINT, ORANGE, PILL_ACTIVE -> true;
                default -> false;
            };
            setFont(new Font("Microsoft YaHei UI", bold ? Font.BOLD : Font.PLAIN, compact ? 12 : 13));
            repaint();
        }

        @Override
        public void setEnabled(boolean enabled) {
            super.setEnabled(enabled);
            setCursor(Cursor.getPredefinedCursor(enabled ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
        }

        private int glyphWidth() {
            return getIcon() == null ? 0 : getIcon().getIconWidth() + (getText().isEmpty() ? 0 : 5);
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            if (style == ButtonStyle.NAV) return new Dimension(150, 42);
            if (style == ButtonStyle.PLATFORM) return new Dimension(120, 45);
            int w = fm.stringWidth(getText()) + glyphWidth() + (compact ? 16 : 23);
            return new Dimension(w, Math.max(compact ? 27 : 34, fm.getHeight() + (compact ? 8 : 13)));
        }

        @Override public Dimension getMinimumSize() { return getPreferredSize(); }
        @Override public Dimension getMaximumSize() {
            return style == ButtonStyle.NAV ? new Dimension(Integer.MAX_VALUE, 42) : getPreferredSize();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D pen = (Graphics2D) g.create();
            try {
                pen.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                boolean dark = isDark(this);
                boolean pressed = getModel().isPressed() && getModel().isArmed();
                boolean hover = getModel().isRollover();
                Color fg = INK.on(this);
                Color bg = CARD.on(this);
                Color border = CONTROL_LINE.on(this);
                boolean gradient = false;
                boolean navDarkActive = false;
                boolean tabDarkActive = false;
                if (!isEnabled()) {
                    fg = DISABLED.on(this);
                    bg = SUBTLE.on(this);
                    border = LINE.on(this);
                } else {
                    switch (style) {
                        case PRIMARY, PILL_ACTIVE -> {
                            gradient = true;
                            fg = Color.WHITE;
                            border = null;
                        }
                        case ORANGE, DANGER -> {
                            bg = style == ButtonStyle.DANGER ? new Color(0xc92a50) : new Color(0xb4510b);
                            if (hover || pressed) bg = bg.darker();
                            fg = Color.WHITE;
                            border = null;
                        }
                        case DANGER_OUTLINE -> {
                            fg = DANGER_INK.on(this);
                            bg = (pressed || hover ? DANGER_BG : CARD).on(this);
                            border = DANGER_LINE.on(this);
                        }
                        case TINT -> {
                            fg = ACCENT_INK.on(this);
                            bg = (pressed || hover ? ACCENT_LINE : ACCENT_BG).on(this);
                            border = ACCENT_LINE.on(this);
                        }
                        case NAV, GHOST, PLATFORM -> {
                            boolean tab = style == ButtonStyle.PLATFORM;
                            boolean nav = style == ButtonStyle.NAV;
                            if (nav && isSelected() && dark) {
                                navDarkActive = true;
                                fg = Color.WHITE;
                                border = new Color(188, 146, 255, 175);
                            } else if (tab && isSelected() && dark) {
                                tabDarkActive = true;
                                fg = Color.WHITE;
                                border = new Color(188, 146, 255, 195);
                            } else {
                                fg = isSelected() || pressed || hover ? ACCENT_INK.on(this) : MUTED.on(this);
                                bg = isSelected() ? ACCENT_BG.on(this) : (pressed || hover ? SUBTLE.on(this)
                                        : (tab ? CARD.on(this) : new Color(0, true)));
                                border = tab ? (isSelected() ? ACCENT.on(this) : LINE.on(this))
                                        : (nav && isSelected() ? ACCENT_LINE.on(this) : null);
                            }
                        }
                        case PILL_IDLE, SECONDARY -> {
                            if (style == ButtonStyle.PILL_IDLE) fg = MUTED.on(this);
                            if (hover || pressed) {
                                bg = (pressed ? ACCENT_LINE : ACCENT_BG).on(this);
                                border = ACCENT_LINE.on(this);
                                fg = ACCENT_INK.on(this);
                            }
                        }
                    }
                }
                int w = getWidth();
                int h = getHeight();
                int arc = radius * 2;
                if (gradient) {
                    Color start = new Color(pressed ? 0x6537c9 : hover ? 0x9b6eff : 0x8e5ef5);
                    Color end = new Color(pressed ? 0x4b24ab : hover ? 0x6d3ee0 : 0x673bd4);
                    pen.setPaint(new GradientPaint(0, 0, start, w, h, end));
                    pen.fillRoundRect(0, 0, w, h, arc, arc);
                    // Crisp inner top glass highlight
                    pen.setColor(new Color(255, 255, 255, hover ? 105 : 78));
                    pen.draw(new RoundRectangle2D.Double(1, 1, w - 2, h - 2, Math.max(2, arc - 2), Math.max(2, arc - 2)));
                } else if (navDarkActive || tabDarkActive) {
                    Color start = navDarkActive ? new Color(0x7442cf) : new Color(0x3f276e);
                    Color end = navDarkActive ? new Color(0x3a2266) : new Color(0x21173e);
                    pen.setPaint(new GradientPaint(0, 0, start, w, h, end));
                    pen.fillRoundRect(0, 0, w, h, arc, arc);
                    pen.setColor(new Color(240, 224, 255, 42));
                    pen.draw(new RoundRectangle2D.Double(1, 1, w - 2, h - 2, Math.max(2, arc - 2), Math.max(2, arc - 2)));
                } else {
                    pen.setColor(bg);
                    pen.fillRoundRect(0, 0, w, h, arc, arc);
                }
                if (style == ButtonStyle.NAV && isSelected() && !dark) {
                    pen.setColor(ACCENT.on(this));
                    pen.fillRoundRect(3, 9, 3, h - 18, 3, 3);
                }
                if (border != null) {
                    pen.setColor(border);
                    pen.draw(new RoundRectangle2D.Double(.5, .5, w - 1, h - 1, arc, arc));
                }
                pen.setFont(getFont());
                pen.setColor(fg);
                FontMetrics fm = pen.getFontMetrics();
                int x = style == ButtonStyle.NAV ? 14 : (w - fm.stringWidth(getText()) - glyphWidth()) / 2;
                if (getIcon() != null) getIcon().paintIcon(this, pen, x, (h - getIcon().getIconHeight()) / 2);
                pen.drawString(getText(), x + glyphWidth() + (style == ButtonStyle.NAV ? 6 : 0), (h - fm.getHeight()) / 2 + fm.getAscent());
                if (hasFocus() && isEnabled()) {
                    pen.setColor(fg.equals(Color.WHITE) ? new Color(255, 255, 255, 210) : FOCUS.on(this));
                    pen.setStroke(new BasicStroke(1.5f));
                    pen.drawRoundRect(3, 3, w - 7, h - 7, arc - 5, arc - 5);
                }
            } finally {
                pen.dispose();
            }
        }
    }

    private static JCheckBox checkbox(String text) {
        JCheckBox box = new JCheckBox(text);
        box.setOpaque(false);
        box.setIcon(new javax.swing.Icon() {
            @Override public int getIconWidth() { return 16; }
            @Override public int getIconHeight() { return 16; }
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D pen = (Graphics2D) g.create();
                try {
                    pen.translate(x, y);
                    pen.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    pen.setColor(box.isSelected() ? new Color(0x7040d9) : SUBTLE.on(c));
                    pen.fillRoundRect(1, 1, 14, 14, 7, 7);
                    pen.setColor((box.isSelected() || box.hasFocus() ? ACCENT : DISABLED).on(c));
                    pen.drawRoundRect(1, 1, 14, 14, 7, 7);
                    if (box.isSelected()) {
                        pen.setColor(Color.WHITE);
                        pen.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        pen.drawPolyline(new int[]{4, 7, 12}, new int[]{8, 11, 5}, 3);
                    }
                } finally {
                    pen.dispose();
                }
            }
        });
        return box;
    }

    private static void styleScrollBar(javax.swing.JScrollBar bar) {
        bar.setUI(new BasicScrollBarUI() {
            @Override protected JButton createDecreaseButton(int direction) {
                JButton spacer = new JButton();
                spacer.setPreferredSize(new Dimension());
                return spacer;
            }
            @Override protected JButton createIncreaseButton(int direction) {
                return createDecreaseButton(direction);
            }
            @Override protected void paintTrack(Graphics g, JComponent c, Rectangle bounds) {
                g.setColor(SUBTLE.on(c));
                g.fillRect(bounds.x, bounds.y, bounds.width, bounds.height);
            }
            @Override protected void paintThumb(Graphics g, JComponent c, Rectangle bounds) {
                g.setColor((isThumbRollover() ? ACCENT : DISABLED).on(c));
                g.fillRoundRect(bounds.x + 3, bounds.y + 3, bounds.width - 6, bounds.height - 6, 7, 7);
            }
        });
        bar.setPreferredSize(new Dimension(12, 12));
    }

    private static class RoundedCard extends JPanel {
        @java.io.Serial
        private static final long serialVersionUID = 5192295343059572719L;
        private DesktopTone fill;
        private DesktopTone stroke;
        private final int radius;

        RoundedCard(DesktopTone fill, DesktopTone stroke, int radius) {
            this.fill = fill;
            this.stroke = stroke;
            this.radius = radius;
            setOpaque(false);
        }

        void setColors(DesktopTone fill, DesktopTone stroke) {
            this.fill = fill;
            this.stroke = stroke;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                int arc = radius * 2;
                boolean dark = isDark(this);
                Color base = fill.on(this);
                if (dark && fill == CARD) {
                    g2.setPaint(new GradientPaint(0, 0, new Color(0x1c1736), w, h, base));
                } else {
                    g2.setColor(base);
                }
                g2.fill(new RoundRectangle2D.Double(0, 0, w, h, arc, arc));
                // Subtle frosted top specular sheen
                g2.setPaint(new GradientPaint(0, 1, new Color(255, 255, 255, dark ? 22 : 165),
                        0, Math.min(28, Math.max(12, h / 3)), new Color(255, 255, 255, 0)));
                g2.fill(new RoundRectangle2D.Double(1, 1, w - 2, Math.min(28, Math.max(12, h / 3)), arc - 2, arc - 2));
                if (stroke != null) {
                    g2.setColor(stroke.on(this));
                    g2.setStroke(new BasicStroke(1f));
                    g2.draw(new RoundRectangle2D.Double(0.5, 0.5, w - 1, h - 1, arc, arc));
                }
            } finally {
                g2.dispose();
            }
            super.paintComponent(g);
        }
    }

    private static final class FlatProgressBar extends JComponent {
        @java.io.Serial
        private static final long serialVersionUID = -1538639892433537466L;
        private boolean indeterminate = true;
        private int value = 0;
        private float slidePhase = 0f;
        private DesktopTone trackColor = ACCENT_LINE;
        private DesktopTone fillColor = ACCENT;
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

        void setColors(DesktopTone track, DesktopTone fill) {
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
            g2.setColor(trackColor.on(this));
            g2.fill(new RoundRectangle2D.Double(0, 0, w, h, h, h));

            Color baseFill = fillColor.on(this);
            Color endFill = fillColor == ACCENT || fillColor == ACCENT_INK
                    ? new Color(isDark(this) ? 0xe0c4ff : 0x9c6df8)
                    : baseFill.brighter();
            g2.setPaint(new GradientPaint(0, 0, baseFill, w, 0, endFill));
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

    private static final class QuotaRing extends JComponent {
        @java.io.Serial
        private static final long serialVersionUID = 4429081726354918201L;
        private int count = 0;
        private int limit = 15;
        private String healthLevel = "healthy";

        QuotaRing() {
            setOpaque(false);
            setPreferredSize(new Dimension(38, 38));
            setMinimumSize(new Dimension(38, 38));
            setMaximumSize(new Dimension(38, 38));
        }

        void updateQuota(int count, int limit, String healthLevel) {
            this.count = Math.max(0, count);
            this.limit = Math.max(1, limit);
            this.healthLevel = healthLevel == null ? "healthy" : healthLevel;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                boolean dark = isDark(this);
                double pad = 4.0;
                double d = Math.min(getWidth(), getHeight()) - pad * 2;
                // Soft inner frost circle
                g2.setColor(dark ? new Color(46, 33, 82, 130) : new Color(242, 236, 255, 220));
                g2.fill(new Ellipse2D.Double(pad, pad, d, d));
                // Background ring track
                g2.setColor(dark ? new Color(162, 132, 238, 60) : new Color(188, 166, 245, 115));
                g2.setStroke(new BasicStroke(3.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.draw(new Ellipse2D.Double(pad, pad, d, d));

                double ratio = Math.min(1.0, (double) count / (double) limit);
                double sweep = ratio <= 0 ? 18.0 : Math.max(24.0, ratio * 360.0);
                Color start = switch (healthLevel) {
                    case "alert" -> new Color(0xf43f5e);
                    case "caution" -> new Color(0xf59e0b);
                    default -> new Color(dark ? 0xc084fc : 0x8b5cf6);
                };
                Color end = switch (healthLevel) {
                    case "alert" -> new Color(0xfb7185);
                    case "caution" -> new Color(0xfbbf24);
                    default -> new Color(dark ? 0x8b5cf6 : 0x6236d6);
                };
                g2.setPaint(new GradientPaint(0, 0, start, getWidth(), getHeight(), end));
                g2.setStroke(new BasicStroke(3.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.draw(new Arc2D.Double(pad, pad, d, d, 90.0, -sweep, Arc2D.OPEN));

                // Center mini percentage or icon
                String text = count == 0 ? "0%" : Math.min(100, (int) Math.round(ratio * 100.0)) + "%";
                g2.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 9));
                g2.setColor(dark ? new Color(0xebe3ff) : ACCENT_INK.on(this));
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(text, (getWidth() - fm.stringWidth(text)) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
            } finally {
                g2.dispose();
            }
        }
    }

    private static final class StatusPill extends JLabel {
        @java.io.Serial
        private static final long serialVersionUID = -1457710644842686371L;
        private DesktopTone bgColor = SUBTLE;

        StatusPill(String text) {
            super(text);
            setFont(new Font("Microsoft YaHei UI", Font.BOLD, 11));
            setBorder(new EmptyBorder(3, 9, 3, 9));
            setOpaque(false);
        }

        void setTone(String text, DesktopTone bg, DesktopTone fg) {
            setText(text);
            this.bgColor = bg;
            fg.foreground(this);
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(bgColor.on(this));
            g2.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), getHeight(), getHeight()));
            g2.dispose();
            super.paintComponent(g);
        }
    }

    // ==================== 桌面确认弹窗 ====================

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
                        g2.setColor(new Color(24, 11, 57, alpha));
                        g2.fill(new RoundRectangle2D.Double(
                                shadowPad - i + 1, shadowPad - i + 2,
                                w - (shadowPad - i + 1) * 2, h - (shadowPad - i + 1) * 2,
                                18 + i / 2.0, 18 + i / 2.0));
                    }
                    g2.setColor(CARD.on(this));
                    g2.fill(new RoundRectangle2D.Double(shadowPad, shadowPad, w - shadowPad * 2, h - shadowPad * 2, 32, 32));
                    g2.setColor(LINE.on(this));
                    g2.setStroke(new BasicStroke(1f));
                    g2.draw(new RoundRectangle2D.Double(shadowPad + 0.5, shadowPad + 0.5, w - shadowPad * 2 - 1, h - shadowPad * 2 - 1, 32, 32));
                    g2.dispose();
                }
            };
            shell.setOpaque(false);
            shell.setBorder(new EmptyBorder(shadowPad, shadowPad, shadowPad, shadowPad));

            // Keep the brand strip quiet. Only the warning symbol and final destructive action are red.
            JPanel topBar = new JPanel(new BorderLayout());
            topBar.setOpaque(false);
            topBar.setBorder(new EmptyBorder(16, 16, 0, 20));

            JPanel brand = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            brand.setOpaque(false);
            brand.add(new JLabel(new ImageIcon(DesktopIcon.scaled(23, null))));
            JLabel brandTitle = new JLabel(APP_TITLE);
            brandTitle.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 12));
            MUTED.foreground(brandTitle);
            brand.add(brandTitle);

            FlatButton closeX = new FlatButton("×", ButtonStyle.SECONDARY, 7, true);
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
            center.setBorder(new EmptyBorder(21, 24, 22, 28));

            JLabel iconLbl = new JLabel() {
                @Override public Dimension getPreferredSize() { return new Dimension(44, 44); }
                @Override protected void paintComponent(Graphics g) {
                    var pen = (Graphics2D) g.create();
                    try {
                        pen.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        pen.setColor((dangerTone ? DANGER_BG : ACCENT_BG).on(this));
                        pen.fillRoundRect(0, 0, 44, 44, 26, 26);
                        pen.setColor((dangerTone ? DANGER_INK : ACCENT).on(this));
                        (dangerTone ? DesktopGlyph.ALERT : DesktopGlyph.POWER).draw(pen, 9, 9, 26);
                    } finally {
                        pen.dispose();
                    }
                }
            };
            iconLbl.setVerticalAlignment(JLabel.TOP);
            center.add(iconLbl, BorderLayout.WEST);

            JPanel textCol = new JPanel();
            textCol.setOpaque(false);
            textCol.setLayout(new BoxLayout(textCol, BoxLayout.Y_AXIS));

            JLabel headLbl = new JLabel(heading);
            headLbl.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 17));
            INK.foreground(headLbl);
            headLbl.setAlignmentX(0f);
            textCol.add(headLbl);
            textCol.add(Box.createVerticalStrut(7));

            String htmlBody = "<html><div style='width:340px;line-height:1.55;'>"
                    + escapeHtml(bodyText).replace("\n", "<br/>")
                    + "</div></html>";
            JLabel bodyLbl = new JLabel(htmlBody);
            bodyLbl.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 13));
            MUTED.foreground(bodyLbl);
            bodyLbl.setAlignmentX(0f);
            textCol.add(bodyLbl);

            if (checkboxText != null && !checkboxText.isBlank()) {
                textCol.add(Box.createVerticalStrut(12));
                JCheckBox remember = checkbox(checkboxText);
                remember.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 12));
                INK.foreground(remember);
                remember.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                remember.setAlignmentX(0f);
                remember.addActionListener(e -> checkedOut.set(remember.isSelected()));
                textCol.add(remember);
            }

            center.add(textCol, BorderLayout.CENTER);

            // 底部按钮行
            JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
            btnRow.setOpaque(false);
            btnRow.setBorder(new EmptyBorder(0, 20, 20, 16));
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
            dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            dialog.setIconImages(owner == null ? DesktopIcon.windowImages() : owner.getIconImages());
            dialog.setBackground(new Color(0, 0, 0, 0));

            JPanel panel = buildContentPanel(
                    heading, bodyText, dangerTone, checkboxText,
                    buttonLabels, buttonStyles, selected, checked, dialog::dispose, dialog
            );
            dialog.setContentPane(panel);
            DesktopTone.apply(dialog.getRootPane(), owner != null && isDark(owner));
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
                        g.setColor(new Color(21, 13, 47, isDark(owner) ? 150 : 85));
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

            RoundedCard card = new RoundedCard(CARD, CONTROL_LINE, 14);
            card.setLayout(new BorderLayout());
            card.setBorder(new EmptyBorder(6, 6, 6, 6));

            listPanel = new JPanel();
            listPanel.setOpaque(false);
            listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.Y_AXIS));
            card.add(listPanel, BorderLayout.CENTER);
            setContentPane(card);
            getRootPane().registerKeyboardAction(e -> setVisible(false), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                    JComponent.WHEN_IN_FOCUSED_WINDOW);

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
                    (danger ? DANGER_INK : INK).foreground(lbl);
                    add(lbl, BorderLayout.WEST);
                    addMouseListener(new MouseAdapter() {
                        @Override public void mouseEntered(MouseEvent e) {
                            hover = true;
                            (danger ? DANGER_INK : ACCENT_INK).foreground(lbl);
                            repaint();
                        }
                        @Override public void mouseExited(MouseEvent e) {
                            hover = false;
                            (danger ? DANGER_INK : INK).foreground(lbl);
                            repaint();
                        }
                        @Override public void mousePressed(MouseEvent e) {
                            FlatTrayMenu.this.setVisible(false);
                            action.run();
                        }
                    });
                }
                @Override
                protected void paintComponent(Graphics g) {
                    if (hover) {
                        Graphics2D g2 = (Graphics2D) g.create();
                        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        g2.setColor((danger ? DANGER_BG : ACCENT_BG).on(this));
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
            LINE.background(line);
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
            var screen = java.util.Arrays.stream(GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices())
                    .map(device -> device.getDefaultConfiguration())
                    .filter(config -> config.getBounds().contains(x, y)).findFirst().orElse(getGraphicsConfiguration());
            Rectangle bounds = screen.getBounds();
            Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(screen);
            int px = Math.max(bounds.x + insets.left, Math.min(x, bounds.x + bounds.width - insets.right - w));
            int py = Math.max(bounds.y + insets.top, Math.min(y, bounds.y + bounds.height - insets.bottom) - h);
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

    // ==================== 桌面控制中心主窗口 ====================

    private static final class ControlWindow {
        private final JFrame frame;
        private final URI homeUrl;
        private final String accessCode;
        private final Path dataDir;
        private final Path installDir;
        private final Consumer<ProcessBuilder> shutdown;
        private final JScrollPane bodyScroll;
        private final FlatButton themeBtn;
        private final java.util.EnumMap<Section, FlatButton> navigation = new java.util.EnumMap<>(Section.class);
        private final JLabel pageTitle = label("概览", 23, true, INK);
        private final JLabel scheduleDetail;
        private final FullUpdateChecks updateChecks;
        private final JCheckBox autoCheckBox = checkbox("自动检查更新");
        private final JLabel updateStatus = label("尚未检查 · 仅查询 GitHub 正式版", 12, false, MUTED);
        private final FlatButton checkUpdatesBtn = new FlatButton("检查更新", ButtonStyle.PRIMARY, DesktopGlyph.REFRESH);
        private final FlatButton updateHint = new FlatButton("有新版本", ButtonStyle.TINT, 7, true);
        private final FlatButton releaseAction = new FlatButton("查看说明与下载 ↗", ButtonStyle.TINT);
        private DesktopReleaseCheck.FullRelease availableRelease;
        private final JPanel pages = new JPanel(new CardLayout()) {
            @Override public Dimension getPreferredSize() {
                for (var child : getComponents()) {
                    if (child.isVisible()) {
                        var insets = getInsets();
                        return new Dimension(0, child.getPreferredSize().height + insets.top + insets.bottom);
                    }
                }
                return super.getPreferredSize();
            }
        };
        private final List<PlatformCard> platforms;
        private final JPanel platformDeck = new JPanel(new CardLayout());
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
        private Map<String, Object> visibleSchedule;
        private boolean savingSchedule;
        private volatile long lastAlertIdShown = 0L;
        private boolean alertDialogShowing = false;
        private volatile String lastTrayTone = "";

        private final JLabel headerLiveLabel;
        private final FlatButton scanAllHeaderBtn;
        private final FlatButton openMainBtn;

        private final RoundedCard progressBanner;
        private final JLabel progressTextLabel;
        private final FlatProgressBar progressBar;
        private Banner currentBannerTone = Banner.PROGRESS;
        private double orbPhase = 0.0;
        private final Timer orbAnimTimer;
        private final RoundedCard platformStripCard;

        private final JLabel feedbackLabel;
        private final JLabel resumeMetricValue;
        private final JLabel scheduleMetricValue;
        private final JLabel quotaMetricValue;
        private final QuotaRing quotaRing = new QuotaRing();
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
        private volatile boolean logDrawerOpen = false;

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
            ControlPreferences prefs;
            boolean settingsError = false;
            try {
                prefs = ControlPreferences.read(dataDir);
            } catch (IOException unreadable) {
                prefs = ControlPreferences.DEFAULT;
                settingsError = true;
            }
            this.closePref = prefs.closeAction();

            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (ReflectiveOperationException | javax.swing.UnsupportedLookAndFeelException unavailable) {
                System.err.println("Windows 风格不可用，使用 Swing 默认控件。");
            }

            frame = new JFrame(APP_TITLE + "  v" + version);
            frame.setIconImages(DesktopIcon.windowImages());
            frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);

            JPanel container = new JPanel(new BorderLayout()) {
                @Override protected void paintComponent(Graphics g) {
                    Graphics2D pen = (Graphics2D) g.create();
                    try {
                        pen.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        boolean dark = isDark(this);
                        int w = getWidth();
                        int h = getHeight();
                        Color canvas = CANVAS.on(this);
                        pen.setColor(canvas);
                        pen.fillRect(0, 0, w, h);
                        // Primary violet aurora bloom (matches reference images 1 & 2)
                        pen.setPaint(new RadialGradientPaint(w * .44f, 42f, Math.max(1f, w * .72f),
                                new float[]{0f, 1f}, new Color[]{
                                        dark ? new Color(76, 38, 152, 132) : HAZE.on(this),
                                        new Color(canvas.getRed(), canvas.getGreen(), canvas.getBlue(), 0)}));
                        pen.fillRect(0, 0, w, h);
                        // Secondary soft amethyst/lilac mist on the right
                        pen.setPaint(new RadialGradientPaint(w * .88f, h * .24f, Math.max(1f, w * .48f),
                                new float[]{0f, 1f}, new Color[]{
                                        dark ? new Color(122, 54, 218, 72) : new Color(248, 224, 255, 135),
                                        new Color(canvas.getRed(), canvas.getGreen(), canvas.getBlue(), 0)}));
                        pen.fillRect(0, 0, w, h);
                    } finally {
                        pen.dispose();
                    }
                }
            };

            JPanel rail = new JPanel(new BorderLayout()) {
                @Override protected void paintComponent(Graphics g) {
                    Graphics2D pen = (Graphics2D) g.create();
                    try {
                        boolean dark = isDark(this);
                        Color base = CARD.on(this);
                        pen.setPaint(new GradientPaint(0, 0, dark ? new Color(0x1a1533) : base,
                                0, getHeight(), dark ? new Color(0x110e24) : new Color(0xfaf8ff)));
                        pen.fillRect(0, 0, getWidth(), getHeight());
                        pen.setColor(LINE.on(this));
                        pen.drawLine(getWidth() - 1, 0, getWidth() - 1, getHeight());
                    } finally {
                        pen.dispose();
                    }
                }
            };
            rail.setOpaque(false);
            rail.setBorder(new EmptyBorder(24, 14, 16, 14));
            rail.setPreferredSize(new Dimension(184, 0));
            JPanel top = stack();
            JPanel brand = row(10);
            brand.setBorder(new EmptyBorder(0, 5, 0, 0));
            brand.add(new JLabel(new ImageIcon(DesktopIcon.scaled(40, null))), BorderLayout.WEST);
            JPanel brandText = stack();
            brandText.add(label("Get Job", 19, true, INK));
            brandText.add(Box.createVerticalStrut(2));
            brandText.add(versionBadge(version));
            brand.add(brandText);
            append(top, brand, 32);

            for (Section page : Section.values()) {
                FlatButton item = new FlatButton(page.title, ButtonStyle.NAV, page.glyph);
                item.addActionListener(e -> showSection(page));
                item.setMnemonic(KeyEvent.VK_1 + page.ordinal());
                item.setToolTipText(page.title + "  (Alt+" + (page.ordinal() + 1) + ")");
                navigation.put(page, item);
                append(top, item, 6);
            }
            rail.add(top, BorderLayout.NORTH);
            JPanel windowActions = stack();
            trayBtn = new FlatButton("最小化到托盘", ButtonStyle.NAV, DesktopGlyph.TRAY);
            trayBtn.setToolTipText("隐藏窗口，保留本机服务和定时任务");
            trayBtn.addActionListener(e -> minimizeToTray());
            quitBtn = new FlatButton("安全退出 Get Job", ButtonStyle.NAV, DesktopGlyph.POWER);
            quitBtn.addActionListener(e -> confirmAndExit());
            append(windowActions, trayBtn, 2);
            append(windowActions, quitBtn, 0);
            rail.add(windowActions, BorderLayout.SOUTH);
            container.add(rail, BorderLayout.WEST);

            JPanel main = row(0);
            JPanel header = row(12);
            header.setBorder(new EmptyBorder(22, 28, 18, 24));
            header.add(pageTitle, BorderLayout.CENTER);
            JPanel health = actions();
            headerLiveLabel = label("● 本机服务启动中", 12, false, MUTED);
            stopAllBtn = new FlatButton("全部停止", ButtonStyle.DANGER, 9);
            stopAllBtn.setVisible(false);
            stopAllBtn.setEnabled(false);
            stopAllBtn.addActionListener(e -> stopAllNow());
            updateHint.setVisible(false);
            updateHint.addActionListener(e -> showSection(Section.ABOUT));
            health.add(updateHint);
            health.add(Box.createHorizontalStrut(10));
            health.add(headerLiveLabel);
            health.add(Box.createHorizontalStrut(12));
            health.add(stopAllBtn);
            header.add(health, BorderLayout.EAST);
            main.add(header, BorderLayout.NORTH);

            // Service status is shared; opening either mode does not start a platform task.
            JPanel overview = stack();
            progressBanner = new RoundedCard(ACCENT_BG, ACCENT_LINE, 20) {
                @Override protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    try {
                        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        int w = getWidth();
                        int h = getHeight();
                        int arc = 40;
                        boolean dark = isDark(this);
                        if (currentBannerTone == Banner.GUIDE || currentBannerTone == Banner.PROGRESS) {
                            Color c1 = dark ? new Color(0x2c1d54) : new Color(0xf3ecff);
                            Color c2 = dark ? new Color(0x1a1335) : new Color(0xfbf9ff);
                            g2.setPaint(new GradientPaint(0, 0, c1, w, h, c2));
                            g2.fill(new RoundRectangle2D.Double(0, 0, w, h, arc, arc));
                            // Soft radiant top-right bloom inside the hero banner
                            g2.setPaint(new RadialGradientPaint(w - 92f, h * .5f, 155f, new float[]{0f, 1f}, new Color[]{
                                    dark ? new Color(138, 76, 248, 86) : new Color(188, 150, 255, 84),
                                    new Color(140, 82, 245, 0)}));
                            g2.fill(new RoundRectangle2D.Double(0, 0, w, h, arc, arc));
                            // Top glass highlight + glowing rim
                            g2.setColor(dark ? new Color(192, 154, 255, 115) : new Color(214, 198, 255, 235));
                            g2.setStroke(new BasicStroke(1f));
                            g2.draw(new RoundRectangle2D.Double(0.5, 0.5, w - 1, h - 1, arc, arc));
                        } else {
                            super.paintComponent(g);
                        }
                        if (getWidth() - progressTextLabel.getPreferredSize().width > 200) {
                            drawOrbit(g2, this, orbPhase, anyRunningNow, currentBannerTone == Banner.WARNING);
                        }
                    } finally {
                        g2.dispose();
                    }
                }
            };
            progressBanner.setLayout(new BorderLayout(0, 13));
            progressBanner.setBorder(new EmptyBorder(20, 23, 20, 22));
            JPanel lead = stack();
            lead.add(label("本机服务与任务状态", 21, true, INK));
            lead.add(Box.createVerticalStrut(8));
            progressTextLabel = label("正在启动本机服务和简历数据库…", 13, false, ACCENT_INK);
            progressTextLabel.setIcon(DesktopGlyph.SCAN);
            progressTextLabel.setIconTextGap(7);
            progressTextLabel.setMinimumSize(new Dimension(0, 22));
            progressTextLabel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
            lead.add(progressTextLabel);
            progressBanner.add(lead, BorderLayout.NORTH);
            progressBar = new FlatProgressBar();
            progressBar.setIndeterminate(true);
            progressBar.setColors(ACCENT_LINE, ACCENT);
            progressBanner.add(progressBar, BorderLayout.CENTER);
            append(overview, progressBanner, 12);

            JPanel launch = actions();
            openMainBtn = new FlatButton("启动中…", ButtonStyle.PRIMARY, 10);
            openMainBtn.setEnabled(false);
            openMainBtn.setToolTipText("在浏览器中打开「今天」，不会启动平台任务");
            openMainBtn.addActionListener(e -> openRoute("/#today", true));
            copyBtn = new FlatButton("复制访问码", ButtonStyle.GHOST, DesktopGlyph.COPY);
            copyBtn.setToolTipText("打开工作台时会尝试复制。复制失败可点此重试，成功后在浏览器按 Ctrl+V。");
            copyBtn.addActionListener(e -> setFeedback(copyToClipboard()));
            launch.add(openMainBtn);
            launch.add(Box.createHorizontalStrut(10));
            launch.add(copyBtn);
            var modes = new JPanel(new GridLayout(1, 2, 12, 0));
            modes.setOpaque(false);
            modes.add(modeCard("整理与跟进（手动）", "整理岗位和简历，由你在原渠道联系。", launch));
            var platformEntry = new FlatButton("查看平台与任务", ButtonStyle.SECONDARY, 10);
            platformEntry.setToolTipText("仅进入平台控制页，不会启动抓岗、沟通或申请");
            platformEntry.addActionListener(e -> showSection(Section.PLATFORMS));
            var platformActions = actions();
            platformActions.add(platformEntry);
            modes.add(modeCard("平台任务（自动化）", "预览不联系；自动沟通或申请会对外操作。", platformActions));
            append(overview, modes, 14);

            resumeMetricValue = new JLabel("加载中…");
            scheduleMetricValue = new JLabel("加载中…");
            quotaMetricValue = new JLabel("加载中…");
            var metrics = card(new GridLayout(1, 3, 14, 0));
            metrics.add(metricBlock("使用的简历", resumeMetricValue, DesktopGlyph.FILE));
            metrics.add(metricBlock("定时计划", scheduleMetricValue, DesktopGlyph.CALENDAR));
            metrics.add(metricBlock("对外操作 · 近1小时 / 今日", quotaMetricValue, quotaRing));
            append(overview, metrics, 22);

            bossCard = new PlatformCard("BOSS 直聘", "boss", "/boss");
            liepinCard = new PlatformCard("猎聘", "liepin", "/liepin");
            job51Card = new PlatformCard("前程无忧", "51job", "/51job");
            zhilianCard = new PlatformCard("智联招聘", "zhilian", "/zhilian");
            platforms = List.of(bossCard, liepinCard, job51Card, zhilianCard);
            append(overview, label("平台状态", 16, true, INK), 10);
            platformStripCard = card(new GridBagLayout());
            GridBagConstraints gc = new GridBagConstraints();
            gc.gridy = 0;
            gc.fill = GridBagConstraints.BOTH;
            int col = 0;
            for (int i = 0; i < platforms.size(); i++) {
                gc.gridx = col++;
                gc.weightx = 1.0;
                platformStripCard.add(platforms.get(i).summary(), gc);
                if (i < platforms.size() - 1) {
                    gc.gridx = col++;
                    gc.weightx = 0.0;
                    JLabel chev = new JLabel(DesktopGlyph.CHEVRON);
                    ACCENT.foreground(chev);
                    chev.setBorder(new EmptyBorder(0, 2, 0, 2));
                    platformStripCard.add(chev, gc);
                }
            }
            append(overview, platformStripCard, 22);

            poolBtn = new FlatButton("候选岗位 ↗", ButtonStyle.SECONDARY, DesktopGlyph.BRIEFCASE);
            poolBtn.setEnabled(false);
            poolBtn.setToolTipText("查看招聘方活跃记录、用工风险和筛选原因，按需复评");
            poolBtn.addActionListener(e -> openRoute("/candidates", true));
            assistantBtn = new FlatButton("AI 求职助理 ↗", ButtonStyle.SECONDARY, DesktopGlyph.SPARK);
            assistantBtn.setEnabled(false);
            assistantBtn.addActionListener(e -> openRoute("/assistant", true));
            resumeBtn = new FlatButton("简历核对 ↗", ButtonStyle.SECONDARY, DesktopGlyph.FILE);
            resumeBtn.setEnabled(false);
            resumeBtn.addActionListener(e -> openRoute("/resume-import", true));
            append(overview, label("常用入口", 16, true, INK), 10);
            JPanel quick = new JPanel(new GridLayout(1, 3, 12, 0));
            quick.setOpaque(false);
            quick.add(resumeBtn);
            quick.add(poolBtn);
            quick.add(assistantBtn);
            quick.setPreferredSize(new Dimension(0, 46));
            append(overview, quick, 0);
            pages.add(overview, Section.OVERVIEW.name());

            JPanel jobs = stack();
            JPanel tabs = new JPanel(new GridLayout(1, 4, 8, 0));
            tabs.setOpaque(false);
            tabs.setPreferredSize(new Dimension(0, 48));
            for (PlatformCard platform : platforms) {
                tabs.add(platform.selector);
                platformDeck.add(platform, platform.key);
            }
            platformDeck.setOpaque(false);
            selectPlatform(bossCard);
            append(jobs, tabs, 12);
            append(jobs, platformDeck, 16);

            scanAllHeaderBtn = new FlatButton("全平台预览", ButtonStyle.SECONDARY, DesktopGlyph.SCAN);
            scanAllHeaderBtn.setEnabled(false);
            scanAllHeaderBtn.addActionListener(e -> startAllPlatformsScan());
            shortcuts = workspaceShortcuts(path -> openRoute(path, false));
            var queue = card(new BorderLayout(0, 14));
            queue.add(setting("跨平台预览", "抓取已登录平台的岗位供核对，不联系招聘方。", scanAllHeaderBtn), BorderLayout.NORTH);
            JPanel results = actions();
            for (var shortcut : shortcuts) {
                results.add(Box.createHorizontalStrut(8));
                results.add(shortcut);
            }
            queue.add(setting("核对结果", "回顾最近一轮，或核实已发出的操作。", results), BorderLayout.CENTER);
            toggleScheduleBtn = new FlatButton("开启定时", ButtonStyle.TINT, 10);
            toggleScheduleBtn.setEnabled(false);
            toggleScheduleBtn.addActionListener(e -> toggleScheduleEnabled());
            scheduleDetail = label("正在读取定时计划…", 12, false, MUTED);
            queue.add(setting("定时任务", scheduleDetail, toggleScheduleBtn), BorderLayout.SOUTH);
            append(jobs, queue, 16);

            JPanel policy = stack();
            var policyToggle = new FlatButton("展开投递策略", ButtonStyle.GHOST, DesktopGlyph.SLIDERS);
            policyToggle.addActionListener(e -> {
                boolean expand = !policy.isVisible();
                policy.setVisible(expand);
                policyToggle.setText(expand ? "收起投递策略" : "展开投递策略");
                if (expand) reveal(policy);
            });
            append(jobs, policyToggle, 8);
            policy.setVisible(false);
            scoreMinusBtn = new FlatButton("-5", ButtonStyle.PILL_IDLE, 7, true);
            scoreMinusBtn.setEnabled(false);
            scoreMinusBtn.addActionListener(e -> adjustMinScore(-5));
            scoreValuePill = new JLabel("70 分");
            scoreValuePill.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 12));
            ACCENT_INK.foreground(scoreValuePill);
            scoreValuePill.setBorder(new EmptyBorder(0, 6, 0, 6));
            scorePlusBtn = new FlatButton("+5", ButtonStyle.PILL_IDLE, 7, true);
            scorePlusBtn.setEnabled(false);
            scorePlusBtn.addActionListener(e -> adjustMinScore(5));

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

            var strategy = card(new BorderLayout(0, 14));
            JPanel score = actions();
            score.add(scoreMinusBtn);
            score.add(scoreValuePill);
            score.add(scorePlusBtn);
            strategy.add(setting("AI 最低匹配分", "对启用 AI 评分的平台生效。", score), BorderLayout.NORTH);
            JPanel pace = actions();
            for (var choice : List.of(paceRecoveryBtn, paceConservativeBtn, paceBalancedBtn, paceFastBtn)) {
                pace.add(Box.createHorizontalStrut(5));
                pace.add(choice);
            }
            strategy.add(setting("执行节奏", "调整任务间隔和限额。", pace), BorderLayout.CENTER);
            strategy.add(setting("重复投递", "跳过其他平台已投过的同公司同类岗位。", dedupToggleBtn), BorderLayout.SOUTH);
            append(policy, strategy, 0);
            jobs.add(policy);
            pages.add(jobs, Section.PLATFORMS.name());

            JPanel settings = stack();
            themeBtn = new FlatButton("深色", ButtonStyle.SECONDARY, DesktopGlyph.MOON);
            themeBtn.addActionListener(e -> toggleTheme());
            closePrefCycleBtn = new FlatButton(closePrefLabel(closePref), ButtonStyle.SECONDARY, 9);
            closePrefCycleBtn.addActionListener(e -> chooseClosePreference());
            autoStartBox = checkbox("开机自启并驻留托盘");
            autoStartBox.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 13));
            INK.foreground(autoStartBox);
            autoStartBox.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            boolean installedExeAvailable = Files.isRegularFile(installDir.resolve("GetJob.exe"));
            autoStartBox.setEnabled(false);
            var preferences = card(new BorderLayout(0, 17));
            preferences.add(setting("桌面外观", "仅更改控制中心、对话框和托盘菜单。", themeBtn), BorderLayout.NORTH);
            preferences.add(setting("关闭窗口时", "选择点窗口右上角 × 后的操作。", closePrefCycleBtn), BorderLayout.CENTER);
            preferences.add(setting("随 Windows 启动", "仅对当前 Windows 账户生效。", autoStartBox), BorderLayout.SOUTH);
            append(settings, preferences, 17);

            aiBtn = new FlatButton("AI 与通知 ↗", ButtonStyle.SECONDARY, DesktopGlyph.SLIDERS);
            aiBtn.setEnabled(false);
            aiBtn.addActionListener(e -> openRoute("/ai-config", true));
            dirBtn = new FlatButton("资料目录", ButtonStyle.SECONDARY, DesktopGlyph.FOLDER);
            dirBtn.setToolTipText("本机资料：" + dataDir + "；个人进度和消息分类保存在原浏览器");
            dirBtn.addActionListener(e -> openDataDir());
            logToggleBtn = new FlatButton("实时日志", ButtonStyle.SECONDARY, DesktopGlyph.LOG);
            logToggleBtn.addActionListener(e -> toggleLogDrawer());
            var tools = card(new BorderLayout(0, 17));
            tools.add(setting("模型与消息", "在工作台设置 AI 服务和通知渠道。", aiBtn), BorderLayout.NORTH);
            tools.add(setting("个人资料", dataDir.toString(), dirBtn), BorderLayout.CENTER);
            tools.add(setting("运行诊断", "查看最近 120 行日志，或打开完整文件。", logToggleBtn), BorderLayout.SOUTH);
            append(settings, tools, 14);
            logDrawer = new RoundedCard(LOG_BG, LINE, 14);
            logDrawer.setLayout(new BorderLayout());
            logDrawer.setAlignmentX(0f);
            logDrawer.setMinimumSize(new Dimension(0, LOG_DRAWER_HEIGHT));
            logDrawer.setPreferredSize(new Dimension(0, LOG_DRAWER_HEIGHT));
            logDrawer.setMaximumSize(new Dimension(Integer.MAX_VALUE, LOG_DRAWER_HEIGHT));
            logDrawer.setVisible(false);

            JPanel drawerHead = new JPanel(new BorderLayout());
            drawerHead.setOpaque(false);
            drawerHead.setBorder(new EmptyBorder(6, 12, 6, 10));
            JLabel drawerTitle = new JLabel("实时运行日志    最近 120 行 · 自动刷新", DesktopGlyph.LOG, JLabel.LEFT);
            drawerTitle.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 12));
            ACCENT_INK.foreground(drawerTitle);
            JPanel drawerBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
            drawerBtns.setOpaque(false);
            FlatButton openExtLogBtn = new FlatButton("打开完整文件", ButtonStyle.SECONDARY, 6, true);
            openExtLogBtn.addActionListener(e -> openLogFileExternal());
            drawerBtns.add(openExtLogBtn);
            drawerHead.add(drawerTitle, BorderLayout.WEST);
            drawerHead.add(drawerBtns, BorderLayout.EAST);

            logTextArea = new JTextArea();
            logTextArea.setEditable(false);
            LOG_BG.background(logTextArea);
            LOG_INK.foreground(logTextArea);
            logTextArea.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 12));
            logTextArea.setLineWrap(true);
            logTextArea.setWrapStyleWord(false);
            logTextArea.setBorder(new EmptyBorder(6, 10, 6, 10));
            JScrollPane logScroll = new JScrollPane(logTextArea);
            styleScrollBar(logScroll.getVerticalScrollBar());
            logScroll.setOpaque(false);
            LOG_BG.background(logScroll.getViewport());
            logScroll.setBorder(new EmptyBorder(0, 5, 7, 5));

            logDrawer.add(drawerHead, BorderLayout.NORTH);
            logDrawer.add(logScroll, BorderLayout.CENTER);
            settings.add(logDrawer);
            settings.add(Box.createVerticalStrut(2));

            uninstallBtn = new FlatButton("安全卸载", ButtonStyle.DANGER_OUTLINE, 9);
            uninstallBtn.setEnabled(false);
            uninstallBtn.setToolTipText("仅卸载已核实的安装版。也可退出后从 Windows 设置卸载。");
            uninstallBtn.addActionListener(e -> confirmUninstall(version));
            var maintenance = card(new BorderLayout());
            maintenance.add(setting("卸载 Get Job", "仅移除程序，保留简历、配置、密钥和登录资料。", uninstallBtn));
            append(settings, maintenance, 0);
            pages.add(settings, Section.SETTINGS.name());
            updateChecks = new FullUpdateChecks(() -> new DesktopReleaseCheck().checkFull(version), this::showUpdateState);
            autoCheckBox.setSelected(prefs.autoCheck());
            pages.add(aboutPage(version), Section.ABOUT.name());

            pages.setOpaque(false);
            pages.setBorder(new EmptyBorder(1, 28, 14, 28));
            bodyScroll = new JScrollPane(pages, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                    JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
            bodyScroll.setBorder(null);
            bodyScroll.setOpaque(false);
            bodyScroll.getViewport().setOpaque(false);
            styleScrollBar(bodyScroll.getVerticalScrollBar());
            bodyScroll.getVerticalScrollBar().setUnitIncrement(32);
            main.add(bodyScroll, BorderLayout.CENTER);
            feedbackLabel = label("需要解锁时，点「复制访问码」，提示成功后在浏览器中按 Ctrl+V。", 12, false, MUTED);
            feedbackLabel.setIcon(DesktopGlyph.SHIELD);
            feedbackLabel.setIconTextGap(7);
            feedbackLabel.setBorder(new EmptyBorder(8, 29, 17, 22));
            main.add(feedbackLabel, BorderLayout.SOUTH);
            container.add(main, BorderLayout.CENTER);
            showSection(Section.OVERVIEW);

            int contentWidth = 814;
            container.setPreferredSize(new Dimension(contentWidth, 0));
            JScrollPane page = new JScrollPane(container, JScrollPane.VERTICAL_SCROLLBAR_NEVER,
                    JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);
            page.setBorder(null);
            styleScrollBar(page.getHorizontalScrollBar());
            page.getHorizontalScrollBar().setUnitIncrement(32);
            frame.setContentPane(page);
            applyTheme(prefs.dark());
            if (settingsError) setFeedback("无法读取桌面偏好，已恢复默认值。原设置未改动，请检查资料目录。");
            frame.pack();
            Rectangle usable = usableBounds();
            Insets trim = frame.getInsets();
            int minWidth = contentWidth + trim.left + trim.right;
            int width = Math.min(Math.max(960, minWidth), usable.width);
            int height = Math.min(688, usable.height);
            frame.setMinimumSize(new Dimension(Math.min(minWidth, usable.width), Math.min(465, usable.height)));
            frame.setBounds(usable.x + (usable.width - width) / 2, usable.y + (usable.height - height) / 2, width, height);
            revealFocusedActions(container);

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
                        autoStartBox.setEnabled(true);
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
            orbAnimTimer = new Timer(33, e -> {
                if (shuttingDownUi || !frame.isShowing() || (frame.getExtendedState() & Frame.ICONIFIED) != 0) return;
                orbPhase = (orbPhase + (anyRunningNow ? 0.068 : 0.03)) % (Math.PI * 200.0);
                if (progressBanner.isShowing()) progressBanner.repaint();
                if (anyRunningNow && platformStripCard.isShowing()) platformStripCard.repaint();
            });
            orbAnimTimer.start();
            updateChecks.setAutomatic(prefs.autoCheck());
        }

        private enum Section {
            OVERVIEW("概览", DesktopGlyph.HOME), PLATFORMS("平台与任务", DesktopGlyph.GRID),
            SETTINGS("设置", DesktopGlyph.SETTINGS), ABOUT("关于与更新", DesktopGlyph.INFO);

            final String title;
            final DesktopGlyph glyph;
            Section(String title, DesktopGlyph glyph) {
                this.title = title;
                this.glyph = glyph;
            }
        }

        private void showSection(Section page) {
            if (page != Section.SETTINGS && logDrawerOpen) toggleLogDrawer();
            navigation.forEach((id, item) -> item.setSelected(id == page));
            pageTitle.setText(page.title);
            updateHint.setVisible(availableRelease != null && page != Section.ABOUT);
            ((CardLayout) pages.getLayout()).show(pages, page.name());
            bodyScroll.getViewport().setViewPosition(new Point());
            pages.revalidate();
        }

        private void selectPlatform(PlatformCard next) {
            for (var platform : platforms) platform.selector.setSelected(platform == next);
            ((CardLayout) platformDeck.getLayout()).show(platformDeck, next.key);
        }

        private static JLabel label(String text, int size, boolean bold, DesktopTone color) {
            var value = new JLabel(text);
            value.setAlignmentX(0f);
            value.setFont(new Font("Microsoft YaHei UI", bold ? Font.BOLD : Font.PLAIN, size));
            color.foreground(value);
            return value;
        }

        private static JPanel row(int gap) {
            JPanel panel = new JPanel(new BorderLayout(gap, 0));
            panel.setAlignmentX(0f);
            panel.setOpaque(false);
            return panel;
        }

        private static JPanel stack() {
            JPanel panel = new JPanel();
            panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
            panel.setAlignmentX(0f);
            panel.setOpaque(false);
            return panel;
        }

        private static JPanel actions() {
            JPanel panel = new JPanel();
            panel.setLayout(new BoxLayout(panel, BoxLayout.X_AXIS));
            panel.setAlignmentX(0f);
            panel.setOpaque(false);
            return panel;
        }

        private static RoundedCard card(java.awt.LayoutManager layout) {
            var panel = new RoundedCard(CARD, LINE, 16);
            panel.setLayout(layout);
            panel.setBorder(new EmptyBorder(18, 21, 18, 21));
            panel.setAlignmentX(0f);
            return panel;
        }

        private static JPanel modeCard(String title, String description, JPanel controls) {
            var panel = card(new BorderLayout(0, 7));
            panel.setBorder(new EmptyBorder(12, 14, 12, 14));
            panel.add(label(title, 15, true, INK), BorderLayout.NORTH);
            panel.add(label(description, 12, false, MUTED), BorderLayout.CENTER);
            panel.add(controls, BorderLayout.SOUTH);
            return panel;
        }

        private static void append(JPanel column, JComponent block, int gap) {
            block.setAlignmentX(0f);
            clampHeight(block);
            column.add(block);
            if (gap > 0) column.add(Box.createVerticalStrut(gap));
        }

        private static JPanel setting(String caption, String description, JComponent control) {
            return setting(caption, label(description, 12, false, MUTED), control);
        }

        private static JPanel setting(String caption, JLabel description, JComponent control) {
            var panel = row(12);
            var lines = new JPanel(new BorderLayout(0, 4));
            lines.setOpaque(false);
            lines.add(label(caption, 14, true, INK), BorderLayout.NORTH);
            description.setToolTipText(description.getText());
            lines.add(description);
            panel.add(lines);
            var right = actions();
            right.add(control);
            panel.add(right, BorderLayout.EAST);
            return panel;
        }

        private static void reveal(JComponent block) {
            SwingUtilities.invokeLater(() -> {
                if (block.isShowing()) block.scrollRectToVisible(new Rectangle(0, 0, block.getWidth(), block.getHeight()));
            });
        }

        private JPanel aboutPage(String version) {
            JPanel about = stack();
            var product = card(new BorderLayout(18, 0));
            product.add(new JLabel(new ImageIcon(DesktopIcon.scaled(64, null))), BorderLayout.WEST);
            var intro = stack();
            intro.add(label("Get Job   v" + version, 20, true, INK));
            intro.add(Box.createVerticalStrut(6));
            intro.add(label("Windows x64 全功能版   ·   个人非商业试用", 13, false, ACCENT_INK));
            intro.add(Box.createVerticalStrut(5));
            intro.add(label("在本机整理简历、筛选岗位，跟踪沟通和面试进度。", 13, false, MUTED));
            product.add(intro);
            append(about, product, 16);

            var releases = new RoundedCard(CARD, LINE, 16) {
                @Override public Dimension getMaximumSize() {
                    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
                }
            };
            releases.setAlignmentX(0f);
            releases.setLayout(new BorderLayout(0, 15));
            releases.setBorder(new EmptyBorder(18, 21, 18, 21));
            var controls = actions();
            var historyBtn = new FlatButton("更新记录 ↗", ButtonStyle.GHOST);
            historyBtn.setToolTipText("在浏览器中查看本分支正式版与历史发行说明");
            historyBtn.addActionListener(e -> confirmReleasePage(null));
            controls.add(historyBtn);
            controls.add(Box.createHorizontalStrut(6));
            checkUpdatesBtn.addActionListener(e -> updateChecks.checkNow());
            controls.add(checkUpdatesBtn);
            releases.add(setting("版本更新", updateStatus, controls), BorderLayout.NORTH);

            autoCheckBox.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 13));
            INK.foreground(autoCheckBox);
            autoCheckBox.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            autoCheckBox.addActionListener(e -> saveUpdatePreference());
            releases.add(setting("后台提醒", "开启后，启动时及每 6 小时向 GitHub 查询正式版，不自动安装。",
                    autoCheckBox), BorderLayout.CENTER);
            releaseAction.addActionListener(e -> {
                if (availableRelease != null) confirmReleasePage(availableRelease);
            });
            releaseAction.setVisible(false);
            releases.add(releaseAction, BorderLayout.SOUTH);
            about.add(releases);
            about.add(Box.createVerticalStrut(16));

            var credits = card(new BorderLayout(0, 14));
            credits.add(setting("原项目作者", "loks666 / get_jobs", label("GET JOBS", 13, true, MUTED)), BorderLayout.NORTH);
            credits.add(setting("本分支维护", "Doctoryian / get_jobs 及贡献者",
                    label("PolyForm Noncommercial 1.0.0", 12, false, MUTED)), BorderLayout.CENTER);
            var folder = new FlatButton("打开安装目录", ButtonStyle.SECONDARY, DesktopGlyph.FOLDER);
            folder.addActionListener(e -> openDirectory(installDir, "安装目录"));
            credits.add(setting("安装位置", installDir.toString(), folder), BorderLayout.SOUTH);
            append(about, credits, 0);
            return about;
        }

        private void saveUpdatePreference() {
            boolean enabled = autoCheckBox.isSelected();
            try {
                ControlPreferences.saveAutoCheck(dataDir, enabled);
                updateChecks.setAutomatic(enabled);
                setFeedback(enabled ? "已开启自动检查，只查询公开版本信息，不会自动下载安装包。"
                        : "已关闭自动检查。仍可随时手动检查更新。");
            } catch (IOException failure) {
                autoCheckBox.setSelected(!enabled);
                setFeedback("无法保存更新偏好，已保留原设置。请检查资料目录。");
            }
        }

        private void showUpdateState(FullUpdateChecks.State state) {
            if (shuttingDownUi) return;
            boolean checking = state.status() == FullUpdateChecks.Status.CHECKING;
            checkUpdatesBtn.setEnabled(!checking);
            checkUpdatesBtn.setText(checking ? "检查中…" : "检查更新");
            boolean found = state.status() == FullUpdateChecks.Status.AVAILABLE;
            String time = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"));
            String text = switch (state.status()) {
                case IDLE -> "自动检查已关闭，可手动重试。";
                case CHECKING -> "正在查询 GitHub 正式版…";
                case CURRENT -> time + "  ·  正式版 v" + state.release().version() + "，无需更新";
                case FAILED -> time + "  ·  未能核实正式版，请稍后重试";
                case AVAILABLE -> time + "  ·  发现新版本 v" + state.release().version();
            };
            updateStatus.setText(text);
            updateStatus.setToolTipText(text);
            (state.status() == FullUpdateChecks.Status.FAILED ? WARNING_INK : found ? ACCENT_INK : MUTED)
                    .foreground(updateStatus);
            availableRelease = found ? state.release() : null;
            releaseAction.setVisible(found);
            updateHint.setVisible(found && !navigation.get(Section.ABOUT).isSelected());
            if (found) {
                String version = availableRelease.version();
                updateHint.setText("有新版 v" + version);
                releaseAction.setText("查看 v" + version + " 说明与下载 ↗");
                if (state.automatic() && autoCheckBox.isSelected()) {
                    try {
                        if (ControlPreferences.markAnnounced(dataDir, version) && trayIcon != null) {
                            trayIcon.displayMessage("Get Job 有新版本 v" + version,
                                    "进入「关于与更新」查看说明，是否安装由你决定。", TrayIcon.MessageType.INFO);
                        }
                    } catch (IOException failure) {
                        setFeedback("发现新版本，未能保存提醒记录。请前往「关于与更新」查看。");
                    }
                }
            }
            pages.revalidate();
            pages.repaint();
        }

        private void confirmReleasePage(DesktopReleaseCheck.FullRelease release) {
            URI uri = release == null ? URI.create(DesktopReleaseCheck.RELEASES_PAGE) : release.page();
            String tip = release == null ? "在浏览器中查看 Doctoryian/get_jobs 的更新记录。"
                    : "将打开 Doctoryian/get_jobs 的 v" + release.version() + " 正式版页面。\n"
                    + "下载 GetJob-" + release.version() + "-full-windows-x64.msi，核对 SHA-256 后退出程序再安装。";
            DialogResult result = FlatDialog.show(frame, "前往 GitHub？",
                    tip + "\n\n不会自动下载、安装或上传本机求职资料。",
                    false, null, new String[]{"取消", "打开发布页 ↗"},
                    new ButtonStyle[]{ButtonStyle.SECONDARY, ButtonStyle.PRIMARY});
            if (result.buttonIndex() != 1 || shuttingDownUi) return;
            actionExecutor.execute(() -> {
                try {
                    Desktop.getDesktop().browse(uri);
                    SwingUtilities.invokeLater(() -> setFeedback("已请求在浏览器中打开 GitHub 发布页。"));
                } catch (IOException | RuntimeException failure) {
                    SwingUtilities.invokeLater(() -> setFeedback("无法打开浏览器，请手动访问：" + uri));
                }
            });
        }

        private static void drawOrbit(Graphics2D graphics, JComponent card, double phase, boolean running, boolean warning) {
            var pen = (Graphics2D) graphics.create();
            try {
                pen.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                pen.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                boolean dark = isDark(card);
                int w = card.getWidth();
                int h = card.getHeight();
                pen.clip(new RoundRectangle2D.Double(1, 1, w - 2, h - 2, 40, 40));
                double cx = w - 92.0;
                double cy = h * 0.5 + Math.sin(phase * 0.85) * 2.4;
                pen.translate(cx, cy);

                double pulse = 1.0 + Math.sin(phase * 1.1) * 0.05;
                Color primaryGlow = warning ? new Color(244, 63, 94)
                        : running ? new Color(180, 108, 255) : new Color(149, 98, 248);

                // Outer luminous cosmic halo
                float haloR = (float) (92.0 * pulse);
                pen.setPaint(new RadialGradientPaint(0, 0, haloR, new float[]{0f, 0.55f, 1f}, new Color[]{
                        new Color(primaryGlow.getRed(), primaryGlow.getGreen(), primaryGlow.getBlue(), dark ? 115 : 72),
                        new Color(primaryGlow.getRed(), primaryGlow.getGreen(), primaryGlow.getBlue(), dark ? 38 : 24),
                        new Color(primaryGlow.getRed(), primaryGlow.getGreen(), primaryGlow.getBlue(), 0)}));
                pen.fill(new Ellipse2D.Double(-haloR, -haloR, haloR * 2, haloR * 2));

                // Dual 3D tilted orbital rings with smoothly orbiting glowing satellites
                double[][] orbits = {
                        {-0.38, 66.0, 20.0, phase * 0.9, 1.0},
                        {0.44, 58.0, 24.0, -phase * 0.65 + 2.1, 0.65}
                };
                for (double[] o : orbits) {
                    var ringPen = (Graphics2D) pen.create();
                    try {
                        ringPen.rotate(o[0]);
                        double rx = o[1], ry = o[2];
                        int alpha = (int) ((dark ? 130 : 95) * o[4]);
                        ringPen.setColor(new Color(dark ? 214 : 138, dark ? 182 : 98, 255, alpha));
                        ringPen.setStroke(new BasicStroke(1.25f));
                        ringPen.draw(new Ellipse2D.Double(-rx, -ry, rx * 2, ry * 2));

                        double sx = Math.cos(o[3]) * rx;
                        double sy = Math.sin(o[3]) * ry;
                        ringPen.setPaint(new RadialGradientPaint((float) sx, (float) sy, 8f,
                                new float[]{0f, 1f}, new Color[]{
                                        new Color(255, 255, 255, 220),
                                        new Color(188, 138, 255, 0)}));
                        ringPen.fill(new Ellipse2D.Double(sx - 8, sy - 8, 16, 16));
                        ringPen.setColor(Color.WHITE);
                        ringPen.fill(new Ellipse2D.Double(sx - 2.6, sy - 2.6, 5.2, 5.2));
                    } finally {
                        ringPen.dispose();
                    }
                }

                // Translucent frosted glass sphere (matches reference images 1 & 2)
                double r = 34.0;
                pen.setPaint(new RadialGradientPaint(-8f, -10f, (float) (r * 1.45),
                        new float[]{0f, 0.45f, 0.85f, 1f},
                        dark ? new Color[]{new Color(0x8e5cf6), new Color(0x45228a), new Color(0x231347), new Color(0xc79bff)}
                             : new Color[]{new Color(0xffffff), new Color(0xb996ff), new Color(0x8c57eb), new Color(0xf4dbff)}));
                pen.fill(new Ellipse2D.Double(-r, -r, r * 2, r * 2));

                // Top-left glossy specular crescent inside orb
                pen.setPaint(new GradientPaint(0, (float) -r, new Color(255, 255, 255, dark ? 105 : 195),
                        0, 0, new Color(255, 255, 255, 0)));
                pen.fill(new Ellipse2D.Double(-r * 0.72, -r * 0.84, r * 1.44, r * 0.9));

                // Outer frosted rim on sphere
                pen.setColor(dark ? new Color(224, 188, 255, 210) : new Color(255, 255, 255, 235));
                pen.setStroke(new BasicStroke(1.3f));
                pen.draw(new Ellipse2D.Double(-r, -r, r * 2, r * 2));

                // Luminous inner core
                double cr = 21.0;
                pen.setPaint(new RadialGradientPaint(0, 4f, (float) cr,
                        new float[]{0f, 1f},
                        dark ? new Color[]{new Color(0x6e3cd6), new Color(0x221242)}
                             : new Color[]{new Color(0x5c30c8), new Color(0x9a69f8)}));
                pen.fill(new Ellipse2D.Double(-cr, -cr, cr * 2, cr * 2));

                // Radiant 4-point center star inside the orb
                double starScale = 0.94 + Math.sin(phase * 1.6) * 0.06;
                var starPen = (Graphics2D) pen.create();
                try {
                    starPen.scale(starScale, starScale);
                    starPen.setPaint(new GradientPaint(0, -15, Color.WHITE, 0, 15, new Color(0xe7d6ff)));
                    var star = new Path2D.Double();
                    star.moveTo(0, -14.5);
                    star.curveTo(2.4, -4.5, 4.5, -2.4, 14.5, 0);
                    star.curveTo(4.5, 2.4, 2.4, 4.5, 0, 14.5);
                    star.curveTo(-2.4, 4.5, -4.5, 2.4, -14.5, 0);
                    star.curveTo(-4.5, -2.4, -2.4, -4.5, 0, -14.5);
                    starPen.fill(star);
                } finally {
                    starPen.dispose();
                }

                // Gently twinkling companion micro-stars
                int twinkleA = 145 + (int) (Math.sin(phase * 1.8) * 90);
                int twinkleB = 145 + (int) (Math.cos(phase * 1.4) * 90);
                pen.setColor(new Color(dark ? 255 : 155, dark ? 245 : 112, 255, Math.max(40, Math.min(255, twinkleA))));
                DesktopGlyph.SPARK.draw(pen, 26, -42, 16);
                pen.setColor(new Color(dark ? 235 : 148, dark ? 215 : 104, 255, Math.max(40, Math.min(255, twinkleB))));
                DesktopGlyph.SPARK.draw(pen, -52, 20, 12);
            } finally {
                pen.dispose();
            }
        }

        private Rectangle usableBounds() {
            var screen = frame.getGraphicsConfiguration();
            Rectangle bounds = screen.getBounds();
            Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(screen);
            return new Rectangle(bounds.x + insets.left, bounds.y + insets.top,
                    bounds.width - insets.left - insets.right, bounds.height - insets.top - insets.bottom);
        }

        private static void revealFocusedActions(java.awt.Container panel) {
            for (Component child : panel.getComponents()) {
                if (child instanceof FlatButton || child instanceof JCheckBox) {
                    child.addFocusListener(new java.awt.event.FocusAdapter() {
                        @Override public void focusGained(java.awt.event.FocusEvent event) {
                            JComponent control = (JComponent) event.getComponent();
                            control.scrollRectToVisible(new Rectangle(0, 0, control.getWidth(), control.getHeight()));
                        }
                    });
                } else if (child instanceof java.awt.Container parent) {
                    revealFocusedActions(parent);
                }
            }
        }

        private void applyTheme(boolean dark) {
            themeBtn.setText(dark ? "切换到浅色" : "切换到深色");
            themeBtn.setIcon(dark ? DesktopGlyph.SUN : DesktopGlyph.MOON);
            themeBtn.setToolTipText(themeBtn.getText() + "主题（仅桌面控制中心）");
            DesktopTone.apply(frame.getRootPane(), dark);
            if (flatTrayMenu != null) DesktopTone.apply(flatTrayMenu.getRootPane(), dark);
            logTextArea.setSelectionColor(ACCENT_LINE.on(logTextArea));
            logTextArea.setSelectedTextColor(INK.on(logTextArea));
        }

        private void toggleTheme() {
            boolean dark = !isDark(frame);
            try {
                ControlPreferences.saveDark(dataDir, dark);
                applyTheme(dark);
                setFeedback("桌面已切换为" + (dark ? "深色" : "浅色") + "主题。浏览器中的主题保持不变。");
            } catch (IOException failure) {
                setFeedback("桌面主题未更改，无法保存偏好。请检查资料目录。");
            }
        }

        private boolean rememberCloseAction(String next) {
            try {
                ControlPreferences.saveClose(dataDir, next);
                closePref = next;
                closePrefCycleBtn.setText(closePrefLabel(next));
                setFeedback("已更新关闭按钮默认动作：" + closePrefLabel(next));
                return true;
            } catch (IOException failure) {
                setFeedback("无法保存关闭偏好，窗口已保留。请检查资料目录，或取消勾选后再关闭。");
                return false;
            }
        }

        private static String closePrefLabel(String pref) {
            return switch (pref) {
                case "tray" -> "关闭时: 最小化到托盘";
                case "exit" -> "关闭时: 直接安全退出";
                default -> "关闭时: 每次询问";
            };
        }

        private void chooseClosePreference() {
            DialogResult result = FlatDialog.show(frame, "点关闭按钮时",
                    "最小化到托盘会保留后台服务；安全退出会先停止任务。\n选择后立即保存。按 Esc 取消。",
                    false, null, new String[]{"每次询问", "最小化到托盘", "直接安全退出"},
                    new ButtonStyle[]{ButtonStyle.SECONDARY, ButtonStyle.TINT, ButtonStyle.SECONDARY});
            if (result.buttonIndex() >= 0) rememberCloseAction(List.of("ask", "tray", "exit").get(result.buttonIndex()));
        }

        void toggleLogDrawer() {
            logDrawerOpen = !logDrawerOpen;
            logDrawer.setVisible(logDrawerOpen);
            logToggleBtn.setText(logDrawerOpen ? "收起日志" : "实时日志");
            logToggleBtn.setButtonStyle(logDrawerOpen ? ButtonStyle.TINT : ButtonStyle.SECONDARY);
            if (logDrawerOpen) {
                refreshLogDrawerAsync();
                reveal(logDrawer);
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
                headerLiveLabel.setToolTipText(homeUrl.toString());
                SUCCESS_INK.foreground(headerLiveLabel);
                openMainBtn.setText("打开工作台 ↗");
                openMainBtn.setEnabled(true);
                uninstallBtn.setEnabled(Files.isRegularFile(installDir.resolve("app/.package")));
                scanAllHeaderBtn.setEnabled(false);
                poolBtn.setEnabled(true);
                shortcuts.forEach(button -> button.setEnabled(true));
                assistantBtn.setEnabled(true);
                resumeBtn.setEnabled(true);
                aiBtn.setEnabled(true);
                toggleScheduleBtn.setEnabled(false);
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
                setBannerState(Banner.PROGRESS,
                        "正在准备招聘平台，已可打开工作台。",
                        true, 10);
            });
            refreshLiveState();
        }

        void onBackendFailed(String errorMsg) {
            this.backendReady = false;
            setBannerState(Banner.WARNING, errorMsg, false, 0);
            DANGER_INK.foreground(headerLiveLabel);
            headerLiveLabel.setText("× 启动失败 · 设置中可查看日志");
            setFeedback(errorMsg);
            openMainBtn.setText("启动失败");
            openMainBtn.setEnabled(false);
        }

        private enum Banner {
            GUIDE(ACCENT_BG, ACCENT_LINE, ACCENT_INK, DesktopGlyph.SPARK),
            PROGRESS(ACCENT_BG, ACCENT_LINE, ACCENT_INK, DesktopGlyph.SCAN),
            ACTIVE(WARNING_BG, WARNING_LINE, WARNING_INK, DesktopGlyph.INFO),
            WARNING(DANGER_BG, DANGER_LINE, DANGER_INK, DesktopGlyph.ALERT);

            final DesktopTone fill;
            final DesktopTone line;
            final DesktopTone ink;
            final DesktopGlyph icon;

            Banner(DesktopTone fill, DesktopTone line, DesktopTone ink, DesktopGlyph icon) {
                this.fill = fill;
                this.line = line;
                this.ink = ink;
                this.icon = icon;
            }
        }

        private void setBannerState(Banner tone, String text, boolean showBar, int percent) {
            this.currentBannerTone = tone;
            progressBanner.setColors(tone.fill, tone.line);
            tone.ink.foreground(progressTextLabel);
            progressTextLabel.setIcon(tone.icon);
            progressTextLabel.setText(text);
            progressTextLabel.setToolTipText(text);
            progressBar.setVisible(showBar);
            if (showBar) {
                progressBar.setColors(tone.line, tone.ink);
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
            comp.setMinimumSize(new Dimension(0, pref.height));
            comp.setMaximumSize(new Dimension(Integer.MAX_VALUE, pref.height));
        }

        private static JPanel metricBlock(String label, JLabel value, DesktopGlyph glyph) {
            JLabel icon = new JLabel(glyph);
            ACCENT.foreground(icon);
            return metricBlock(label, value, icon);
        }

        private static JPanel metricBlock(String label, JLabel value, JComponent leading) {
            JPanel metric = new JPanel(new BorderLayout(10, 0));
            metric.setOpaque(false);
            metric.add(leading, BorderLayout.WEST);
            JPanel lines = new JPanel(new BorderLayout(0, 3));
            lines.setOpaque(false);
            JLabel caption = new JLabel(label);
            caption.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 12));
            MUTED.foreground(caption);
            value.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 14));
            INK.foreground(value);
            lines.add(caption, BorderLayout.NORTH);
            lines.add(value, BorderLayout.CENTER);
            metric.add(lines, BorderLayout.CENTER);
            return metric;
        }

        private final class PlatformCard extends RoundedCard {
            @java.io.Serial
            private static final long serialVersionUID = -7819639629578206813L;
            private final String key;
            private final String title;
            private final String route;
            private final PlatformAction automatic;
            private final StatusPill statusPill;
            private final FlatButton selector;
            private final JLabel overviewStatus = label("等待启动", 12, false, MUTED);
            private final FlatButton configBtn;
            private final FlatButton scanBtn;
            private final FlatButton selectBtn;
            private final JLabel capacity = new JLabel();
            private final FlatButton actionBtn;
            private boolean loggedIn = false;
            private boolean running = false;
            private DesktopGlyph.PlatformBadge badgeState = DesktopGlyph.PlatformBadge.IDLE;
            private JPanel summaryBlock;

            PlatformCard(String title, String key, String route) {
                super(CARD, LINE, 16);
                this.key = key;
                this.title = title;
                this.route = route;
                this.automatic = platformAction(key);
                selector = new FlatButton(title, ButtonStyle.PLATFORM);
                selector.setIcon(DesktopGlyph.platform(key));
                selector.addActionListener(e -> selectPlatform(this));
                setLayout(new BorderLayout(0, 11));
                setBorder(new EmptyBorder(18, 20, 18, 20));

                JPanel top = new JPanel(new BorderLayout(8, 0));
                top.setOpaque(false);
                JLabel nameLbl = new JLabel(title, DesktopGlyph.platform(key), JLabel.LEFT);
                nameLbl.setIconTextGap(9);
                nameLbl.setFont(new Font("Microsoft YaHei UI", Font.BOLD, 15));
                INK.foreground(nameLbl);
                statusPill = new StatusPill("● 等待启动…");
                setStatus("● 等待启动…", ACCENT_BG, ACCENT_INK);
                top.add(nameLbl, BorderLayout.WEST);
                capacity.setFont(new Font("Microsoft YaHei UI", Font.PLAIN, 12));
                MUTED.foreground(capacity);
                capacity.setHorizontalAlignment(JLabel.CENTER);
                top.add(capacity, BorderLayout.CENTER);
                top.add(statusPill, BorderLayout.EAST);

                JPanel actions = new JPanel();
                actions.setLayout(new BoxLayout(actions, BoxLayout.X_AXIS));
                actions.setOpaque(false);

                configBtn = new FlatButton("平台设置 ↗", ButtonStyle.SECONDARY, DesktopGlyph.SETTINGS);
                configBtn.setEnabled(false);
                configBtn.addActionListener(e -> openRoute(route, true));
                actions.add(configBtn);
                actions.add(Box.createHorizontalStrut(8));

                scanBtn = new FlatButton("抓岗预览", ButtonStyle.SECONDARY, 8);
                scanBtn.setEnabled(false);
                scanBtn.setToolTipText("抓取 " + title + " 岗位供本人核对，不发消息、不提交申请");
                scanBtn.addActionListener(e -> startPlatform(key, title, true));
                actions.add(scanBtn);
                actions.add(Box.createHorizontalStrut(8));

                selectBtn = new FlatButton("核对候选 ↗", ButtonStyle.SECONDARY, 8);
                selectBtn.setEnabled(false);
                selectBtn.setToolTipText("打开候选列表，逐岗核对后再勾选；打开列表不会联系招聘方");
                selectBtn.addActionListener(e -> openRoute("/candidates?platform=" + key, true));
                actions.add(selectBtn);
                actions.add(Box.createHorizontalStrut(8));

                actionBtn = new FlatButton("等待启动…", ButtonStyle.SECONDARY, 8);
                actionBtn.setEnabled(false);
                actionBtn.addActionListener(e -> onPrimaryAction());
                actions.add(Box.createHorizontalGlue());
                actions.add(actionBtn);

                add(top, BorderLayout.NORTH);
                add(label("预览不联系招聘方；" + automatic.label() + "会重新找岗，不限于勾选岗位。", 12, false, MUTED));
                add(actions, BorderLayout.SOUTH);
            }

            JPanel summary() {
                JPanel block = new JPanel(new BorderLayout(9, 0)) {
                    private boolean hover = false;
                    {
                        setOpaque(false);
                        setBorder(new EmptyBorder(6, 7, 6, 7));
                        setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                        setToolTipText("点击前往「平台与任务」查看 " + title);
                        addMouseListener(new MouseAdapter() {
                            @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                            @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                            @Override public void mouseClicked(MouseEvent e) {
                                showSection(Section.PLATFORMS);
                                selectPlatform(PlatformCard.this);
                            }
                        });
                    }
                    @Override protected void paintComponent(Graphics g) {
                        if (hover) {
                            Graphics2D g2 = (Graphics2D) g.create();
                            try {
                                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                                g2.setColor(SUBTLE.on(this));
                                g2.fill(new RoundRectangle2D.Double(0, 0, getWidth(), getHeight(), 16, 16));
                                g2.setColor(ACCENT_LINE.on(this));
                                g2.draw(new RoundRectangle2D.Double(0.5, 0.5, getWidth() - 1, getHeight() - 1, 16, 16));
                            } finally {
                                g2.dispose();
                            }
                        }
                        super.paintComponent(g);
                    }
                };
                block.add(new JLabel(DesktopGlyph.platformTile(key, () -> badgeState, () -> orbPhase)), BorderLayout.WEST);
                var text = stack();
                text.add(label(title, 13, true, INK));
                text.add(Box.createVerticalStrut(3));
                text.add(overviewStatus);
                block.add(text, BorderLayout.CENTER);
                this.summaryBlock = block;
                return block;
            }

            private void setStatus(String text, DesktopTone background, DesktopTone ink) {
                statusPill.setTone(text, background, ink);
                overviewStatus.setText(text);
                ink.foreground(overviewStatus);
                selector.setToolTipText(title + " · " + text);
            }

            void setConfigEnabled(boolean enabled) {
                configBtn.setEnabled(enabled);
                selectBtn.setEnabled(enabled);
            }

            void applyCapacity(PlatformAvailability state) {
                capacity.setText(state.caption());
                capacity.setToolTipText(state.explanation());
                (state.deliver() ? MUTED : WARNING_INK).foreground(capacity);
                if (running || !loggedIn) return;
                if (!state.preview()) scanBtn.setEnabled(false);
                if (!state.deliver()) actionBtn.setEnabled(false);
                scanBtn.setToolTipText(state.preview() ? "只抓岗供核对，不发消息、不提交申请" : state.explanation());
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
                boolean warmingUp = !platformReady && browserWarming;
                configBtn.setVisible(isLoggedIn || isRunning || warmingUp || transitionText != null);

                if (transitionText != null) {
                    this.badgeState = DesktopGlyph.PlatformBadge.RUNNING;
                    setStatus("● " + transitionText.replace("…", ""), WARNING_BG, WARNING_INK);
                    actionBtn.setText(transitionText);
                    actionBtn.setButtonStyle(transitionText.contains("停止") ? ButtonStyle.DANGER : ButtonStyle.ORANGE);
                    actionBtn.setEnabled(false);
                    scanBtn.setEnabled(false);
                } else if (isRunning) {
                    this.badgeState = DesktopGlyph.PlatformBadge.RUNNING;
                    setStatus("● 运行中", WARNING_BG, WARNING_INK);
                    actionBtn.setText("停止");
                    actionBtn.setButtonStyle(ButtonStyle.DANGER);
                    actionBtn.setEnabled(true);
                    actionBtn.setToolTipText("点击安全停止当前平台任务");
                    scanBtn.setEnabled(false);
                } else if (warmingUp) {
                    this.badgeState = DesktopGlyph.PlatformBadge.WARMING;
                    setStatus("● 预热中…", ACCENT_BG, ACCENT_INK);
                    actionBtn.setText("预热中…");
                    actionBtn.setButtonStyle(ButtonStyle.SECONDARY);
                    actionBtn.setEnabled(false);
                    scanBtn.setEnabled(false);
                } else if (isLoggedIn) {
                    this.badgeState = DesktopGlyph.PlatformBadge.LOGGED_IN;
                    setStatus("● 已登录", SUCCESS_BG, SUCCESS_INK);
                    if (anotherPlatformBusy) {
                        actionBtn.setText("等待空闲");
                        actionBtn.setButtonStyle(ButtonStyle.SECONDARY);
                        actionBtn.setEnabled(false);
                        actionBtn.setToolTipText("另一平台或队列正在使用受控浏览器，请先点击「停止」再切换");
                        scanBtn.setEnabled(false);
                    } else {
                        actionBtn.setText(automatic.label());
                        actionBtn.setButtonStyle(ButtonStyle.TINT);
                        actionBtn.setEnabled(true);
                        actionBtn.setToolTipText("按已保存的条件重新找岗。" + automatic.effect());
                        scanBtn.setEnabled(true);
                    }
                } else {
                    this.badgeState = DesktopGlyph.PlatformBadge.IDLE;
                    setStatus("○ 未登录", SUBTLE, MUTED);
                    actionBtn.setText("登录与设置 ↗");
                    actionBtn.setButtonStyle(ButtonStyle.TINT);
                    actionBtn.setEnabled(backendReady);
                    actionBtn.setToolTipText("打开平台页面，登录或修改求职条件");
                    scanBtn.setEnabled(false);
                }
                if (summaryBlock != null) summaryBlock.repaint();
                revalidate();
                repaint();
            }

            private void onPrimaryAction() {
                if (shuttingDownUi || !backendReady) return;
                if (running) {
                    stopPlatform(key, title);
                } else if (loggedIn) {
                    DialogResult answer = FlatDialog.show(frame, "在" + title + "启动" + automatic.label() + "？",
                            "将按已保存的条件重新找岗，不限于勾选的岗位。" + automatic.effect() + "\n\n"
                                    + "请先核对平台登录账号。只想看岗位，请取消后用「抓岗预览」。",
                            true, null, new String[]{"取消", "确认启动" + automatic.label()},
                            new ButtonStyle[]{ButtonStyle.SECONDARY, ButtonStyle.PRIMARY});
                    if (answer.buttonIndex() == 1 && !shuttingDownUi && loggedIn && !running
                            && !anyRunningNow && actionBtn.isEnabled() && actionBtn.getText().equals(automatic.label())) {
                        startPlatform(key, title, false);
                    }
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
                        case "ALL_STOP" -> anyRun;
                        default -> false;
                    };
                    if (!keyRunning) {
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
                boolean invalidAi = sched.get("aiConfigError") != null;
                boolean manualOnly = (invalidAi || Boolean.TRUE.equals(sched.get("noAiKey"))) && "deliver".equals(sched.get("mode"));
                String timesText = String.valueOf(sched.getOrDefault("timesText", "09:30"));
                String modeStr = "deliver".equals(sched.get("mode")) ? "自动沟通或申请" : "仅预览";
                int todayCount = (sched.get("todayDeliveredCount") instanceof Number n) ? n.intValue() : 0;
                int dailyLimit = (sched.get("dailyLimit") instanceof Number n) ? n.intValue() : 15;
                int pendingHigh = (prof.get("pendingHighScoreCount") instanceof Number n) ? n.intValue() : 0;
                String schedText = sched.get("scheduleError") != null ? "配置待核实"
                        : invalidAi && manualOnly ? "AI 配置异常 · 自动任务不执行"
                        : manualOnly ? (enabled ? "规则已开 · 无 AI 不执行" : "无 AI · 可设定时预览")
                        : enabled ? (timesText + " · " + modeStr) : "未开启 · " + modeStr;

                AccountRiskService riskSvc = ctx.getBean(AccountRiskService.class);
                Map<String, Object> risk = riskSvc.buildStatusSnapshot(sched, pendingHigh, pace);
                int hourlyLimit = ((Number) risk.get("hourlyLimit")).intValue();
                String healthLevel = String.valueOf(risk.getOrDefault("healthLevel", "healthy"));
                risk.put("previewReserve", prof.getOrDefault("previewReserve", 0));
                var availability = platformAvailability(sched, risk, true);
                var shared = platformAvailability(sched, risk, false);
                boolean pendingReview = sched.get("pendingDelivery") != null && !Boolean.TRUE.equals(sched.get("busy"));
                var lastBossRun = bossSvc.lastRun();
                int hourlyCount = (risk.get("hourlyCount") instanceof Number n) ? n.intValue() : 0;
                boolean hasAlert = Boolean.TRUE.equals(risk.get("activeAlert"));
                long alertId = (risk.get("alertId") instanceof Number n) ? n.longValue() : 0L;
                String alertPlatform = String.valueOf(risk.getOrDefault("alertPlatform", ""));
                String alertReason = String.valueOf(risk.getOrDefault("alertReason", ""));
                String alertAt = String.valueOf(risk.getOrDefault("alertAt", ""));

                boolean knownQuota = sched.get("todayDeliveredCount") != null && risk.get("hourlyCount") != null;
                String quotaText = knownQuota ? hourlyCount + " / " + hourlyLimit + "     ·     " + todayCount + " / " + dailyLimit
                        : "额度待核实";

                final String finalPendingKey = pendingKey;
                final String finalPendingLbl = pendingLbl;
                String activeName = (queueRun && queueLbl != null && !queueLbl.isBlank())
                        ? queueLbl
                        : (bRun ? "BOSS 直聘" : (lRun ? "猎聘" : (jRun ? "前程无忧" : (zRun ? "智联招聘" : "队列任务"))));
                boolean anyLoggedIn = bLogin || lLogin || jLogin || zLogin;

                SwingUtilities.invokeLater(() -> {
                    if (shuttingDownUi) return;
                    visibleSchedule = sched;
                    boolean busyLock = anyRun || Boolean.TRUE.equals(sched.get("busy")) || finalPendingKey != null;
                    bossCard.updateState(bReady, warming, bLogin, bRun, busyLock && !bRun,
                            "boss".equals(finalPendingKey) ? finalPendingLbl : null);
                    bossCard.applyCapacity(availability);
                    liepinCard.updateState(lReady, warming, lLogin, lRun, busyLock && !lRun,
                            "liepin".equals(finalPendingKey) ? finalPendingLbl : null);
                    job51Card.updateState(jReady, warming, jLogin, jRun, busyLock && !jRun,
                            "51job".equals(finalPendingKey) ? finalPendingLbl : null);
                    zhilianCard.updateState(zReady, warming, zLogin, zRun, busyLock && !zRun,
                            "zhilian".equals(finalPendingKey) ? finalPendingLbl : null);

                    liepinCard.applyCapacity(shared);
                    job51Card.applyCapacity(shared);
                    zhilianCard.applyCapacity(shared);
                    scanAllHeaderBtn.setEnabled(!busyLock && !warming && shared.preview()
                            && ((bLogin && availability.preview()) || lLogin || jLogin || zLogin));
                    stopAllBtn.setVisible(anyRun || "ALL_STOP".equals(finalPendingKey));
                    stopAllBtn.setEnabled(anyRun && !"ALL_STOP".equals(finalPendingKey));
                    stopAllBtn.setText("ALL_STOP".equals(finalPendingKey) ? "停止中…" : "全部停止");

                    resumeMetricValue.setText(resumeText);
                    resumeMetricValue.setToolTipText("默认绑定：" + boundLabel + "（多简历自动路由：" + (autoRoute ? "开启" : "关闭") + "）");
                    scheduleMetricValue.setText(schedText);
                    scheduleDetail.setText(schedText);
                    scheduleDetail.setToolTipText(schedText);
                    (enabled && !manualOnly ? SUCCESS_INK : MUTED).foreground(scheduleMetricValue);
                    scheduleMetricValue.setToolTipText(schedText);
                    quotaMetricValue.setText(quotaText);
                    quotaRing.updateQuota(todayCount, dailyLimit, healthLevel);
                    quotaRing.setVisible(knownQuota);
                    quotaRing.setToolTipText(knownQuota ? "今日对外操作：" + todayCount + " / " + dailyLimit
                            + " · 近1小时：" + hourlyCount + " / " + hourlyLimit + "；含待核实占位，不代表简历送达" : "额度暂不可用");
                    ("alert".equals(healthLevel) ? DANGER_INK
                            : ("caution".equals(healthLevel) ? WARNING_INK : SUCCESS_INK)).foreground(quotaMetricValue);
                    quotaMetricValue.setToolTipText(String.valueOf(risk.getOrDefault("healthSummary", "")));
                    poolBtn.setText(pendingHigh > 0 ? ("候选岗位 (" + pendingHigh + ") ↗") : "候选岗位 ↗");

                    toggleScheduleBtn.setText(savingSchedule ? "保存中…" : enabled ? "暂停定时" : "开启定时");
                    toggleScheduleBtn.setButtonStyle(enabled ? ButtonStyle.SECONDARY : ButtonStyle.TINT);
                    toggleScheduleBtn.setEnabled(!savingSchedule && sched.get("scheduleRevision") != null && (enabled || !manualOnly));
                    toggleScheduleBtn.setToolTipText(invalidAi && manualOnly ? String.valueOf(sched.get("aiConfigError"))
                            : manualOnly ? "可到网页设置定时预览；原自动规则开启时，接入 AI 后会在后续时段恢复。" : null);

                    scoreValuePill.setText(minScore + " 分");
                    paceRecoveryBtn.setButtonStyle("recovery".equals(pace) ? ButtonStyle.PILL_ACTIVE : ButtonStyle.PILL_IDLE);
                    paceConservativeBtn.setButtonStyle("conservative".equals(pace) ? ButtonStyle.PILL_ACTIVE : ButtonStyle.PILL_IDLE);
                    paceBalancedBtn.setButtonStyle("balanced".equals(pace) ? ButtonStyle.PILL_ACTIVE : ButtonStyle.PILL_IDLE);
                    paceFastBtn.setButtonStyle("fast".equals(pace) ? ButtonStyle.PILL_ACTIVE : ButtonStyle.PILL_IDLE);
                    dedupToggleBtn.setText(dedup ? "跨平台去重: 开" : "跨平台去重: 关");
                    dedupToggleBtn.setButtonStyle(dedup ? ButtonStyle.PILL_ACTIVE : ButtonStyle.PILL_IDLE);

                    updateTrayIconTone(hasAlert || pendingReview ? "alert" : (anyRun ? "running" : "idle"));

                    if (hasAlert) {
                        setBannerState(Banner.WARNING,
                                "● 需人工接管（" + alertPlatform + "）：" + alertReason,
                                false, 0);
                        if (alertId > 0 && alertId != lastAlertIdShown && !alertDialogShowing) {
                            lastAlertIdShown = alertId;
                            showHumanTakeoverAlertDialog(alertPlatform, alertReason, alertAt);
                        }
                    } else if (pendingReview) {
                        setBannerState(Banner.WARNING, "上次操作待核实，已暂停投递并保留额度。请打开「候选岗位」逐项核实。", false, 0);
                    } else if (finalPendingKey != null) {
                        setBannerState(Banner.ACTIVE,
                                "正在处理操作（" + (finalPendingLbl == null ? "请稍候" : finalPendingLbl) + "），请等待当前步骤退出，勿重复点击…",
                                true, -1);
                    } else if (anyRun) {
                        setBannerState(Banner.ACTIVE,
                                "运行中：" + activeName + "（已锁定其他平台防浏览器冲突，随时可点「停止」或「全部停止」）",
                                true, -1);
                    } else if (warming) {
                        int pct = Math.min(95, Math.max(12, (doneSteps * 100) / totalSteps));
                        setBannerState(Banner.PROGRESS,
                                "准备招聘平台 · " + stageText,
                                true, pct);
                    } else if (initErr != null && !initErr.isBlank()) {
                        setBannerState(Banner.WARNING,
                                "浏览器引擎预热提醒：" + initErr + "（点击平台操作时会自动重试）",
                                false, 0);
                    } else {
                        String readyMsg = pendingHigh > 0 ? "有 " + pendingHigh + " 个达标候选，打开「候选岗位」逐项核对后再决定是否联系。"
                                : anyLoggedIn ? "前往「平台与任务」预览岗位，不会发出消息。" : "在「平台与任务」登录招聘平台，再预览匹配岗位。";
                        if (!shared.deliver()) {
                            setBannerState(Banner.WARNING, shared.explanation(), false, 0);
                        } else if (!availability.deliver()) {
                            setBannerState(Banner.ACTIVE,
                                    "BOSS · " + availability.explanation(), false, 0);
                        } else if (lastBossRun != null) {
                            String summary = "上次 BOSS " + lastBossRun.brief();
                            boolean paused = lastBossRun.stopReason() != null;
                            setBannerState(paused ? Banner.ACTIVE : Banner.GUIDE, summary, false, 100);
                            progressTextLabel.setToolTipText(lastBossRun.summary());
                        } else {
                            setBannerState(Banner.GUIDE, readyMsg, false, 100);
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
                    if (shuttingDownUi) return;
                    visibleSchedule = null;
                    toggleScheduleBtn.setEnabled(false);
                    var unknown = new PlatformAvailability(false, false, "状态待核实", "无法核实任务或额度，请稍后重试");
                    for (var card : List.of(bossCard, liepinCard, job51Card, zhilianCard)) card.applyCapacity(unknown);
                    scanAllHeaderBtn.setEnabled(false);
                    stopAllBtn.setVisible(true);
                    stopAllBtn.setEnabled(true);
                    setFeedback("状态刷新失败，暂不能启动新任务。请核实本机服务，勿重复提交。");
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
            try {
                boolean started = ctx.getBean(ScheduledDeliveryService.class).startQueueRun(
                        "scan", List.of("boss", "liepin", "51job", "zhilian"), null, 20,
                        "桌面一键全平台抓岗", msg -> SwingUtilities.invokeLater(() -> setFeedback(msg)));
                setFeedback(started ? "全平台抓岗已受理。只预览，不发起沟通或申请。" : "已有任务正在运行，本次未启动。");
                if (started) enableStopAll();
            } catch (RuntimeException failure) {
                setFeedback("全平台预览未启动，请检查人工接管提醒和本机服务。");
            } finally {
                refreshLiveState();
            }
        }

        private static JobPlatformService platformService(ConfigurableApplicationContext ctx, String key) {
            return switch (key) {
                case "boss" -> ctx.getBean(BossJobService.class);
                case "liepin" -> ctx.getBean(LiepinJobService.class);
                case "51job" -> ctx.getBean(Job51JobService.class);
                case "zhilian" -> ctx.getBean(ZhilianJobService.class);
                default -> throw new IllegalArgumentException("未知招聘平台");
            };
        }

        private void enableStopAll() {
            stopAllBtn.setVisible(true);
            stopAllBtn.setEnabled(true);
            stopAllBtn.setText("全部停止");
        }

        private void startPlatform(String key, String label, boolean preview) {
            ConfigurableApplicationContext ctx = this.context;
            if (ctx == null || !backendReady || pendingActionPlatform != null) return;
            try {
                JobPlatformService worker = platformService(ctx, key);
                String block = worker.startBlock(preview);
                if (block == null && !preview) block = ctx.getBean(ResumeMatchService.class).automaticStartBlock();
                if (block != null) {
                    setFeedback("未启动：" + block);
                    return;
                }
                Consumer<JobProgressMessage> cb = msg -> SwingUtilities.invokeLater(() -> setFeedback("[" + label + "] " + msg.getMessage()));
                if (!worker.startAsync(preview, preview ? 20 : null, null, cb)) {
                    setFeedback("其他任务尚未退出，本次未启动。");
                    return;
                }
                enableStopAll();
                setFeedback(label + (preview ? "抓岗预览已受理，不发消息、不提交申请。"
                        : platformAction(key).label() + "任务已受理，结果请在原平台核实。"));
            } catch (RuntimeException failure) {
                setFeedback(label + "未能确认受理结果，请先核实当前任务，勿重复提交。");
            } finally {
                refreshLiveState();
            }
        }

        private void stopPlatform(String key, String label) {
            ConfigurableApplicationContext ctx = this.context;
            if (ctx == null || !backendReady) return;
            try {
                var service = platformService(ctx, key);
                if (!service.isRunning()) {
                    setFeedback(label + "当前没有运行中的任务。");
                    return;
                }
                service.stopDelivery();
                pendingActionPlatform = key;
                pendingActionLabel = "停止中…";
                setFeedback("已请求停止" + label + "，请等待当前步骤退出。");
            } catch (RuntimeException failure) {
                setFeedback("未能确认停止结果，请先核实任务状态。");
            } finally {
                refreshLiveState();
            }
        }

        private void stopAllNow() {
            ConfigurableApplicationContext ctx = this.context;
            if (ctx == null || !backendReady) return;
            try {
                ctx.getBean(ScheduledDeliveryService.class).stopQueueAndWorkers();
                pendingActionPlatform = "ALL_STOP";
                pendingActionLabel = "停止中…";
                stopAllBtn.setEnabled(false);
                stopAllBtn.setText("停止中…");
                setFeedback("已请求全部停止，等待当前操作退出。点击结果不明时请到候选岗位核实。");
            } catch (RuntimeException failure) {
                setFeedback("未能确认全部停止，请检查当前任务状态。");
            } finally {
                refreshLiveState();
            }
        }

        private void toggleScheduleEnabled() {
            ConfigurableApplicationContext ctx = this.context;
            var saved = visibleSchedule;
            if (ctx == null || !backendReady || savingSchedule || saved == null
                    || !(saved.get("scheduleRevision") instanceof String revision)) return;
            boolean enable = !Boolean.TRUE.equals(saved.get("enabled"));
            if (enable && "deliver".equals(saved.get("mode"))) {
                var platforms = (List<?>) saved.get("platforms");
                String labels = String.join("、", platforms.stream().map(Object::toString)
                        .map(ResumeMatchService::platformLabel).toList());
                var answer = FlatDialog.show(frame, "开启定时沟通或申请？",
                        "将按已保存的条件重新找岗，不限于已勾选的岗位。BOSS、猎聘可能发起沟通，前程无忧、智联可能提交申请。沟通不等于简历送达。\n\n"
                                + labels + " · " + (Boolean.TRUE.equals(saved.get("weekdaysOnly")) ? "周一至周五" : "每天")
                                + " " + saved.get("timesText") + " · 共享每日上限 " + saved.get("dailyLimit") + " 个岗位。",
                        true, null, new String[]{"取消", "确认开启定时沟通或申请"},
                        new ButtonStyle[]{ButtonStyle.SECONDARY, ButtonStyle.PRIMARY});
                if (answer.buttonIndex() != 1 || shuttingDownUi) return;
            }
            savingSchedule = true;
            toggleScheduleBtn.setEnabled(false);
            toggleScheduleBtn.setText("保存中…");
            actionExecutor.execute(() -> {
                String feedback;
                try {
                    var result = ctx.getBean(ScheduledDeliveryService.class).updateIfCurrent(revision, enable, null, null, null, null, null,
                            enable && "deliver".equals(saved.get("mode")));
                    if (!Boolean.valueOf(enable).equals(result.get("enabled"))) throw new IllegalStateException("状态不一致");
                    feedback = enable ? "定时规则已开启，运行时仍会核对额度和待核实记录。" : "已暂停定时任务。";
                } catch (ScheduledDeliveryService.Rejected rejected) {
                    feedback = rejected.getMessage();
                } catch (org.springframework.dao.OptimisticLockingFailureException stale) {
                    feedback = "规则已变化，本次未切换。请重新核对时间、平台和模式。";
                } catch (RuntimeException failure) {
                    feedback = "未能核实保存结果，请刷新定时设置后再操作。";
                }
                String message = feedback;
                SwingUtilities.invokeLater(() -> {
                    savingSchedule = false;
                    setFeedback(message);
                    refreshLiveState();
                });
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
                case "alert" -> TRAY_ALERT;
                case "running" -> TRAY_RUNNING;
                default -> TRAY_IDLE;
            };
            String tip = switch (tone) {
                case "alert" -> APP_TITLE + "（需人工接管验证）";
                case "running" -> APP_TITLE + "（平台任务运行中）";
                default -> APP_TITLE + "（风控健康 · 就绪）";
            };
            trayIcon.setImage(DesktopIcon.scaled(16, dot));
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
                                SwingUtilities.invokeLater(() -> setFeedback("已解除人工接管告警，投递前仍须核实额度和操作记录。"));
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
                TrayIcon icon = new TrayIcon(DesktopIcon.scaled(16, TRAY_IDLE), APP_TITLE);
                icon.setImageAutoSize(true);
                flatTrayMenu = new FlatTrayMenu();
                flatTrayMenu.addItem("显示桌面控制中心", false, true, this::showWindow);
                flatTrayMenu.addItem("打开工作台 ↗", false, false, () -> openRoute("/#today", true));
                flatTrayMenu.addItem("平台与任务", false, false, () -> {
                    showSection(Section.PLATFORMS);
                    showWindow();
                });
                flatTrayMenu.addItem("候选岗位 ↗", false, false, () -> openRoute("/candidates", true));
                flatTrayMenu.addDivider();
                flatTrayMenu.addItem("全部停止", true, false, this::stopAllNow);
                flatTrayMenu.addItem("安全退出 Get Job", true, true, this::confirmAndExit);

                DesktopTone.apply(flatTrayMenu.getRootPane(), isDark(frame));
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
            } catch (java.awt.AWTException | RuntimeException failure) {
                if (flatTrayMenu != null) flatTrayMenu.dispose();
                flatTrayMenu = null;
                setFeedback("系统托盘不可用，最小化时将保留任务栏入口。");
            }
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
                    "记住我的选择，下次直接执行（可在「设置」中更改）",
                    new String[]{"取消", "安全退出 Get Job", "最小化到托盘（推荐）"},
                    new ButtonStyle[]{ButtonStyle.SECONDARY, ButtonStyle.DANGER_OUTLINE, ButtonStyle.PRIMARY}
            );
            if (res.buttonIndex() == 2) {
                if (!res.checked() || rememberCloseAction("tray")) minimizeToTray();
            } else if (res.buttonIndex() == 1) {
                if (!res.checked() || rememberCloseAction("exit")) shutdownNow();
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
            setBannerState(Banner.WARNING,
                    "正在安全停止投递任务并关闭本地服务与受控浏览器（约 2–3 秒），请稍候…", true, -1);
            quitBtn.setEnabled(false);
            themeBtn.setEnabled(false);
            closePrefCycleBtn.setEnabled(false);
            uninstallBtn.setEnabled(false);
            autoStartBox.setEnabled(false);
            checkUpdatesBtn.setEnabled(false);
            autoCheckBox.setEnabled(false);
            quitBtn.setText("退出中…");
            trayBtn.setEnabled(false);
            stopAllBtn.setEnabled(false);
            scanAllHeaderBtn.setEnabled(false);
            updateChecks.close();
            poller.shutdownNow();
            actionExecutor.shutdownNow();
            orbAnimTimer.stop();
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
            setFeedback("正在打开 " + target);
            actionExecutor.execute(() -> {
                String copyResult = autoCopyAccessCode ? copyToClipboard() : "";
                if (autoCopyAccessCode) SwingUtilities.invokeLater(() -> setFeedback(copyResult));
                try {
                    if (Desktop.isDesktopSupported()) {
                        Desktop.getDesktop().browse(target);
                    } else {
                        new ProcessBuilder("cmd", "/c", "start", "", target.toString()).start();
                    }
                } catch (Exception e) {
                    SwingUtilities.invokeLater(() -> setFeedback(copyResult + "无法打开浏览器，请手动访问：" + target));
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
            openDirectory(dataDir, "资料目录");
        }

        private void openDirectory(Path directory, String name) {
            setFeedback("正在打开" + name + "…");
            actionExecutor.execute(() -> {
                try {
                    if (!Files.isDirectory(directory)) throw new IOException("Directory unavailable");
                    if (Desktop.isDesktopSupported()) {
                        Desktop.getDesktop().open(directory.toFile());
                    } else {
                        new ProcessBuilder("explorer.exe", directory.toString()).start();
                    }
                    SwingUtilities.invokeLater(() -> setFeedback("已打开" + name + "：" + directory));
                } catch (IOException | RuntimeException failure) {
                    SwingUtilities.invokeLater(() -> setFeedback("无法打开" + name + "：" + directory));
                }
            });
        }

        private String copyToClipboard() {
            return copyAccessCode(accessCode, () -> Toolkit.getDefaultToolkit().getSystemClipboard());
        }
    }
}
