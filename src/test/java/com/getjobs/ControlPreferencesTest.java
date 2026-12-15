package com.getjobs;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class ControlPreferencesTest {
    @TempDir Path dir;

    @Test void automaticUpdateChecksRequireExplicitOptIn() throws IOException {
        Path file = dir.resolve("desktop-prefs.properties");
        for (String value : java.util.List.of("false", "1", "yes", "invalid")) {
            Files.writeString(file, "autoCheck=" + value + "\n");
            assertEquals(ControlPreferences.DEFAULT, ControlPreferences.read(dir));
        }
        Files.writeString(file, "autoCheck=true\n");
        assertTrue(ControlPreferences.read(dir).autoCheck(), "明确勾选自动检查后，下次启动仍须生效");
    }

    @Test void announceOnlyOncePerNewFullVersionAcrossRestartsAndPreferenceChanges() throws IOException {
        assertFalse(ControlPreferences.markAnnounced(dir, "2.6.3"));
        ControlPreferences.saveAutoCheck(dir, true);
        assertTrue(ControlPreferences.markAnnounced(dir, "2.6.3"));
        assertFalse(ControlPreferences.markAnnounced(dir, "2.6.3"));
        ControlPreferences.saveDark(dir, true);
        ControlPreferences.saveClose(dir, "tray");
        ControlPreferences.saveAutoCheck(dir, false);
        assertFalse(ControlPreferences.markAnnounced(dir, "2.6.4"));
        ControlPreferences.saveAutoCheck(dir, true);
        assertFalse(ControlPreferences.markAnnounced(dir, "2.6.2"));
        assertFalse(ControlPreferences.markAnnounced(dir, "2.6.3"));
        assertTrue(ControlPreferences.markAnnounced(dir, "2.6.10"));
        assertEquals(new ControlPreferences("tray", true, true), ControlPreferences.read(dir));
    }

    @Test void defaultsAreLightAndAskWithoutCreatingSettingsOnLaunch() throws IOException {
        assertEquals(new ControlPreferences("ask", false, false), ControlPreferences.read(dir));
        assertFalse(Files.exists(dir.resolve("desktop-prefs.properties")));
    }

    @Test void changingThemeAndRememberingExitPreserveOlderAndUnknownKeys() throws IOException {
        Path file = dir.resolve("desktop-prefs.properties");
        Files.writeString(file, "closeAction=TRAY\notherSetting=keep\n");
        assertEquals(new ControlPreferences("tray", false, false), ControlPreferences.read(dir));
        ControlPreferences.saveDark(dir, true);
        assertEquals(new ControlPreferences("tray", true, false), ControlPreferences.read(dir));
        ControlPreferences.saveClose(dir, "exit");
        assertEquals(new ControlPreferences("exit", true, false), ControlPreferences.read(dir));
        ControlPreferences.saveDark(dir, false);
        assertEquals(new ControlPreferences("exit", false, false), ControlPreferences.read(dir));
        Properties saved = new Properties();
        try (var in = Files.newInputStream(file)) { saved.load(in); }
        assertEquals("keep", saved.getProperty("otherSetting"));
        assertEquals("light", saved.getProperty("theme"));
    }

    @Test void invalidSettingsNeverCauseAnAutomaticExitOrSilentOverwrite() throws IOException {
        Path file = dir.resolve("desktop-prefs.properties");
        Files.writeString(file, "closeAction=unexpected\ntheme=other\n");
        assertEquals(new ControlPreferences("ask", false, false), ControlPreferences.read(dir));
        String corrupt = "closeAction=tray\nother=\\uXX11\n";
        Files.writeString(file, corrupt);
        assertThrows(IOException.class, () -> ControlPreferences.read(dir));
        assertThrows(IOException.class, () -> ControlPreferences.saveDark(dir, true));
        assertThrows(IOException.class, () -> ControlPreferences.saveClose(dir, "exit"));
        assertThrows(IOException.class, () -> ControlPreferences.saveAutoCheck(dir, true));
        assertThrows(IOException.class, () -> ControlPreferences.markAnnounced(dir, "2.6.4"));
        assertEquals(corrupt, Files.readString(file));
    }
}
