package com.getjobs;

import com.getjobspreview.DesktopReleaseCheck;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Properties;

/** Full desktop only. The portable preview and the browser keep their own preferences. */
record ControlPreferences(String closeAction, boolean dark, boolean autoCheck) {
    static final ControlPreferences DEFAULT = new ControlPreferences("ask", false, false);
    private static final String FILE = "desktop-prefs.properties";

    static ControlPreferences read(Path dir) throws IOException {
        Properties props = load(dir.resolve(FILE));
        String close = props.getProperty("closeAction", "ask").strip().toLowerCase(Locale.ROOT);
        return new ControlPreferences("tray".equals(close) || "exit".equals(close) ? close : "ask",
                "dark".equals(props.getProperty("theme")), "true".equals(props.getProperty("autoCheck")));
    }

    static void saveAutoCheck(Path dir, boolean enabled) throws IOException {
        update(dir, "autoCheck", Boolean.toString(enabled));
    }

    static boolean markAnnounced(Path dir, String version) throws IOException {
        var props = load(dir.resolve(FILE));
        if (!"true".equals(props.getProperty("autoCheck"))
                || !DesktopReleaseCheck.isNewer(version, props.getProperty("announcedVersion"))) return false;
        props.setProperty("announcedVersion", version);
        write(dir, props);
        return true;
    }

    static void saveDark(Path dir, boolean dark) throws IOException {
        update(dir, "theme", dark ? "dark" : "light");
    }

    static void saveClose(Path dir, String action) throws IOException {
        if (!("ask".equals(action) || "tray".equals(action) || "exit".equals(action))) {
            throw new IllegalArgumentException("Unknown close action");
        }
        update(dir, "closeAction", action);
    }

    private static Properties load(Path file) throws IOException {
        Properties props = new Properties();
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            props.load(in);
        } catch (NoSuchFileException missing) {
            return new Properties();
        } catch (IllegalArgumentException malformed) {
            throw new IOException("Invalid desktop preferences", malformed);
        }
        return props;
    }

    // Called serially on user actions. Finish the small, atomic write before hiding or exiting.
    private static void update(Path dir, String key, String value) throws IOException {
        Path file = dir.resolve(FILE);
        Properties props = load(file);
        props.setProperty(key, value);
        write(dir, props);
    }

    private static void write(Path dir, Properties props) throws IOException {
        Path file = dir.resolve(FILE);
        Path temp = Files.createTempFile(dir, "desktop-prefs-", ".tmp");
        try {
            try (var out = Files.newOutputStream(temp)) {
                props.store(out, "Get Job Desktop Preferences");
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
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
