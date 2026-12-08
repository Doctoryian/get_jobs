package com.getjobs.worker.common;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class HumanBehaviorPacerTest {

    @Test
    void rightSkewedDelayStaysWithinBoundsAndHasNaturalVariance() {
        long min = 1500L;
        long max = 5000L;
        Set<Long> distinct = new HashSet<>();
        for (int i = 0; i < 400; i++) {
            long val = HumanBehaviorPacer.sampleHumanDelayMillis(min, max);
            assertTrue(val >= min && val <= max, "delay out of range: " + val);
            distinct.add(val);
        }
        assertTrue(distinct.size() > 30, "expected organic variance across 400 samples, got " + distinct.size());
        assertEquals(2000L, HumanBehaviorPacer.sampleHumanDelayMillis(2000L, 2000L));
    }

    @Test
    void interruptibleSleepRespondsQuicklyToStopSignal() {
        AtomicBoolean stop = new AtomicBoolean(true);
        long t0 = System.currentTimeMillis();
        boolean completed = HumanBehaviorPacer.interruptibleSleepMillis(15_000L, stop::get);
        long elapsed = System.currentTimeMillis() - t0;
        assertFalse(completed);
        assertTrue(elapsed < 400L, "stop signal should interrupt immediately, elapsed=" + elapsed);
    }

    @Test
    void naturalChunkingPreservesExactMessageText() {
        String greeting = "您好！看到贵司在招后端开发岗位，我有4年Python与FastAPI业务系统开发经验，期待进一步沟通。";
        List<String> chunks = HumanBehaviorPacer.splitIntoNaturalChunks(greeting);
        assertTrue(chunks.size() >= 6, "should split greeting into multiple natural bursts");
        assertEquals(greeting, String.join("", chunks));
    }

    @Test
    void shuffledCopyPreservesElementsWithoutMutatingSource() {
        List<String> src = List.of("医疗信息化", "Python后端", "FastAPI", "AI应用开发", "RPA开发");
        List<String> snapshot = new ArrayList<>(src);
        List<String> shuffled = HumanBehaviorPacer.shuffledCopy(src);
        assertEquals(snapshot, src, "original list must remain untouched");
        assertEquals(src.size(), shuffled.size());
        assertEquals(Set.copyOf(src), Set.copyOf(shuffled));
    }

    @Test
    void microBreakTrackerScalesThresholdsByPacePresetAndCancelsOnStop() {
        var conservative = new HumanBehaviorPacer.MicroBreakTracker(DeliverySafetyGuard.PacePreset.CONSERVATIVE);
        var fast = new HumanBehaviorPacer.MicroBreakTracker(DeliverySafetyGuard.PacePreset.FAST);
        assertTrue(conservative.getNextCardThreshold() < fast.getNextCardThreshold());
        assertTrue(conservative.getNextDeliveryThreshold() < fast.getNextDeliveryThreshold());

        // When stop=true, hitting the break threshold must return false immediately without blocking
        int threshold = conservative.getNextDeliveryThreshold();
        long t0 = System.currentTimeMillis();
        for (int i = 0; i < threshold; i++) {
            conservative.recordDeliveryAndMaybeBreak(() -> true, null);
        }
        assertTrue(System.currentTimeMillis() - t0 < 500L);
    }
}
