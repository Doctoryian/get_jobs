package com.getjobs.desktop;

import com.getjobspreview.DesktopReleaseCheck.FullRelease;

import javax.swing.SwingWorker;
import javax.swing.Timer;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/** The full launcher owns this monitor on the Swing event thread. Only the bounded HTTP lookup runs off it. */
public final class FullUpdateChecks implements AutoCloseable {
    @FunctionalInterface
    public interface Lookup {
        FullRelease read() throws IOException, InterruptedException;
    }

    public enum Status { IDLE, CHECKING, AVAILABLE, CURRENT, FAILED }
    public record State(Status status, FullRelease release, boolean automatic) {}

    private final Lookup lookup;
    private final Consumer<State> listener;
    private final Timer timer;
    private SwingWorker<FullRelease, Void> pending;
    private boolean automaticRequest;
    private boolean closed;

    public FullUpdateChecks(Lookup lookup, Consumer<State> listener) {
        this(lookup, listener, Math.toIntExact(Duration.ofHours(6).toMillis()));
    }

    FullUpdateChecks(Lookup lookup, Consumer<State> listener, int intervalMillis) {
        this.lookup = lookup;
        this.listener = listener;
        timer = new Timer(intervalMillis, event -> check(true));
    }

    public void setAutomatic(boolean enabled) {
        if (closed || enabled == timer.isRunning()) return;
        if (enabled) {
            timer.start();
            check(true);
        } else {
            timer.stop();
            if (pending != null && automaticRequest) {
                cancelPending();
                listener.accept(new State(Status.IDLE, null, false));
            }
        }
    }

    public void checkNow() {
        check(false);
    }

    private void check(boolean automatic) {
        if (closed || pending != null || (automatic && !timer.isRunning())) return;
        automaticRequest = automatic;
        pending = new SwingWorker<>() {
            @Override protected FullRelease doInBackground() throws IOException, InterruptedException {
                return lookup.read();
            }

            @Override protected void done() {
                if (pending != this || closed) return;
                pending = null;
                FullUpdateChecks.State result;
                try {
                    var release = get();
                    result = new FullUpdateChecks.State(release.newer() ? Status.AVAILABLE : Status.CURRENT, release, automatic);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    result = new FullUpdateChecks.State(Status.FAILED, null, automatic);
                } catch (ExecutionException failed) {
                    result = new FullUpdateChecks.State(Status.FAILED, null, automatic);
                }
                listener.accept(result);
            }
        };
        listener.accept(new State(Status.CHECKING, null, automatic));
        pending.execute();
    }

    private void cancelPending() {
        var active = pending;
        pending = null; // cancel() can synchronously dispatch done() on the event thread.
        if (active != null) active.cancel(true);
    }

    @Override public void close() {
        closed = true;
        timer.stop();
        cancelPending();
    }
}
