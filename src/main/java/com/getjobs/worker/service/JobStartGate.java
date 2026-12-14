package com.getjobs.worker.service;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** 桌面卸载的最后一次空闲检查与四个平台领取任务必须互斥。 */
@Component
public final class JobStartGate {
    private boolean closed;

    synchronized boolean tryStart(AtomicBoolean running) {
        return !closed && running.compareAndSet(false, true);
    }

    public synchronized boolean closeIfIdle(BooleanSupplier busy) {
        if (closed || busy.getAsBoolean()) return false;
        closed = true;
        return true;
    }

    public synchronized boolean isClosed() {
        return closed;
    }
}
