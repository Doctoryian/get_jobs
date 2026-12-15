package com.getjobs.desktop;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Image;
import java.awt.LinearGradientPaint;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BaseMultiResolutionImage;
import java.awt.image.BufferedImage;
import java.util.List;

/** One vector master for the two Windows launchers, the tray and the installer. */
public final class DesktopIcon {
    private DesktopIcon() {}

    public static List<Image> windowImages() {
        return List.of(16, 20, 24, 32, 40, 48, 64, 128, 256).stream()
                .<Image>map(size -> render(size, null)).toList();
    }

    public static Image scaled(int size, Color status) {
        return new BaseMultiResolutionImage(render(size, status), render(size * 2, status), render(size * 3, status));
    }

    public static BufferedImage render(int size, Color status) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g.scale(size / 100d, size / 100d);
            var tile = new RoundRectangle2D.Double(0, 0, 100, 100, 49, 49);
            g.setPaint(new LinearGradientPaint(13, 0, 82, 100, new float[]{0, .46f, 1},
                    new Color[]{new Color(0xc5a1ff), new Color(0x905df0), new Color(0x5225c1)}));
            g.fill(tile);
            if (size >= 24) {
                g.setPaint(new RadialGradientPaint(23, 6, 83, new float[]{0, 1},
                        new Color[]{new Color(255, 239, 255, 102), new Color(238, 196, 255, 0)}));
                g.fill(tile);
                g.setPaint(new GradientPaint(0, 0, new Color(255, 255, 255, 162),
                        20, 100, new Color(249, 225, 255, 36)));
                g.setStroke(new BasicStroke(1.75f));
                g.draw(new RoundRectangle2D.Double(1.25, 1.25, 97.5, 97.5, 47, 47));
                // A tilted orbit echoes the match illustration in the web workspace.
                var axis = g.getTransform();
                g.rotate(Math.toRadians(-32), 50, 51);
                g.setPaint(new GradientPaint(34, 30, new Color(255, 240, 255, 24),
                        58, 68, new Color(247, 230, 255, 210)));
                g.setStroke(new BasicStroke(size < 40 ? 2.7f : 1.9f));
                g.draw(new Ellipse2D.Double(5.5, 33, 89, 36));
                g.setTransform(axis);
                g.setColor(new Color(255, 255, 255, 234));
                g.fill(star(80, 24, 8));
            }
            // At notification-area sizes the silhouette matters more than fine highlights.
            double radius = size < 24 ? 40 : 34;
            var star = star(49, 51, radius);
            g.setPaint(new RadialGradientPaint(49, 56, 41, new float[]{0, 1},
                    new Color[]{new Color(73, 14, 172, 185), new Color(103, 56, 208, 0)}));
            g.fill(new Ellipse2D.Double(8, 15, 82, 82));
            g.setColor(Color.WHITE);
            g.fill(star);
            if (status != null) {
                g.fill(new Ellipse2D.Double(58, 58, 42, 42));
                g.setColor(status);
                g.fill(new Ellipse2D.Double(63, 63, 32, 32));
            }
        } finally {
            g.dispose();
        }
        return image;
    }

    private static Path2D star(double x, double y, double r) {
        double k = .16 * r;
        var path = new Path2D.Double();
        path.moveTo(x, y - r);
        path.quadTo(x + k, y - k, x + r, y);
        path.quadTo(x + k, y + k, x, y + r);
        path.quadTo(x - k, y + k, x - r, y);
        path.quadTo(x - k, y - k, x, y - r);
        path.closePath();
        return path;
    }
}
