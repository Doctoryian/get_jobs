package com.getjobspreview;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/** Anonymous release metadata only. Trial and full packages have separate eligibility rules. */
public final class DesktopReleaseCheck {
    private static final String REPOSITORY = "Doctoryian/get_jobs";
    private static final URI INDEX = URI.create("https://api.github.com/repos/" + REPOSITORY + "/releases?per_page=20");
    private static final URI LATEST = URI.create("https://api.github.com/repos/" + REPOSITORY + "/releases/latest");
    public static final String RELEASES_PAGE = "https://github.com/" + REPOSITORY + "/releases";
    private static final String RELEASE_PAGE = RELEASES_PAGE + "/tag/";
    private static final String TRIAL_SUFFIX = "-trial";
    private static final String SEGMENT = "(0|[1-9][0-9]{0,4})";
    private static final Pattern VERSION = Pattern.compile(SEGMENT + "\\." + SEGMENT + "\\." + SEGMENT);
    private static final ObjectReader RELEASES = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .build().readerFor(JsonNode.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    static final int MAX_INDEX_BYTES = 512 * 1024;

    private final IndexReader index;

    public DesktopReleaseCheck() {
        this(DesktopReleaseCheck::readIndex);
    }

    DesktopReleaseCheck(IndexReader index) {
        this.index = index;
    }

    static boolean supportsVersion(String value) {
        return Version.parse(value) != null;
    }

    public static boolean isNewer(String value, String previous) {
        var version = Version.parse(value);
        var baseline = Version.parse(previous);
        return version != null && (baseline == null || version.compareTo(baseline) > 0);
    }

    public record FullRelease(String version, boolean newer) {
        public FullRelease {
            if (!supportsVersion(version)) throw new IllegalArgumentException("Invalid release version");
        }

        public URI page() {
            return URI.create(RELEASE_PAGE + "v" + version);
        }
    }

    public FullRelease checkFull(String installedVersion) throws IOException, InterruptedException {
        var installed = Version.parse(installedVersion);
        if (installed == null) throw new IllegalArgumentException("Unknown full desktop version");
        var release = fetch(LATEST);
        if (release == null || !release.isObject()
                || !release.path("draft").isBoolean() || release.path("draft").booleanValue()
                || !release.path("prerelease").isBoolean() || release.path("prerelease").booleanValue()) {
            throw new IOException("No published full release");
        }
        String tag = release.path("tag_name").asText("");
        var latest = tag.startsWith("v") ? Version.parse(tag.substring(1)) : null;
        if (latest == null || !hasMsi(release, "GetJob-" + latest + "-full-windows-x64.msi")) {
            throw new IOException("Published release has no matching full desktop installer");
        }
        return new FullRelease(latest.toString(), latest.compareTo(installed) > 0);
    }

    private JsonNode fetch(URI endpoint) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(endpoint)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "GetJob-Desktop-ReleaseCheck")
                .GET().build();
        return RELEASES.readValue(index.read(request, TIMEOUT));
    }

    Optional<Update> check(String installedVersion) throws IOException, InterruptedException {
        var installed = Version.parse(installedVersion);
        if (installed == null) {
            throw new IllegalArgumentException("Unknown desktop package version");
        }
        JsonNode releases = fetch(INDEX);
        if (releases == null || !releases.isArray()) {
            throw new IOException("Unexpected GitHub release index");
        }
        Version best = installed;
        for (JsonNode release : releases) {
            Version available = trialVersion(release);
            if (available != null && available.compareTo(best) > 0
                    && hasMsi(release, "GetJob-" + available + "-windows-x64-trial.msi")) {
                best = available;
            }
        }
        if (best == installed) {
            return Optional.empty();
        }
        String version = best.toString();
        // Build the only browsable URL from a validated version; ignore URLs in the response.
        return Optional.of(new Update(version, URI.create(RELEASE_PAGE + "v" + version + TRIAL_SUFFIX)));
    }

    private static Version trialVersion(JsonNode release) {
        if (!release.path("draft").isBoolean() || release.path("draft").booleanValue()
                || !release.path("prerelease").isBoolean() || !release.path("prerelease").booleanValue()) {
            return null;
        }
        String tag = release.path("tag_name").asText("");
        if (!tag.startsWith("v") || !tag.endsWith(TRIAL_SUFFIX) || tag.length() <= 1 + TRIAL_SUFFIX.length()) {
            return null;
        }
        return Version.parse(tag.substring(1, tag.length() - TRIAL_SUFFIX.length()));
    }

    private static boolean hasMsi(JsonNode release, String expected) {
        JsonNode assets = release.path("assets");
        if (!assets.isArray()) return false;
        for (JsonNode asset : assets) {
            JsonNode size = asset.path("size");
            if (expected.equals(asset.path("name").asText()) && "uploaded".equals(asset.path("state").asText())
                    && size.isIntegralNumber() && size.canConvertToLong() && size.longValue() > 0) {
                return true;
            }
        }
        return false;
    }

    static byte[] readIndex(HttpRequest request, Duration timeout) throws IOException, InterruptedException {
        var client = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        try {
            var pending = client.sendAsync(request, headers -> new IndexBody());
            try {
                var response = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
                if (response.statusCode() != 200) {
                    throw new IOException("GitHub release index returned HTTP " + response.statusCode());
                }
                return response.body();
            } catch (TimeoutException | ExecutionException problem) {
                Throwable cause = problem instanceof ExecutionException failure ? failure.getCause() : problem;
                throw new IOException("Unable to read GitHub release index", cause);
            } finally {
                pending.cancel(true);
            }
        } finally {
            client.shutdownNow();
        }
    }

    @FunctionalInterface
    interface IndexReader {
        byte[] read(HttpRequest request, Duration timeout) throws IOException, InterruptedException;
    }

    record Update(String version, URI page) {}

    private record Version(int major, int minor, int patch) implements Comparable<Version> {
        static Version parse(String value) {
            if (value == null || value.length() > 17) return null;
            var match = VERSION.matcher(value);
            if (!match.matches()) return null;
            var version = new Version(Integer.parseInt(match.group(1)), Integer.parseInt(match.group(2)),
                    Integer.parseInt(match.group(3)));
            // Windows Installer product versions use 8 / 8 / 16 bit version segments.
            return version.major <= 255 && version.minor <= 255 && version.patch <= 65_535 ? version : null;
        }

        @Override
        public int compareTo(Version other) {
            int majorOrder = Integer.compare(major, other.major);
            if (majorOrder != 0) return majorOrder;
            int minorOrder = Integer.compare(minor, other.minor);
            return minorOrder != 0 ? minorOrder : Integer.compare(patch, other.patch);
        }

        @Override
        public String toString() {
            return major + "." + minor + "." + patch;
        }
    }

    private static final class IndexBody implements HttpResponse.BodySubscriber<byte[]> {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private Flow.Subscription subscription;

        @Override
        public CompletionStage<byte[]> getBody() {
            return body;
        }

        @Override
        public void onSubscribe(Flow.Subscription next) {
            subscription = next;
            next.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                int count = buffer.remaining();
                if (count > MAX_INDEX_BYTES - bytes.size()) {
                    subscription.cancel();
                    body.completeExceptionally(new IOException("GitHub release index is too large"));
                    return;
                }
                byte[] sample = new byte[count];
                buffer.get(sample);
                bytes.writeBytes(sample);
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable error) {
            body.completeExceptionally(error);
        }

        @Override
        public void onComplete() {
            body.complete(bytes.toByteArray());
        }
    }
}
