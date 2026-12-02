package com.getjobspreview;

import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.io.ClassPathResource;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.URI;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.ZoneId;
import java.util.HexFormat;

/** Windows application image entry point. It never starts the ordinary recruiting application. */
public final class DesktopLauncher {
    private static final String TITLE = "Get Job 本机工作台";
    private static final int DEFAULT_PORT = 19527;

    private DesktopLauncher() {}

    public static void main(String[] args) {
        boolean headless = args.length == 1 && "--headless".equals(args[0]);
        if (args.length != 0 && !headless) {
            System.err.println("Get Job desktop accepts only --headless or no arguments.");
            System.exit(2);
            return;
        }
        try {
            if (!headless && GraphicsEnvironment.isHeadless()) {
                throw new IllegalArgumentException("当前 Windows 会话没有桌面，请检查启动方式。");
            }
            // Spring Boot defaults to headless; keep the launcher's explicit Windows mode.
            System.setProperty("java.awt.headless", Boolean.toString(headless));
            if (!new ClassPathResource("dist/index.html").exists()) {
                throw new IllegalArgumentException("安装包缺少工作台页面，请重新解压完整压缩包。");
            }
            int port = port(System.getenv("GETJOBS_DESKTOP_PORT"));
            Path database = database(System.getenv("LOCALAPPDATA"));
            String code = accessCode(System.getenv("GETJOBS_LOCAL_ACCESS_CODE"), headless);
            var context = LocalPreviewApplication.openPackaged(database, port, code, ZoneId.systemDefault());
            URI home = URI.create("http://127.0.0.1:" + context.getWebServer().getPort() + "/");
            if (!headless) {
                try {
                    SwingUtilities.invokeAndWait(() -> show(context, home, code));
                } catch (InterruptedException problem) {
                    Thread.currentThread().interrupt();
                    context.close();
                    fail(false, "启动窗口时已中止。");
                } catch (InvocationTargetException problem) {
                    context.close();
                    fail(false, "未能创建启动窗口。请重新启动 Get Job。");
                }
            }
        } catch (IllegalArgumentException problem) {
            fail(headless, problem.getMessage());
        } catch (RuntimeException problem) {
            fail(headless, "未能启动工作台。请检查端口是否被占用、资料目录是否可写，或是否已打开 Get Job。");
        }
    }

    private static Path database(String localAppData) {
        if (localAppData == null || localAppData.isBlank()) {
            throw new IllegalArgumentException("未找到 Windows 本机用户资料目录。");
        }
        if (localAppData.startsWith("\\\\")) {
            throw new IllegalArgumentException("Get Job 资料必须保存在本机 Windows 账户目录。");
        }
        Path base = Path.of(localAppData);
        if (!base.isAbsolute()) {
            throw new IllegalArgumentException("Get Job 资料目录必须是本机绝对路径。");
        }
        return base.normalize().resolve("GetJob").resolve("workspace.db");
    }

    private static int port(String value) {
        if (value == null || value.isBlank()) return DEFAULT_PORT;
        if (value.matches("[0-9]{1,5}")) {
            int port = Integer.parseInt(value);
            if (port >= 1024 && port <= 65535) return port;
        }
        throw new IllegalArgumentException("GETJOBS_DESKTOP_PORT 必须是 1024 到 65535 的本机端口。");
    }

    private static String accessCode(String provided, boolean headless) {
        if (provided != null && !provided.isEmpty()) {
            if (provided.matches("[!-~]{32,128}")) return provided;
            throw new IllegalArgumentException("本机访问码格式不正确。");
        }
        if (headless) throw new IllegalArgumentException("无窗口模式需设置 GETJOBS_LOCAL_ACCESS_CODE。");
        byte[] random = new byte[24];
        new SecureRandom().nextBytes(random);
        return HexFormat.of().formatHex(random);
    }

    private static void show(ServletWebServerApplicationContext context, URI home, String code) {
        var frame = new JFrame(TITLE);
        frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                try {
                    context.close();
                } finally {
                    System.exit(0);
                }
            }
        });
        var panel = new JPanel(new BorderLayout(0, 10));
        panel.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        var address = new JTextField(home.toString(), 28);
        address.setEditable(false);
        var status = new JLabel("仅在这台电脑运行。导入资料时可复制本次访问码。");
        var controls = new JPanel(new FlowLayout(FlowLayout.LEFT));
        var open = new JButton("打开工作台");
        open.addActionListener(event -> browse(home, status));
        var copy = new JButton("复制访问码");
        copy.addActionListener(event -> {
            try {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(code), null);
                status.setText("访问码已复制。下次启动需重新复制。");
            } catch (IllegalStateException problem) {
                status.setText("剪贴板正被占用，请稍后再试。");
            }
        });
        var quit = new JButton("退出 Get Job");
        quit.addActionListener(event -> frame.dispose());
        controls.add(open);
        controls.add(copy);
        controls.add(quit);
        panel.add(status, BorderLayout.NORTH);
        panel.add(address, BorderLayout.CENTER);
        panel.add(controls, BorderLayout.SOUTH);
        frame.setContentPane(panel);
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        browse(home, status);
    }

    private static void browse(URI home, JLabel status) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(home);
                return;
            }
        } catch (IOException | RuntimeException problem) {
            status.setText("未能打开默认浏览器，可复制下方地址手动打开。");
            return;
        }
        status.setText("未找到可用浏览器，可复制下方地址手动打开。");
    }

    private static void fail(boolean headless, String message) {
        if (headless || GraphicsEnvironment.isHeadless()) {
            System.err.println(message);
        } else {
            JOptionPane.showMessageDialog(null, message, TITLE, JOptionPane.ERROR_MESSAGE);
        }
        System.exit(1);
    }
}
