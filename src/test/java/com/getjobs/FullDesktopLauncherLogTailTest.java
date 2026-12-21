package com.getjobs;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class FullDesktopLauncherLogTailTest {

    @TempDir
    Path tempDir;

    @Test void shortcutsOnlyNavigateToTheMatchingLocalViewsAfterStartup() throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var paths = new java.util.ArrayList<String>();
            var tools = FullDesktopLauncher.workspaceShortcuts(paths::add);
            assertEquals(java.util.List.of("查看本轮结果", "打开待核实"),
                    tools.stream().map(javax.swing.JButton::getText).toList());
            for (var tool : tools) {
                assertFalse(tool.isEnabled());
                tool.doClick(0);
                tool.setEnabled(true);
                tool.doClick(0);
            }
            assertEquals(java.util.List.of("/candidates?radar=ROUND", "/#verify"), paths,
                    "回到今天与打开工作台合并，不再展示重复捷径");
            var version = FullDesktopLauncher.versionBadge("2.6.0");
            assertEquals("全功能版 v2.6.0", version.getText());
        });
    }

    @Test void desktopDistinguishesViewingFromContactAndShowsWhichLimitIsBinding() {
        var risk = new java.util.HashMap<String, Object>();
        risk.put("remainingCardClicks", 3);
        risk.put("remainingDeliveries", 0);
        risk.put("deliveryRetryAt", 1_800_000_000_000L);
        risk.put("cardRetryAt", 0L);
        var preview = FullDesktopLauncher.bossAvailability(risk);
        assertTrue(preview.preview());
        assertFalse(preview.deliver());
        assertTrue(preview.explanation().contains("仍可预览"));
        risk.put("remainingDeliveries", 4);
        risk.put("deliveryRetryAt", 0L);
        assertTrue(FullDesktopLauncher.bossAvailability(risk).deliver());
        risk.put("previewReserve", 3);
        assertFalse(FullDesktopLauncher.bossAvailability(risk).preview());
        assertTrue(FullDesktopLauncher.bossAvailability(risk).deliver());
        assertTrue(FullDesktopLauncher.bossAvailability(risk).explanation().contains("预留 3 次"));
        risk.put("remainingCardClicks", 0);
        risk.put("cardRetryAt", 1_800_000_012_000L);
        var full = FullDesktopLauncher.bossAvailability(risk);
        assertFalse(full.preview());
        assertFalse(full.deliver());
        assertEquals("余量：详情 0 · 沟通 4", full.caption());
        assertTrue(full.explanation().contains("预计"));
        risk.put("cardQuotaError", "BOSS 详情额度记录异常，请先核实本机记录");
        var damaged = FullDesktopLauncher.bossAvailability(risk);
        assertFalse(damaged.preview());
        assertFalse(damaged.deliver());
        assertEquals(risk.remove("cardQuotaError"), damaged.explanation());
        risk.put("activeAlert", true);
        risk.put("remainingCardClicks", 3);
        assertFalse(FullDesktopLauncher.bossAvailability(risk).preview());
    }

    @Test void allDesktopCardsRespectTheSharedGateButOnlyBossConsumesDetails() {
        var status = new java.util.HashMap<String, Object>();
        var risk = new java.util.HashMap<String, Object>();
        risk.put("remainingCardClicks", 0);
        risk.put("remainingDeliveries", 2);
        risk.put("deliveryRetryAt", 0L);
        risk.put("cardRetryAt", 0L);
        assertFalse(FullDesktopLauncher.platformAvailability(status, risk, false).deliver());
        status.put("deliverySlots", 2);
        assertFalse(FullDesktopLauncher.platformAvailability(status, risk, true).deliver());
        assertTrue(FullDesktopLauncher.platformAvailability(status, risk, false).deliver());
        status.put("deliveryBlockedReason", "上次操作结果待核实");
        risk.put("remainingCardClicks", 5);
        for (boolean boss : new boolean[]{false, true}) {
            var pending = FullDesktopLauncher.platformAvailability(status, risk, boss);
            assertTrue(pending.preview());
            assertFalse(pending.deliver());
            assertTrue(pending.explanation().contains("待核实"));
        }
        status.remove("deliveryBlockedReason");
        risk.put("activeAlert", true);
        for (boolean boss : new boolean[]{false, true}) {
            var disabled = FullDesktopLauncher.platformAvailability(status, risk, boss);
            assertFalse(disabled.preview());
            assertFalse(disabled.deliver());
        }
    }

    @Test
    void handlesEmptyAndSmallChineseUtf8LogFiles() throws Exception {
        Path empty = tempDir.resolve("empty.log");
        Files.writeString(empty, "", StandardCharsets.UTF_8);
        assertEquals("日志文件当前为空。", FullDesktopLauncher.readLogTail(empty, 50));

        Path small = tempDir.resolve("small.log");
        Files.writeString(small, "第一行启动\n第二行预热\n第三行就绪\n", StandardCharsets.UTF_8);
        assertEquals("第二行预热\n第三行就绪", FullDesktopLauncher.readLogTail(small, 2));
    }

    @Test
    void readsLargeUtf8LogTailWithoutMultibyteCorruptionOrFullHeapLoad() throws Exception {
        Path large = tempDir.resolve("large.log");
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 1600; i++) {
            sb.append(String.format("2026-12-08 10:26:%02d [风控护航] 正在浏览候选岗位#%04d：高级Python医疗信息化研发工程师%n", i % 60, i));
        }
        Files.writeString(large, sb.toString(), StandardCharsets.UTF_8);
        assertTrue(Files.size(large) > 90_000L, "file must exceed 64KB tail window");

        String tail = FullDesktopLauncher.readLogTail(large, 5);
        assertFalse(tail.contains("\uFFFD"), "must never produce UTF-8 replacement characters at 64KB seek boundary");
        String[] lines = tail.split("\\n");
        assertEquals(5, lines.length);
        assertTrue(lines[0].contains("#1596"));
        assertTrue(lines[4].contains("#1600"));
    }
}
