package com.getjobs;

import javax.swing.Icon;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;

/** Small, resolution-independent line icons and the web sidebar's four platform marks. */
enum DesktopGlyph implements Icon {
    MOON, SUN, TRAY, SCAN, FILE, CALENDAR, METER, COPY, LOG, FOLDER, SLIDERS, SPARK, INFO,
    POWER, ALERT, SHIELD, SETTINGS, BRIEFCASE, HOME, GRID, REFRESH, CHEVRON;

    @Override public int getIconWidth() { return 16; }
    @Override public int getIconHeight() { return 16; }

    @Override public void paintIcon(Component component, Graphics graphics, int x, int y) {
        draw(graphics, x, y, getIconWidth());
    }

    void draw(Graphics graphics, int x, int y, int size) {
        var g = (Graphics2D) graphics.create();
        try {
            g.translate(x, y);
            g.scale(size / 24d, size / 24d);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            switch (this) {
                case HOME -> {
                    line(g, 3, 10, 12, 3, 21, 10, 21, 20, 15, 20, 15, 14, 9, 14, 9, 20, 3, 20, 3, 10);
                }
                case GRID -> {
                    for (int left = 3; left <= 14; left += 11) {
                        for (int top = 3; top <= 14; top += 11) g.drawRoundRect(left, top, 7, 7, 3, 3);
                    }
                }
                case REFRESH -> {
                    for (int i = 0; i < 2; i++) {
                        g.drawArc(4, 4, 16, 16, 28, 132);
                        line(g, 15, 8, 20, 8, 20, 3);
                        g.rotate(Math.PI, 12, 12);
                    }
                }
                case MOON -> {
                    var p = new Path2D.Double();
                    p.moveTo(10, 3);
                    p.curveTo(7, 12, 13, 17, 21, 14);
                    p.curveTo(19, 23, 6, 24, 3.5, 15);
                    p.curveTo(2, 9, 6, 4, 10, 3);
                    g.draw(p);
                }
                case SUN -> {
                    g.drawOval(7, 7, 10, 10);
                    for (int i = 0; i < 8; i++) {
                        g.drawLine(12, 2, 12, 4);
                        g.rotate(Math.PI / 4, 12, 12);
                    }
                }
                case TRAY -> {
                    g.drawLine(12, 3, 12, 14);
                    line(g, 8, 10, 12, 14, 16, 10);
                    line(g, 3, 14, 3, 20, 21, 20, 21, 14);
                }
                case SCAN -> {
                    for (int i = 0; i < 4; i++) {
                        line(g, 3, 8, 3, 4, 4, 3, 8, 3);
                        g.rotate(Math.PI / 2, 12, 12);
                    }
                    g.drawLine(3, 12, 21, 12);
                }
                case FILE -> {
                    line(g, 5, 3, 14, 3, 19, 8, 19, 21, 5, 21, 5, 3);
                    line(g, 14, 3, 14, 8, 19, 8);
                    g.drawLine(9, 12, 15, 12);
                    g.drawLine(9, 16, 14, 16);
                }
                case CALENDAR -> {
                    g.drawRoundRect(3, 5, 18, 16, 4, 4);
                    g.drawLine(3, 10, 21, 10);
                    g.drawLine(8, 3, 8, 7);
                    g.drawLine(16, 3, 16, 7);
                    line(g, 9, 15, 11, 17, 15, 13);
                }
                case METER -> {
                    g.drawArc(3, 5, 18, 18, -25, 230);
                    g.drawLine(12, 14, 16, 10);
                    g.fillOval(10, 12, 4, 4);
                }
                case COPY -> {
                    g.drawRoundRect(8, 8, 13, 13, 4, 4);
                    line(g, 5, 16, 3, 16, 3, 3, 16, 3, 16, 5);
                }
                case LOG -> {
                    g.drawRoundRect(2, 4, 20, 16, 4, 4);
                    line(g, 6, 9, 9, 12, 6, 15);
                    g.drawLine(12, 15, 17, 15);
                }
                case FOLDER -> line(g, 3, 5, 10, 5, 13, 8, 21, 8, 21, 19, 3, 19, 3, 5);
                case SLIDERS -> {
                    for (int i = 0; i < 2; i++) {
                        g.drawLine(3, 7, 6, 7);
                        g.drawOval(6, 4, 6, 6);
                        g.drawLine(12, 7, 21, 7);
                        g.rotate(Math.PI, 12, 12);
                    }
                }
                case SPARK -> {
                    line(g, 10, 4, 12, 11, 19, 13, 12, 15, 10, 22, 8, 15, 1, 13, 8, 11, 10, 4);
                    g.drawLine(18, 2, 18, 8);
                    g.drawLine(15, 5, 21, 5);
                }
                case INFO, ALERT -> {
                    g.drawOval(3, 3, 18, 18);
                    if (this == INFO) {
                        g.fillOval(11, 7, 2, 2);
                        g.drawLine(12, 11, 12, 16);
                    } else {
                        g.drawLine(12, 8, 12, 13);
                        g.fillOval(11, 15, 2, 2);
                    }
                }
                case POWER -> {
                    g.drawArc(3, 3, 18, 18, 125, 290);
                    g.drawLine(12, 2, 12, 11);
                }
                case SHIELD -> {
                    line(g, 12, 2, 20, 5, 20, 12, 18, 17, 12, 21, 6, 17, 4, 12, 4, 5, 12, 2);
                    line(g, 9, 11, 11, 13, 15, 9);
                }
                case SETTINGS -> {
                    g.drawOval(5, 5, 14, 14);
                    g.drawOval(9, 9, 6, 6);
                    for (int i = 0; i < 8; i++) {
                        g.drawLine(12, 3, 12, 5);
                        g.rotate(Math.PI / 4, 12, 12);
                    }
                }
                case BRIEFCASE -> {
                    g.drawRoundRect(2, 7, 20, 13, 4, 4);
                    line(g, 8, 7, 8, 4, 16, 4, 16, 7);
                    g.drawLine(2, 12, 22, 12);
                    g.drawLine(12, 12, 12, 14);
                }
                case CHEVRON -> line(g, 9, 6, 15, 12, 9, 18);
            }
        } finally {
            g.dispose();
        }
    }

    private static void line(Graphics2D g, int... points) {
        var path = new Path2D.Double();
        path.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
        g.draw(path);
    }

    enum PlatformBadge { IDLE, WARMING, LOGGED_IN, RUNNING }

    static Icon platform(String key) {
        return switch (key) {
            case "boss" -> new Mark("B", 0x26dacb, 0x009497);
            case "liepin" -> new Mark("猎", 0xffb24a, 0xf15a14);
            case "51job" -> new Mark("51", 0xff7784, 0xe91d42);
            case "zhilian" -> new Mark("智", 0x5b9dff, 0x154be7);
            default -> throw new IllegalArgumentException("Unknown desktop platform");
        };
    }

    static Icon platformTile(String key, Supplier<PlatformBadge> badgeSupplier, DoubleSupplier phaseSupplier) {
        return switch (key) {
            case "boss" -> new BadgedMark("B", 0x26dacb, 0x009497, badgeSupplier, phaseSupplier);
            case "liepin" -> new BadgedMark("猎", 0xffb24a, 0xf15a14, badgeSupplier, phaseSupplier);
            case "51job" -> new BadgedMark("51", 0xff7784, 0xe91d42, badgeSupplier, phaseSupplier);
            case "zhilian" -> new BadgedMark("智", 0x5b9dff, 0x154be7, badgeSupplier, phaseSupplier);
            default -> throw new IllegalArgumentException("Unknown desktop platform");
        };
    }

    private record Mark(String label, int start, int end) implements Icon {
        @Override public int getIconWidth() { return 29; }
        @Override public int getIconHeight() { return 29; }

        @Override public void paintIcon(Component c, Graphics graphics, int x, int y) {
            var g = (Graphics2D) graphics.create();
            try {
                g.translate(x, y);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setPaint(new GradientPaint(3, 0, new Color(start), 24, 29, new Color(end)));
                g.fill(new RoundRectangle2D.Double(0, 0, 29, 29, 15, 15));
                // Subtle glossy top highlight matching web .platform-mark
                g.setPaint(new GradientPaint(0, 0, new Color(255, 255, 255, 115), 0, 14, new Color(255, 255, 255, 0)));
                g.fill(new RoundRectangle2D.Double(1, 1, 27, 13, 13, 13));
                g.setColor(new Color(255, 255, 255, 70));
                g.draw(new RoundRectangle2D.Double(0.5, 0.5, 28, 28, 15, 15));
                g.setColor(Color.WHITE);
                g.setFont(c.getFont().deriveFont(Font.BOLD, 13.5f));
                var fm = g.getFontMetrics();
                g.drawString(label, (29 - fm.stringWidth(label)) / 2, (29 - fm.getHeight()) / 2 + fm.getAscent());
            } finally {
                g.dispose();
            }
        }
    }

    private record BadgedMark(
            String label,
            int start,
            int end,
            Supplier<PlatformBadge> badgeSupplier,
            DoubleSupplier phaseSupplier
    ) implements Icon {
        @Override public int getIconWidth() { return 40; }
        @Override public int getIconHeight() { return 40; }

        @Override public void paintIcon(Component c, Graphics graphics, int x, int y) {
            var g = (Graphics2D) graphics.create();
            try {
                g.translate(x, y);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                // Soft downward colored glow shadow
                Color endColor = new Color(end);
                g.setColor(new Color(endColor.getRed(), endColor.getGreen(), endColor.getBlue(), DesktopTone.isDark(c) ? 80 : 48));
                g.fill(new RoundRectangle2D.Double(4, 29, 28, 8, 8, 8));
                // Main rounded tile
                g.setPaint(new GradientPaint(3, 1, new Color(start), 32, 35, endColor));
                g.fill(new RoundRectangle2D.Double(1, 1, 34, 34, 17, 17));
                // Inner glossy glass sheen
                g.setPaint(new GradientPaint(0, 1, new Color(255, 255, 255, 125), 0, 17, new Color(255, 255, 255, 0)));
                g.fill(new RoundRectangle2D.Double(2, 2, 32, 16, 15, 15));
                g.setColor(new Color(255, 255, 255, 92));
                g.setStroke(new BasicStroke(1f));
                g.draw(new RoundRectangle2D.Double(1.5, 1.5, 33, 33, 17, 17));
                // Letter glyph
                g.setColor(Color.WHITE);
                g.setFont(c.getFont().deriveFont(Font.BOLD, 15f));
                var fm = g.getFontMetrics();
                g.drawString(label, 1 + (34 - fm.stringWidth(label)) / 2, 1 + (34 - fm.getHeight()) / 2 + fm.getAscent());

                // Bottom-right circular corner badge (matches reference images 1 & 2)
                PlatformBadge badge = badgeSupplier.get();
                double bx = 24.5, by = 24.5, bs = 14.0;
                // Halo cutout ring in card background
                g.setColor(DesktopTone.CARD.on(c));
                g.fill(new Ellipse2D.Double(bx - 1.8, by - 1.8, bs + 3.6, bs + 3.6));
                switch (badge) {
                    case LOGGED_IN -> {
                        g.setPaint(new GradientPaint((float) bx, (float) by, new Color(0x2ad27e), (float) (bx + bs), (float) (by + bs), new Color(0x0ea572)));
                        g.fill(new Ellipse2D.Double(bx, by, bs, bs));
                        g.setColor(Color.WHITE);
                        g.setStroke(new BasicStroke(1.85f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        var check = new Path2D.Double();
                        check.moveTo(bx + 3.6, by + 7.2);
                        check.lineTo(bx + 6.1, by + 9.8);
                        check.lineTo(bx + 10.6, by + 4.7);
                        g.draw(check);
                    }
                    case RUNNING -> {
                        g.setColor(DesktopTone.ACCENT_BG.on(c));
                        g.fill(new Ellipse2D.Double(bx, by, bs, bs));
                        g.setColor(DesktopTone.ACCENT_LINE.on(c));
                        g.setStroke(new BasicStroke(1.6f));
                        g.draw(new Ellipse2D.Double(bx + 1.5, by + 1.5, bs - 3, bs - 3));
                        g.setColor(new Color(0x9a65ff));
                        g.setStroke(new BasicStroke(2.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        double deg = -Math.toDegrees(phaseSupplier.getAsDouble() * 2.4) % 360.0;
                        g.draw(new Arc2D.Double(bx + 1.5, by + 1.5, bs - 3, bs - 3, deg, 120, Arc2D.OPEN));
                    }
                    case WARMING -> {
                        g.setColor(DesktopTone.ACCENT_BG.on(c));
                        g.fill(new Ellipse2D.Double(bx, by, bs, bs));
                        g.setColor(DesktopTone.ACCENT.on(c));
                        g.setStroke(new BasicStroke(1.5f));
                        g.draw(new Ellipse2D.Double(bx + 1.5, by + 1.5, bs - 3, bs - 3));
                        g.fill(new Ellipse2D.Double(bx + 5, by + 5, 4, 4));
                    }
                    case IDLE -> {
                        g.setColor(DesktopTone.SUBTLE.on(c));
                        g.fill(new Ellipse2D.Double(bx, by, bs, bs));
                        g.setColor(DesktopTone.CONTROL_LINE.on(c));
                        g.setStroke(new BasicStroke(1.5f));
                        g.draw(new Ellipse2D.Double(bx + 1.5, by + 1.5, bs - 3, bs - 3));
                    }
                }
            } finally {
                g.dispose();
            }
        }
    }
}
