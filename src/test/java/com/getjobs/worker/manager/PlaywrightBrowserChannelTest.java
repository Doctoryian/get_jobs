package com.getjobs.worker.manager;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PlaywrightBrowserChannelTest {

    @Test
    void resolvesAutoChromeAndEdgeCandidateChannelsCleanly() {
        assertEquals(List.of("chrome", "msedge"), PlaywrightManager.resolveCandidateChannels("auto"));
        assertEquals(List.of("chrome", "msedge"), PlaywrightManager.resolveCandidateChannels(""));
        assertEquals(List.of("chrome", "msedge"), PlaywrightManager.resolveCandidateChannels(null));
        assertEquals(List.of("chrome"), PlaywrightManager.resolveCandidateChannels("chrome"));
        assertEquals(List.of("msedge"), PlaywrightManager.resolveCandidateChannels("msedge"));
        assertEquals(List.of("msedge"), PlaywrightManager.resolveCandidateChannels("edge"));
    }

    @Test
    void isolatesEdgeProfileDirectoryWhilePreservingLegacyChromePath() {
        Path root = Path.of("C:\\app");
        assertEquals(root.resolve("browser-data"), PlaywrightManager.resolveProfileDir(root, "chrome", null));
        assertEquals(root.resolve("browser-data-msedge"), PlaywrightManager.resolveProfileDir(root, "msedge", null));
        assertEquals(root.resolve("custom-profile"), PlaywrightManager.resolveProfileDir(root, "msedge", "custom-profile"));
    }
}
