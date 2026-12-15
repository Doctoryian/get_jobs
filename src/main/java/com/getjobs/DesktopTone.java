package com.getjobs;

import javax.swing.JComponent;
import javax.swing.JRootPane;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;

/** Semantic pairs matching front/app/globals.css. The root pane owns the theme, not the JVM. */
enum DesktopTone {
    CANVAS(0xf8f6ff, 0x0b0918),
    HAZE(0xebe2ff, 0x2d1b57),
    CARD(0xffffff, 0x17142b),
    LINE(0xe0daf4, 0x3b335c),
    CONTROL_LINE(0xd9d2f0, 0x4c4270),
    SUBTLE(0xf5f2fe, 0x211c3a),
    INK(0x211d40, 0xf7f5ff),
    MUTED(0x595672, 0xc2bdd8),
    DISABLED(0x827c97, 0x948cb0),
    ACCENT(0x6336d6, 0xc8aaff),
    ACCENT_INK(0x4b26ab, 0xd8c3ff),
    ACCENT_BG(0xeee7ff, 0x2f2156),
    ACCENT_LINE(0xd6c6ff, 0x624999),
    FOCUS(0x6a40ed, 0xbda0ff),
    SUCCESS_BG(0xe2f8ef, 0x133c36),
    SUCCESS_INK(0x10694f, 0x75ebc0),
    WARNING_BG(0xfff3dc, 0x422f20),
    WARNING_INK(0x92430c, 0xffc17a),
    WARNING_LINE(0xf3d5a4, 0x79502e),
    DANGER_BG(0xfff0f3, 0x442134),
    DANGER_INK(0xb51d45, 0xff9eb6),
    DANGER_LINE(0xf6c2d0, 0x76354e),
    LOG_BG(0xfcfbff, 0x110e21),
    LOG_INK(0x373053, 0xdcd7f1);

    private static final Object DARK = new Object();
    private static final Object FG = new Object();
    private static final Object BG = new Object();
    private final Color light;
    private final Color dark;

    DesktopTone(int light, int dark) {
        this.light = new Color(light);
        this.dark = new Color(dark);
    }

    static boolean isDark(Component component) {
        var root = SwingUtilities.getRootPane(component);
        return root != null && Boolean.TRUE.equals(root.getClientProperty(DARK));
    }

    Color on(Component component) {
        return isDark(component) ? dark : light;
    }

    void foreground(JComponent component) {
        component.putClientProperty(FG, this);
        component.setForeground(on(component));
    }

    void background(JComponent component) {
        component.putClientProperty(BG, this);
        component.setBackground(on(component));
    }

    static void apply(JRootPane root, boolean dark) {
        root.putClientProperty(DARK, dark);
        refresh(root);
        root.repaint();
    }

    // Recolor existing components in place, preserving focus, running tasks, scroll and selection.
    private static void refresh(Component component) {
        if (component instanceof JComponent c) {
            if (c.getClientProperty(FG) instanceof DesktopTone fg) c.setForeground(fg.on(c));
            if (c.getClientProperty(BG) instanceof DesktopTone bg) c.setBackground(bg.on(c));
        }
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) refresh(child);
        }
    }
}
