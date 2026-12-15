package com.getjobs;

import com.getjobs.desktop.DesktopIcon;
import org.junit.jupiter.api.Test;

import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.awt.image.MultiResolutionImage;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DesktopAppearanceTest {
    @Test void theShellAndTrayUseTheSameStarAndKeepStatusOutOfItsCenter() {
        var images = DesktopIcon.windowImages();
        assertEquals(List.of(16, 20, 24, 32, 40, 48, 64, 128, 256),
                images.stream().map(image -> image.getWidth(null)).toList());
        for (var image : images) {
            var icon = (BufferedImage) image;
            int s = icon.getWidth();
            assertEquals(s, icon.getHeight());
            assertEquals(0, icon.getRGB(0, 0) >>> 24, "corner is transparent");
            assertEquals(Color.WHITE.getRGB(), icon.getRGB(s / 2, s / 2));
            Color base = new Color(icon.getRGB(s / 4, s / 4), true);
            assertTrue(base.getAlpha() == 255 && base.getBlue() > base.getRed() && base.getRed() > base.getGreen());
        }
        for (Color dot : List.of(Color.GREEN, Color.ORANGE, Color.RED)) {
            var tray = (MultiResolutionImage) DesktopIcon.scaled(16, dot);
            for (var image : tray.getResolutionVariants()) {
                var icon = (BufferedImage) image;
                int s = icon.getWidth();
                assertEquals(dot.getRGB(), icon.getRGB(s * 4 / 5, s * 4 / 5));
                assertEquals(Color.WHITE.getRGB(), icon.getRGB(s / 2, s / 2));
            }
        }
    }

    @Test void switchingThemeRecolorsExistingControlsWithoutChangingTheirStateOrOtherWindows() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var root = new JRootPane();
            var content = new JPanel();
            var badge = FullDesktopLauncher.versionBadge("2.6.1");
            var other = FullDesktopLauncher.versionBadge("2.6.1");
            DesktopTone.CARD.background(content);
            content.add(badge);
            var actions = FullDesktopLauncher.workspaceShortcuts(path -> fail("A redraw is not a navigation"));
            actions.forEach(content::add);
            actions.getFirst().setEnabled(true);
            root.setContentPane(content);
            Color day = badge.getForeground();
            DesktopTone.apply(root, true);
            assertNotEquals(day, badge.getForeground());
            assertEquals(day, other.getForeground());
            assertEquals(DesktopTone.CARD.on(badge), content.getBackground());
            assertTrue(actions.getFirst().isEnabled());
            assertFalse(actions.getLast().isEnabled());
            DesktopTone.apply(root, false);
            assertEquals(day, badge.getForeground());
            assertEquals("全功能版 v2.6.1", badge.getText(), "更新方式由关于页的实际偏好决定");
        });
    }

    @Test void importantLabelsRemainLegibleInBothThemes() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var root = new JRootPane();
            var reference = new JLabel();
            root.setContentPane(reference);
            for (boolean dark : List.of(false, true)) {
                DesktopTone.apply(root, dark);
                for (DesktopTone[] pair : new DesktopTone[][]{
                        {DesktopTone.INK, DesktopTone.CARD}, {DesktopTone.MUTED, DesktopTone.CANVAS},
                        {DesktopTone.ACCENT_INK, DesktopTone.ACCENT_BG},
                        {DesktopTone.SUCCESS_INK, DesktopTone.SUCCESS_BG},
                        {DesktopTone.WARNING_INK, DesktopTone.WARNING_BG},
                        {DesktopTone.DANGER_INK, DesktopTone.DANGER_BG},
                        {DesktopTone.LOG_INK, DesktopTone.LOG_BG}}) {
                    double a = luminance(pair[0].on(reference));
                    double b = luminance(pair[1].on(reference));
                    assertTrue((Math.max(a, b) + .05) / (Math.min(a, b) + .05) >= 4.5,
                            pair[0] + " dark=" + dark);
                }
            }
        });
    }

    private static double luminance(Color color) {
        return .2126 * linear(color.getRed()) + .7152 * linear(color.getGreen()) + .0722 * linear(color.getBlue());
    }

    private static double linear(int channel) {
        double x = channel / 255.0;
        return x <= .04045 ? x / 12.92 : Math.pow((x + .055) / 1.055, 2.4);
    }
}
