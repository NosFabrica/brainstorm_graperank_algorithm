package com.nosfabrica.graperank.snapshot;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** How the loader schedules its range reads; no Neo4j. */
class SnapshotLoaderRangesTest {

    @Test
    @Timeout(10)
    void aSlowRangeDoesNotHoldUpTheOthers() throws Exception {
        CountDownLatch othersDone = new CountDownLatch(99);
        List<Integer> handedOver = new ArrayList<>();
        SnapshotLoader.readAll(100, 2, range -> {
            if (range == 0) awaitUnchecked(othersDone);
            return range;
        }, range -> {
            handedOver.add(range);
            othersDone.countDown();
        });
        assertEquals(0, handedOver.get(99), "the slow one comes last");
        assertEquals(IntStream.range(0, 100).boxed().toList(), handedOver.stream().sorted().toList());
    }

    @Test
    void onlyAFewRangesAreHeldAtATime() throws Exception {
        AtomicInteger held = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        SnapshotLoader.readAll(200, 3, range -> {
            most.accumulateAndGet(held.incrementAndGet(), Math::max);
            return range;
        }, range -> {
            Thread.yield();
            held.decrementAndGet();
        });
        assertTrue(most.get() <= 6, "held " + most);
    }

    @Test
    void aFailedRangeFailsTheLoad() {
        assertThrows(IllegalStateException.class, () -> SnapshotLoader.readAll(10, 2, range -> {
            if (range == 4) throw new IllegalArgumentException("neo4j down");
            return range;
        }, range -> { }));
    }

    private static void awaitUnchecked(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
