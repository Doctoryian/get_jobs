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
