package com.getjobs;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WindowsUninstallTest {
    @Test
    void uninstallUsesTheVersionSpecificJpackageProductAndAlwaysAsksWindows() {
        assertEquals("{C11B336A-9D65-34CA-9856-5AC77C5E0F24}", WindowsUninstall.productCode("2.5.2"));
        Path system = Path.of("System32");
        assertEquals(List.of(system.resolve("msiexec.exe").toString(), "/x",
                "{38502DE9-2635-3165-95CB-75CCAAE66321}", "/norestart"),
                WindowsUninstall.command(system, "2.5.3").command());
        for (String bad : List.of("", "2.5", "v2.5.3", "2.5.3 /qn", "2.5.3\n")) {
            assertThrows(IllegalArgumentException.class, () -> WindowsUninstall.productCode(bad));
        }
    }

    @Test
    void aCopyOrDevelopmentLauncherCannotUninstallTheRegisteredApplication(@TempDir Path copy) throws IOException {
        Files.createDirectories(copy.resolve("app"));
        Files.writeString(copy.resolve("GetJob.exe"), "fixture");
        Files.writeString(copy.resolve("app/.package"), "GetJob");
        assertThrows(IOException.class, () -> WindowsUninstall.prepare(copy, "2.5.3"));
    }
}
