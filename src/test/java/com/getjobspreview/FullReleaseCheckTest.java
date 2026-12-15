package com.getjobspreview;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class FullReleaseCheckTest {
    private static final String RELEASE = """
            {"tag_name":"v2.10.1","draft":false,"prerelease":false,"html_url":"https://untrusted.invalid",
             "assets":[{"name":"GetJob-2.10.1-full-windows-x64.msi","state":"uploaded","size":12345,
             "browser_download_url":"https://untrusted.invalid/bad.exe"}]}
            """;

    private static DesktopReleaseCheck feed(String json) {
        return new DesktopReleaseCheck((request, timeout) -> json.getBytes(StandardCharsets.UTF_8));
    }

    @Test void fullDesktopReadsOnlyAnonymousStableMetadataAndConstructsTheTagPage() throws Exception {
        var hits = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/releases/latest", exchange -> {
            try (exchange) {
                hits.incrementAndGet();
                byte[] body = RELEASE.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var check = new DesktopReleaseCheck((request, timeout) -> {
                assertEquals("GET", request.method());
                assertEquals(URI.create("https://api.github.com/repos/Doctoryian/get_jobs/releases/latest"), request.uri());
                assertEquals(java.util.Set.of("Accept", "User-Agent"), request.headers().map().keySet());
                assertTrue(request.bodyPublisher().isEmpty());
                var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/releases/latest");
                return DesktopReleaseCheck.readIndex(HttpRequest.newBuilder(uri).GET().build(), timeout);
            });
            var latest = check.checkFull("2.9.99");
            assertEquals(1, hits.get());
            assertEquals("2.10.1", latest.version());
            assertTrue(latest.newer());
            assertEquals("https://github.com/Doctoryian/get_jobs/releases/tag/v2.10.1", latest.page().toString());
        } finally {
            server.stop(0);
        }
    }

    @Test void neverSuggestsADowngradeOrReinstallOfTheSameVersion() throws Exception {
        assertFalse(feed(RELEASE).checkFull("2.10.1").newer());
        assertFalse(feed(RELEASE).checkFull("2.10.2").newer());
        assertTrue(feed(RELEASE).checkFull("2.10.0").newer());
    }

    @Test void incompatibleOrMalformedReleasesDoNotMasqueradeAsUpToDate() {
        for (String value : List.of("null", "[]", "{}", RELEASE + "{}", RELEASE.replace("false", "true"),
                RELEASE.replace("\"prerelease\":false", "\"prerelease\":true"),
                RELEASE.replace("\"draft\":false", "\"draft\":\"false\""),
                RELEASE.replace("\"draft\":false", "\"draft\":true,\"draft\":false"),
                RELEASE.replace("v2.10.1", "v2.10.1-trial"), RELEASE.replace("v2.10.1", "v2.10.1/unsafe"),
                RELEASE.replace("2.10.1", "2.10.65536"), RELEASE.replace("2.10.1", "2.010.1"),
                RELEASE.replace("full-windows-x64", "windows-x64-trial"),
                RELEASE.replace("full-windows-x64.msi", "full-windows-x64.exe"),
                RELEASE.replace("uploaded", "new"), RELEASE.replace("12345", "0"),
                RELEASE.replace("12345", "\"123\""), RELEASE.replace("12345", "1.5"))) {
            assertThrows(IOException.class, () -> feed(value).checkFull("2.6.2"), value);
        }
        var noNetwork = new DesktopReleaseCheck((request, timeout) -> fail("No network for invalid local version"));
        assertThrows(IllegalArgumentException.class, () -> noNetwork.checkFull("2.6.2-dev"));
    }
}
