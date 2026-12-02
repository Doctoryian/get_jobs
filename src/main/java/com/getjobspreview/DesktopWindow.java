package com.getjobspreview;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.WindowConstants;
import java.awt.AWTException;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.awt.GraphicsEnvironment;
import java.awt.GridLayout;
import java.awt.Insets;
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
import java.awt.image.BufferedImage;
import java.beans.PropertyChangeListener;
import java.io.IOException;
import java.net.URI;
import java.util.Arrays;

final class DesktopWindow {
    private final JFrame frame = new JFrame(DesktopLauncher.TITLE);
    private final JLabel status = new JLabel("仅在这台电脑运行。需要授权时可复制本次访问码。");
    private final URI home;
    private final DesktopUpdateService updates;
    private final Runnable shutdown;
    private SystemTray tray;
    private TrayIcon icon;
    private JDialog trayMenu;
    private boolean stopping;
    private final PropertyChangeListener trayChanged = event -> SwingUtilities.invokeLater(this::recoverIfTrayLost);

    DesktopWindow(URI home, String code, DesktopUpdateService updates, Runnable shutdown) {
        this.home = home;
        this.updates = updates;
        this.shutdown = shutdown;
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.setIconImage(appIcon());
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) {
                closeWindow();
            }
        });
        var panel = new JPanel(new BorderLayout(0, 10));
        panel.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        var address = new JTextField(home.toString(), 28);
        address.setEditable(false);
        address.getAccessibleContext().setAccessibleName("工作台地址");
        var controls = new JPanel(new FlowLayout(FlowLayout.LEFT));
        controls.add(button("打开工作台", () -> browse(home)));
        var copy = button("复制访问码", () -> copyCode(code));
        copy.setMnemonic(KeyEvent.VK_C);
        controls.add(copy);
        controls.add(button("应用设置", () -> browse(home.resolve("#settings"))));
        controls.add(button("退出 Get Job", this::exit));
        panel.add(status, BorderLayout.NORTH);
        panel.add(address, BorderLayout.CENTER);
        panel.add(controls, BorderLayout.SOUTH);
        frame.setContentPane(panel);
        frame.pack();
        frame.setLocationRelativeTo(null);
    }

    void show() {
        installTray();
        frame.setVisible(true);
        browse(home);
    }

    void notifyUpdate(String version) {
        if (stopping || !version.equals(updates.snapshot().noticeVersion())) return;
        String message = "发现新版本 " + version + "。可在应用设置中查看。";
        status.setText(message);
        if ((!frame.isVisible() || (frame.getExtendedState() & Frame.ICONIFIED) != 0) && hasTray()) {
            icon.displayMessage("Get Job 有新版本", message, TrayIcon.MessageType.INFO);
        }
    }

    private void closeWindow() {
        if (stopping) return;
        var close = updates.snapshot().closeAction();
        if (close == DesktopPreferences.CloseAction.EXIT) {
            exit();
            return;
        }
        boolean canHide = installTray();
        if (close == DesktopPreferences.CloseAction.TRAY && canHide) {
            frame.setVisible(false);
            return;
        }
        var remember = new JCheckBox("记住我的选择（可在应用设置中更改）");
        var explanation = new JLabel(canHide ? "缩到托盘后，Get Job 仍在运行。"
                : "系统托盘不可用，Get Job 不会隐藏窗口。");
        var message = new Object[]{explanation, remember};
        var options = canHide ? new String[]{"缩到托盘", "退出 Get Job", "取消"} : new String[]{"退出 Get Job", "取消"};
        int selected = JOptionPane.showOptionDialog(frame, message, "关闭 Get Job", JOptionPane.DEFAULT_OPTION,
                JOptionPane.QUESTION_MESSAGE, null, options, options[options.length - 1]);
        if (selected < 0 || selected == options.length - 1) return;
        boolean hide = canHide && selected == 0;
        if (hide && !hasTray()) {
            status.setText("系统托盘不可用，窗口已保留。");
            return;
        }
        if (remember.isSelected()) {
            try {
                updates.changeSettings(null, hide ? DesktopPreferences.CloseAction.TRAY : DesktopPreferences.CloseAction.EXIT);
            } catch (IOException problem) {
                JOptionPane.showMessageDialog(frame, "未能保存选择。请检查资料目录，或取消勾选后只关闭这一次。",
                        "未保存关闭偏好", JOptionPane.WARNING_MESSAGE);
                return;
            }
        }
        if (hide) frame.setVisible(false);
        else exit();
    }

    private boolean installTray() {
        if (hasTray()) return true;
        removeTray();
        try {
            if (!SystemTray.isSupported()) return false;
            var target = SystemTray.getSystemTray();
            var candidate = new TrayIcon(frame.getIconImage(), DesktopLauncher.TITLE);
            candidate.setImageAutoSize(true);
            candidate.addActionListener(event -> SwingUtilities.invokeLater(this::restore));
            candidate.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseReleased(MouseEvent event) {
                    if (event.isPopupTrigger() || event.getButton() == MouseEvent.BUTTON3) {
                        Point where = event.getPoint(); // TrayIcon reports screen coordinates.
                        SwingUtilities.invokeLater(() -> showTrayMenu(where));
                    }
                }
            });
            target.add(candidate);
            tray = target;
            icon = candidate;
            tray.addPropertyChangeListener("trayIcons", trayChanged);
            updates.setTrayAvailable(true);
            return true;
        } catch (AWTException | RuntimeException problem) {
            removeTray();
            status.setText("系统托盘不可用；退出可使用窗口内按钮。");
            return false;
        }
    }

    private void showTrayMenu(Point where) {
        if (stopping || !hasTray()) return;
        if (trayMenu == null) trayMenu = createTrayMenu();
        var screen = Arrays.stream(GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices())
                .map(device -> device.getDefaultConfiguration()).filter(configuration -> configuration.getBounds().contains(where))
                .findFirst().orElse(frame.getGraphicsConfiguration());
        var bounds = screen.getBounds();
        var insets = Toolkit.getDefaultToolkit().getScreenInsets(screen);
        int left = Math.max(bounds.x + insets.left,
                Math.min(where.x, bounds.x + bounds.width - insets.right - trayMenu.getWidth()));
        int top = Math.max(bounds.y + insets.top,
                Math.min(where.y, bounds.y + bounds.height - insets.bottom) - trayMenu.getHeight());
        trayMenu.setLocation(left, top);
        trayMenu.setVisible(true);
        trayMenu.toFront();
    }

    private JDialog createTrayMenu() {
        // The Win32 AWT PopupMenu can render CJK as boxes; use the same Swing font fallback as the launcher.
        var menu = new JDialog((Frame) null, "Get Job 托盘菜单", false);
        menu.setUndecorated(true);
        menu.setType(Window.Type.POPUP);
        menu.setAlwaysOnTop(true);
        var panel = new JPanel(new GridLayout(0, 1, 0, 2));
        panel.setBorder(BorderFactory.createCompoundBorder(UIManager.getBorder("PopupMenu.border"),
                BorderFactory.createEmptyBorder(4, 4, 4, 4)));
        addTrayAction(menu, panel, "恢复窗口", this::restore);
        addTrayAction(menu, panel, "打开工作台", () -> browse(home));
        addTrayAction(menu, panel, "应用设置", () -> browse(home.resolve("#settings")));
        addTrayAction(menu, panel, "检查更新", () -> {
            updates.manualCheck();
            browse(home.resolve("#settings/update"));
        });
        addTrayAction(menu, panel, "退出 Get Job", this::exit);
        menu.getRootPane().registerKeyboardAction(event -> menu.setVisible(false),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        menu.addWindowFocusListener(new WindowAdapter() {
            @Override
            public void windowLostFocus(WindowEvent event) {
                menu.setVisible(false);
            }
        });
        menu.setContentPane(panel);
        menu.pack();
        return menu;
    }

    private static void addTrayAction(JDialog menu, JPanel panel, String label, Runnable action) {
        var control = button(label, () -> {
            menu.setVisible(false);
            action.run();
        });
        control.setHorizontalAlignment(SwingConstants.LEADING);
        control.setMargin(new Insets(4, 12, 4, 12));
        panel.add(control);
    }

    private boolean hasTray() {
        return tray != null && icon != null && Arrays.asList(tray.getTrayIcons()).contains(icon);
    }

    private void recoverIfTrayLost() {
        if (stopping || hasTray()) return;
        updates.setTrayAvailable(false);
        if (trayMenu != null) trayMenu.setVisible(false);
        if (!frame.isVisible()) {
            restore();
            status.setText("系统托盘不可用，已恢复启动窗口。");
        }
    }

    private void restore() {
        if (stopping) return;
        frame.setVisible(true);
        frame.setExtendedState(frame.getExtendedState() & ~Frame.ICONIFIED);
        frame.toFront();
    }

    private void removeTray() {
        updates.setTrayAvailable(false);
        if (trayMenu != null) {
            trayMenu.dispose();
            trayMenu = null;
        }
        if (tray == null) return;
        tray.removePropertyChangeListener("trayIcons", trayChanged);
        tray.remove(icon);
        icon = null;
        tray = null;
    }

    private void exit() {
        if (stopping) return;
        stopping = true;
        try {
            removeTray();
            frame.dispose();
            updates.close();
        } finally {
            shutdown.run();
        }
    }

    private void browse(URI target) {
        if (stopping) return;
        try {
            if (Desktop.isDesktopSupported()) {
                var desktop = Desktop.getDesktop();
                if (desktop.isSupported(Desktop.Action.BROWSE)) {
                    desktop.browse(target);
                    return;
                }
            }
        } catch (IOException | RuntimeException problem) {
            status.setText("未能打开默认浏览器，可复制窗口中的地址手动打开。");
            restore();
            return;
        }
        status.setText("未找到可用浏览器，可复制窗口中的地址手动打开。");
        restore();
    }

    private void copyCode(String code) {
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(code), null);
            status.setText("访问码已复制。下次启动需重新复制。");
        } catch (IllegalStateException problem) {
            status.setText("剪贴板正被占用，请稍后再试。");
        }
    }

    private static JButton button(String label, Runnable run) {
        var button = new JButton(label);
        button.addActionListener(event -> run.run());
        return button;
    }

    private static BufferedImage appIcon() {
        var image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        var pen = image.createGraphics();
        try {
            pen.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            pen.setColor(new Color(26, 80, 70));
            pen.fillRoundRect(0, 0, 32, 32, 9, 9);
            pen.setColor(Color.WHITE);
            pen.fillRoundRect(7, 12, 18, 12, 3, 3);
            pen.drawRoundRect(12, 8, 7, 5, 2, 2);
            pen.setColor(new Color(26, 80, 70));
            pen.fillRect(7, 16, 18, 2);
            pen.setColor(Color.WHITE);
            pen.fillRect(14, 15, 4, 4);
        } finally {
            pen.dispose();
        }
        return image;
    }
}
