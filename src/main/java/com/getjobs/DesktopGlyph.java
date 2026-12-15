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
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;

/** Small, resolution-independent line icons and the web sidebar's four platform marks. */
enum DesktopGlyph implements Icon {
    MOON, SUN, TRAY, SCAN, FILE, CALENDAR, METER, COPY, LOG, FOLDER, SLIDERS, SPARK, INFO,
    POWER, ALERT, SHIELD, SETTINGS, BRIEFCASE, HOME, GRID, REFRESH;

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

    static Icon platform(String key) {
        return switch (key) {
            case "boss" -> new Mark("B", 0x14cfc1, 0x009592);
            case "liepin" -> new Mark("猎", 0xffaa45, 0xf3550b);
            case "51job" -> new Mark("51", 0xff647d, 0xed183f);
            case "zhilian" -> new Mark("智", 0x589afa, 0x1f4ef7);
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
                g.setPaint(new GradientPaint(3, 0, new Color(start), 22, 29, new Color(end)));
                g.fill(new RoundRectangle2D.Double(0, 0, 29, 29, 16, 16));
                g.setColor(Color.WHITE);
                g.setFont(c.getFont().deriveFont(Font.BOLD, 14f));
                var fm = g.getFontMetrics();
                g.drawString(label, (29 - fm.stringWidth(label)) / 2, (29 - fm.getHeight()) / 2 + fm.getAscent());
            } finally {
                g.dispose();
            }
        }
    }
}
