package com.getjobs.desktop;

import com.getjobspreview.DesktopReleaseCheck.FullRelease;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class FullUpdateChecksTest {
    @Test void idleUntilRequestedSingleFlightAndRetryAfterFailure() throws Exception {
        var calls = new AtomicInteger();
        var events = new LinkedBlockingQueue<FullUpdateChecks.State>();
        var monitor = new FullUpdateChecks(() -> {
            assertFalse(SwingUtilities.isEventDispatchThread());
            if (calls.incrementAndGet() == 1) throw new IOException("offline");
            return new FullRelease("2.6.3", true);
        }, events::add);
        try {
            SwingUtilities.invokeAndWait(() -> monitor.setAutomatic(false));
            assertEquals(0, calls.get());
            assertTrue(events.isEmpty());
            SwingUtilities.invokeAndWait(() -> {
                monitor.checkNow();
                monitor.checkNow();
            });
            assertEquals(FullUpdateChecks.Status.CHECKING, take(events).status());
            assertEquals(FullUpdateChecks.Status.FAILED, take(events).status());
            assertEquals(1, calls.get());
            SwingUtilities.invokeAndWait(monitor::checkNow);
            assertEquals(FullUpdateChecks.Status.CHECKING, take(events).status());
            var result = take(events);
            assertFalse(result.automatic());
            assertEquals(FullUpdateChecks.Status.AVAILABLE, result.status());
            assertEquals("2.6.3", result.release().version());
            assertEquals(2, calls.get());
        } finally {
            SwingUtilities.invokeAndWait(monitor::close);
        }
    }

    @Test void optingOutCancelsStaleResultsAndShutdownRejectsNewRequests() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var consent = new CountDownLatch(1);
        var events = new LinkedBlockingQueue<FullUpdateChecks.State>();
        var monitor = new FullUpdateChecks(() -> {
            started.countDown();
            try {
                if (!consent.await(6, TimeUnit.SECONDS)) throw new IOException("check was not cancelled");
            } catch (InterruptedException stopped) {
                interrupted.countDown();
                throw stopped;
            }
            return new FullRelease("2.6.5", true);
        }, events::add);
        try {
            SwingUtilities.invokeAndWait(() -> monitor.setAutomatic(true));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var busy = take(events);
            assertTrue(busy.automatic());
            assertEquals(FullUpdateChecks.Status.CHECKING, busy.status());
            SwingUtilities.invokeAndWait(() -> monitor.setAutomatic(false));
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
            assertEquals(FullUpdateChecks.Status.IDLE, take(events).status());
            SwingUtilities.invokeAndWait(() -> {
                monitor.close();
                monitor.checkNow();
                monitor.setAutomatic(true);
            });
            assertTrue(events.isEmpty());
        } finally {
            consent.countDown();
            SwingUtilities.invokeAndWait(monitor::close);
        }
    }

    @Test void periodicChecksAreOptInAndStoppingThemDoesNotCancelAManualCheck() throws Exception {
        var events = new LinkedBlockingQueue<FullUpdateChecks.State>();
        var monitor = new FullUpdateChecks(() -> new FullRelease("2.6.0", false), events::add, 60);
        try {
            SwingUtilities.invokeAndWait(() -> monitor.setAutomatic(true));
            for (int i = 0; i < 2; i++) {
                assertEquals(FullUpdateChecks.Status.CHECKING, take(events).status());
                var result = take(events);
                assertTrue(result.automatic());
                assertEquals(FullUpdateChecks.Status.CURRENT, result.status());
            }
            SwingUtilities.invokeAndWait(() -> {
                monitor.setAutomatic(false);
                events.clear();
                monitor.checkNow();
                monitor.setAutomatic(false);
            });
            assertEquals(FullUpdateChecks.Status.CHECKING, take(events).status());
            var result = take(events);
            assertFalse(result.automatic());
            assertEquals(FullUpdateChecks.Status.CURRENT, result.status());
        } finally {
            SwingUtilities.invokeAndWait(monitor::close);
        }
    }

    private static FullUpdateChecks.State take(LinkedBlockingQueue<FullUpdateChecks.State> events) throws InterruptedException {
        var event = events.poll(5, TimeUnit.SECONDS);
        assertNotNull(event, "Expected an update state transition");
        return event;
    }
}
