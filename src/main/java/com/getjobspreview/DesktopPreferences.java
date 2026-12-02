package com.getjobspreview;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/** Per-user settings, stored next to but independently of the workspace data. */
record DesktopPreferences(boolean autoCheck, CloseAction closeAction, String announcedVersion) {
    static final DesktopPreferences DEFAULTS = new DesktopPreferences(false, CloseAction.ASK, null);
    private static final int MAX_BYTES = 4096;

    enum CloseAction { ASK, EXIT, TRAY }

    static DesktopPreferences read(Path file) throws IOException {
        var properties = new Properties();
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw new IOException("Desktop settings are too large");
            properties.load(new ByteArrayInputStream(bytes));
        } catch (NoSuchFileException absent) {
            return DEFAULTS;
        } catch (IllegalArgumentException malformed) {
            throw new IOException("Invalid desktop settings", malformed);
        }
        String enabled = properties.getProperty("autoCheck", "false");
        String announced = properties.getProperty("announcedVersion");
        if (!("true".equals(enabled) || "false".equals(enabled))
                || (announced != null && !DesktopReleaseCheck.supportsVersion(announced))) {
            throw new IOException("Invalid desktop settings");
        }
        try {
            return new DesktopPreferences(Boolean.parseBoolean(enabled),
                    CloseAction.valueOf(properties.getProperty("closeAction", "ASK")), announced);
        } catch (IllegalArgumentException malformed) {
            throw new IOException("Invalid desktop close action", malformed);
        }
    }

    static void write(Path file, DesktopPreferences preferences) throws IOException {
        var properties = new Properties();
        properties.setProperty("autoCheck", Boolean.toString(preferences.autoCheck()));
        properties.setProperty("closeAction", preferences.closeAction().name());
        if (preferences.announcedVersion() != null) {
            properties.setProperty("announcedVersion", preferences.announcedVersion());
        }
        Path temp = Files.createTempFile(file.toAbsolutePath().getParent(), "desktop-settings-", ".tmp");
        try {
            try (var out = Files.newOutputStream(temp)) {
                properties.store(out, null);
            }
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException failure) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }
}
