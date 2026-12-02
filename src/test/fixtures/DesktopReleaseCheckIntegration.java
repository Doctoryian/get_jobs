package com.getjobspreview;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

public final class DesktopReleaseCheckIntegration {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static int passed;

    public static void main(String[] args) throws Exception {
        run("numeric versions and fixed release page", DesktopReleaseCheckIntegration::selectsNewestByNumericVersionAndIgnoresAnySuppliedLinks);
        run("non-eligible releases are skipped", DesktopReleaseCheckIntegration::skipsSameOlderDraftStableAndReleasesWithoutTheUploadedWindowsMsi);
        run("unknown package version makes no request", DesktopReleaseCheckIntegration::handlesUnrecognizedPackageVersionBeforeAnyRequest);
        run("one anonymous GET to the approved public fork", DesktopReleaseCheckIntegration::onlyQueriesTheFixedPublicForkWithoutPersonalHeaders);
        run("malformed and trailing JSON are errors", DesktopReleaseCheckIntegration::rejectsUnexpectedOrMalformedJsonInsteadOfReportingNoUpdate);
        run("real HTTP success, redirect refusal, response cap and rate limit", DesktopReleaseCheckIntegration::realTransportReadsLoopbackAndRefusesRedirectsAndOversizedBodies);
        run("real HTTP stalls time out before the full body", DesktopReleaseCheckIntegration::realTransportTimesOutWhenTheServerStallsInTheBody);
        System.out.printf("DESKTOP UPDATE: %d passed, 0 failed%n", passed);
    }

    private static void selectsNewestByNumericVersionAndIgnoresAnySuppliedLinks() throws Exception {
        ArrayNode index = JSON.createArrayNode();
        addTrial(index, "2.1.15");
        addTrial(index, "2.10.1");
        addTrial(index, "2.9.99");
        var update = checker(index).check("2.0.3").orElseThrow();
        assertEquals("2.10.1", update.version());
        assertEquals(URI.create("https://github.com/Doctoryian/get_jobs/releases/tag/v2.10.1-trial"), update.page());
    }

    private static void skipsSameOlderDraftStableAndReleasesWithoutTheUploadedWindowsMsi() throws Exception {
        ArrayNode index = JSON.createArrayNode();
        addTrial(index, "2.0.3");
        addTrial(index, "1.9.40");
        addTrial(index, "9.0.1").put("draft", true);
        addTrial(index, "9.1.1").put("prerelease", false);
        addTrial(index, "9.2.1").put("tag_name", "v9.2.1-trial/other");
        addTrial(index, "9.3.1").putArray("assets");
        addTrial(index, "9.4.1").putArray("assets").addObject()
                .put("name", "GetJob-9.4.1-windows-x64-trial.msi").put("state", "new").put("size", 1024);
        addTrial(index, "9.5.1").putArray("assets").addObject()
                .put("name", "GetJob-9.5.1-windows-x64-trial.msi").put("state", "uploaded").put("size", 0);
        addTrial(index, "9.6.1").remove("draft");
        assertTrue(checker(index).check("2.0.3").isEmpty());
    }

    private static void handlesUnrecognizedPackageVersionBeforeAnyRequest() throws Exception {
        var counter = new AtomicInteger();
        var check = new DesktopReleaseCheck((request, timeout) -> {
            counter.incrementAndGet();
            return new byte[0];
        });
        assertThrows(IllegalArgumentException.class, () -> check.check(null));
        assertThrows(IllegalArgumentException.class, () -> check.check("2.0.3-dev"));
        assertEquals(0, counter.get());
    }

    private static void onlyQueriesTheFixedPublicForkWithoutPersonalHeaders() throws Exception {
        var counter = new AtomicInteger();
        var check = new DesktopReleaseCheck((request, timeout) -> {
            counter.incrementAndGet();
            assertEquals("GET", request.method());
            assertEquals(URI.create("https://api.github.com/repos/Doctoryian/get_jobs/releases?per_page=20"),
                    request.uri());
            assertTrue(request.bodyPublisher().isEmpty());
            assertTrue(request.headers().firstValue("Authorization").isEmpty());
            assertTrue(request.headers().firstValue("Cookie").isEmpty());
            return "[]".getBytes(StandardCharsets.UTF_8);
        });
        assertTrue(check.check("2.0.3").isEmpty());
        assertEquals(1, counter.get());
    }

    private static void rejectsUnexpectedOrMalformedJsonInsteadOfReportingNoUpdate() throws Exception {
        assertThrows(IOException.class, () -> response("{\"message\":\"rate limited\"}").check("2.0.3"));
        assertThrows(IOException.class, () -> response("[{").check("2.0.3"));
        assertThrows(IOException.class, () -> response("[]{}").check("2.0.3"));
    }

    private static void realTransportReadsLoopbackAndRefusesRedirectsAndOversizedBodies() throws Exception {
        var hits = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var sample = "[]".getBytes(StandardCharsets.UTF_8);
        server.createContext("/ok", exchange -> {
            hits.incrementAndGet();
            answer(exchange, 200, sample);
        });
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().set("Location", "/ok");
            answer(exchange, 302, new byte[0]);
        });
        server.createContext("/large", exchange -> answer(exchange, 200,
                new byte[DesktopReleaseCheck.MAX_INDEX_BYTES + 1]));
        server.createContext("/limited", exchange -> answer(exchange, 429, sample));
        server.start();
        try {
            var limit = Duration.ofSeconds(5);
            assertTrue(Arrays.equals(sample, DesktopReleaseCheck.readIndex(at(server, "/ok"), limit)));
            assertThrows(IOException.class, () -> DesktopReleaseCheck.readIndex(at(server, "/redirect"), limit));
            assertThrows(IOException.class, () -> DesktopReleaseCheck.readIndex(at(server, "/large"), limit));
            assertThrows(IOException.class, () -> DesktopReleaseCheck.readIndex(at(server, "/limited"), limit));
            assertEquals(1, hits.get());
        } finally {
            server.stop(0);
        }
    }

    private static void realTransportTimesOutWhenTheServerStallsInTheBody() throws Exception {
        var firstByte = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/stall", exchange -> {
            try {
                exchange.sendResponseHeaders(200, 2);
                exchange.getResponseBody().write('[');
                exchange.getResponseBody().flush();
                firstByte.countDown();
                if (release.await(5, TimeUnit.SECONDS)) {
                    exchange.getResponseBody().write(']');
                }
            } catch (InterruptedException interruption) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            var failure = assertThrows(IOException.class, () -> DesktopReleaseCheck.readIndex(
                    at(server, "/stall"), Duration.ofSeconds(2)));
            assertEquals(0L, firstByte.getCount());
            assertTrue(failure.getCause() instanceof TimeoutException);
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    private static void run(String name, CheckedCase test) throws Exception {
        test.run();
        System.out.println("PASS " + name);
        passed++;
    }

    private static void assertEquals(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("expected " + expected + ", got " + actual);
    }

    private static void assertTrue(boolean condition) {
        if (!condition) throw new AssertionError("expected a true condition");
    }

    private static <T extends Exception> T assertThrows(Class<T> type, CheckedCase operation) throws Exception {
        try {
            operation.run();
        } catch (Exception failure) {
            if (type.isInstance(failure)) return type.cast(failure);
            throw failure;
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    @FunctionalInterface
    private interface CheckedCase {
        void run() throws Exception;
    }

    private static DesktopReleaseCheck checker(ArrayNode index) {
        return response(index.toString());
    }

    private static DesktopReleaseCheck response(String text) {
        return new DesktopReleaseCheck((request, timeout) -> text.getBytes(StandardCharsets.UTF_8));
    }

    private static ObjectNode addTrial(ArrayNode index, String version) {
        var node = index.addObject().put("tag_name", "v" + version + "-trial")
                .put("draft", false).put("prerelease", true).put("html_url", "https://example.invalid/");
        node.putArray("assets").addObject()
                .put("name", "GetJob-" + version + "-windows-x64-trial.msi")
                .put("state", "uploaded").put("size", 12_345)
                .put("browser_download_url", "https://example.invalid/ignore.this");
        return node;
    }

    private static HttpRequest at(HttpServer server, String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path)).GET().build();
    }

    private static void answer(HttpExchange exchange, int status, byte[] data) throws IOException {
        try {
            exchange.sendResponseHeaders(status, data.length);
            exchange.getResponseBody().write(data);
        } finally {
            exchange.close();
        }
    }
}
