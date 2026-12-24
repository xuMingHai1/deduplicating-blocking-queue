package io.github.xuminghai1.concurrent;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DeduplicatingBlockingQueueForEachTest {
    @Test
    void wrappedSnapshotSurvivesConcurrentAndReentrantChanges() {
        var queue = new DeduplicatingBlockingQueue<Integer>(3);
        queue.addAll(List.of(1, 2, 3));
        queue.remove();
        queue.add(4);
        var seen = new ArrayList<Integer>();
        queue.forEach(value -> {
            seen.add(value);
            if (value == 2) {
                assertDoesNotThrow(() -> {
                    CompletableFuture.runAsync(queue::clear).get(5, TimeUnit.SECONDS);
                });
                queue.add(5);
            }
        });
        assertEquals(List.of(2, 3, 4), seen);
        assertArrayEquals(new Object[]{5}, queue.toArray());
    }

    @Test
    void checksNullEvenWhenEmptyAndStopsAtFirstFailure() {
        var queue = new DeduplicatingBlockingQueue<Integer>(2);
        assertThrows(NullPointerException.class, () -> queue.forEach(null));
        assertNotSame(queue.toArray(), queue.toArray());
        queue.forEach(value -> fail());
        queue.addAll(List.of(1, 2));
        var failure = new IllegalArgumentException();
        var seen = new ArrayList<Integer>();
        assertSame(failure, assertThrows(IllegalArgumentException.class, () ->
                queue.forEach(value -> {
                    seen.add(value);
                    throw failure;
                })));
        assertEquals(List.of(1), seen);
        assertEquals(1, queue.remove());
    }
}
