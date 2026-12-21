package com.getjobs.worker.service;

import org.springframework.stereotype.Component;

import java.util.function.BooleanSupplier;

/** 浏览器只有一个执行席位。队列持有整批席位，子任务沿用该批的取消信号。 */
@Component
public final class JobStartGate {
    private boolean closed;
    private Run active;

    public static final class Run implements BooleanSupplier {
        private final BooleanSupplier cancelled;
        private volatile boolean stopped;
        private volatile String pauseReason;

        private Run(BooleanSupplier cancelled) { this.cancelled = cancelled; }
        public void stop() { stopped = true; }
        public boolean stopped() { return stopped || cancelled.getAsBoolean(); }
        public void pause(String reason) { if (pauseReason == null) pauseReason = reason; }
        public String pauseReason() { return pauseReason; }
        @Override public boolean getAsBoolean() { return stopped() || pauseReason != null; }
    }

    public synchronized Run reserveQueue() {
        return acquire(() -> false);
    }

    synchronized Run acquire(BooleanSupplier cancelled) {
        if (closed) return null;
        if (cancelled instanceof Run parent) return active == parent ? parent : null;
        if (active != null) return null;
        active = new Run(cancelled);
        return active;
    }

    public synchronized void release(Run run) {
        if (active == run) active = null;
    }

    public synchronized boolean busy() { return active != null; }

    public synchronized boolean closeIfIdle(BooleanSupplier busy) {
        if (closed || active != null || busy.getAsBoolean()) return false;
        closed = true;
        return true;
    }

    public synchronized boolean isClosed() { return closed; }
}
