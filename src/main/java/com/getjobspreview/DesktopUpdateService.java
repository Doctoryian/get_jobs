package com.getjobspreview;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** One state owner for the launcher, tray, and protected local settings. */
final class DesktopUpdateService implements AutoCloseable {
    static final Duration INTERVAL = Duration.ofHours(6);
    private static final System.Logger LOG = System.getLogger(DesktopUpdateService.class.getName());
    private final String version;
    private final Path file;
    private final DesktopReleaseCheck feed;
    private final Clock clock;
    private final long intervalMillis;
    private final Consumer<DesktopReleaseCheck.Update> notifier;
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1, task -> {
        var thread = new Thread(task, "getjob-update-check");
        thread.setDaemon(true);
        return thread;
    });

    private DesktopPreferences prefs;
    private String preferenceError;
    private boolean started;
    private boolean closed;
    private boolean trayAvailable;
    private Future<?> timer;
    private long timerId;
    private Future<?> inFlight;
    private boolean automaticCheck;
    private long requestId;
    private Status status;
    private String checkedAt;
    private DesktopReleaseCheck.Update available;
    private String noticeVersion;

    DesktopUpdateService(String version, Path file, DesktopReleaseCheck feed, Clock clock, Duration interval,
                         Consumer<DesktopReleaseCheck.Update> notifier) {
        this.version = DesktopReleaseCheck.supportsVersion(version) ? version : null;
        this.file = file;
        this.feed = feed;
        this.clock = clock;
        this.intervalMillis = interval.toMillis();
        this.notifier = notifier;
        this.status = this.version == null ? Status.UNAVAILABLE : Status.IDLE;
        worker.setRemoveOnCancelPolicy(true);
        try {
            prefs = DesktopPreferences.read(file);
        } catch (IOException problem) {
            prefs = DesktopPreferences.DEFAULTS;
            preferenceError = "READ_FAILED";
        }
    }

    synchronized void start() {
        if (started || closed) return;
        started = true;
        if (prefs.autoCheck()) schedule(0);
    }

    synchronized Snapshot snapshot() {
        return new Snapshot(version, "trial", prefs.autoCheck(), prefs.closeAction(), trayAvailable,
                inFlight == null ? status : Status.CHECKING, checkedAt,
                available == null ? null : available.version(), available == null ? null : available.page().toString(),
                DesktopReleaseCheck.RELEASES_PAGE, noticeVersion, preferenceError);
    }

    synchronized Snapshot changeSettings(Boolean autoCheck, DesktopPreferences.CloseAction closeAction) throws IOException {
        var old = prefs;
        var next = new DesktopPreferences(autoCheck == null ? old.autoCheck() : autoCheck,
                closeAction == null ? old.closeAction() : closeAction, old.announcedVersion());
        if (!next.equals(old) || preferenceError != null) store(next);
        if (!old.autoCheck() && next.autoCheck() && started) {
            schedule(0);
        } else if (old.autoCheck() && !next.autoCheck()) {
            cancelTimer();
            if (automaticCheck && inFlight != null) cancelRequest();
            noticeVersion = null;
        }
        return snapshot();
    }

    synchronized void setTrayAvailable(boolean value) {
        trayAvailable = value;
    }

    synchronized Snapshot dismissNotice(String forVersion) {
        if (forVersion.equals(noticeVersion)) noticeVersion = null;
        return snapshot();
    }

    synchronized Snapshot manualCheck() {
        request(false);
        return snapshot();
    }

    private void store(DesktopPreferences next) throws IOException {
        try {
            DesktopPreferences.write(file, next);
            prefs = next;
            preferenceError = null;
        } catch (IOException problem) {
            preferenceError = "WRITE_FAILED";
            throw problem;
        }
    }

    private void schedule(long delayMillis) {
        if (version == null || closed) return;
        long id = ++timerId;
        timer = worker.schedule(() -> onTimer(id), delayMillis, TimeUnit.MILLISECONDS);
    }

    private synchronized void onTimer(long id) {
        if (id != timerId || !prefs.autoCheck() || closed) return;
        request(true);
        schedule(intervalMillis);
    }

    private void request(boolean automatic) {
        if (closed || version == null || inFlight != null) return;
        automaticCheck = automatic;
        long id = ++requestId;
        inFlight = worker.submit(() -> lookup(id, automatic));
    }

    private void lookup(long id, boolean automatic) {
        Optional<DesktopReleaseCheck.Update> found;
        try {
            found = feed.check(version);
        } catch (IOException | RuntimeException problem) {
            finish(id, automatic, Optional.empty(), true);
            return;
        } catch (InterruptedException problem) {
            Thread.currentThread().interrupt();
            finish(id, automatic, Optional.empty(), true);
            return;
        }
        var notice = finish(id, automatic, found, false);
        if (notice != null) {
            try {
                notifier.accept(notice);
            } catch (RuntimeException problem) {
                LOG.log(System.Logger.Level.WARNING, "Desktop notification could not be shown");
            }
        }
    }

    private synchronized DesktopReleaseCheck.Update finish(long id, boolean automatic,
            Optional<DesktopReleaseCheck.Update> found, boolean failed) {
        if (id != requestId || closed) return null;
        inFlight = null;
        checkedAt = clock.instant().toString();
        available = found.orElse(null);
        status = failed ? Status.FAILED : available != null ? Status.AVAILABLE : Status.CURRENT;
        if (!automatic || !prefs.autoCheck() || available == null
                || !DesktopReleaseCheck.isNewer(available.version(), prefs.announcedVersion())) return null;
        try {
            store(new DesktopPreferences(true, prefs.closeAction(), available.version()));
        } catch (IOException problem) {
            // Do not show potentially repeated alerts when a version cannot be recorded.
            return null;
        }
        noticeVersion = available.version();
        return available;
    }

    private void cancelTimer() {
        timerId++;
        if (timer != null) timer.cancel(false);
        timer = null;
    }

    private void cancelRequest() {
        requestId++;
        if (inFlight != null) inFlight.cancel(true);
        inFlight = null;
    }

    @Override
    public synchronized void close() {
        closed = true;
        cancelTimer();
        cancelRequest();
        worker.shutdownNow();
    }

    enum Status { IDLE, CHECKING, CURRENT, AVAILABLE, FAILED, UNAVAILABLE }

    record Snapshot(String version, String channel, boolean autoCheck, DesktopPreferences.CloseAction closeAction,
                    boolean trayAvailable, Status updateStatus, String checkedAt, String latestVersion,
                    String releasePage, String releasesPage, String noticeVersion, String preferenceError) {}
}
