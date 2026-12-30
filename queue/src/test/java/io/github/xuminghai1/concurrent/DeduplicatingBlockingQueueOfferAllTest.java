package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.*;

final class DeduplicatingBlockingQueueOfferAllTest {
    private record Item(int key, int identity) { }

    @Test
    void insertsInSourceOrderAndSkipsDuplicateKeys() {
        var queue = new DeduplicatingBlockingQueue<Item>(5, Item::key);
        Item original = new Item(1, 1);
        Item second = new Item(2, 2);
        Item third = new Item(3, 3);
        assertTrue(queue.offer(original));

        int inserted = queue.offerAll(List.of(
                new Item(1, 10), second, new Item(2, 20), third));
        assertEquals(2, inserted);
        assertSame(original, queue.offerOrGet(new Item(1, 30)));
        assertSame(second, queue.offerOrGet(new Item(2, 30)));
        assertSame(third, queue.offerOrGet(new Item(3, 30)));
        assertSame(original, queue.poll());
        assertSame(second, queue.poll());
        assertSame(third, queue.poll());
        assertTrue(queue.isEmpty());
    }

    @Test
    void stopsAtFirstNewKeyThatCannotFit() throws InterruptedException {
        var queue = new DeduplicatingBlockingQueue<Item>(2, Item::key);
        Item first = new Item(1, 1);
        Item second = new Item(2, 2);
        Item skipped = new Item(3, 3);
        assertEquals(2, queue.offerAll(List.of(first, second, skipped)));
        assertEquals(0, queue.offerAll(List.of(new Item(1, 10), new Item(3, 30))));
        assertSame(first, queue.poll());
        assertSame(second, queue.poll());
        assertTrue(queue.offer(skipped));
        assertSame(skipped, queue.take());
    }

    @Test
    void keyExtractionFailureDoesNotPartiallyPublish() throws InterruptedException {
        IllegalStateException failure = new IllegalStateException("key failure");
        var queue = new DeduplicatingBlockingQueue<Item>(4, item -> {
            if (item.key() == -1) {
                throw failure;
            }
            return item.key();
        });
        Item first = new Item(1, 1);
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> queue.offerAll(List.of(first, new Item(-1, 2), new Item(3, 3)))));
        assertTrue(queue.isEmpty());
        assertTrue(queue.offer(first));
        assertSame(first, queue.take());
    }

    @Test
    void hashFailureDoesNotPublishEvenBeyondCapacityCutoff() {
        var failure = new IllegalStateException("hash failure");
        Object brokenKey = new Object() {
            @Override public int hashCode() { throw failure; }
        };
        Item existing = new Item(1, 1);
        Item prefix = new Item(2, 2);
        Item overflow = new Item(3, 3);
        Item failing = new Item(-1, 4);
        for (int capacity : List.of(4, 2)) {
            var queue = new DeduplicatingBlockingQueue<Item>(capacity,
                    item -> item == failing ? brokenKey : item.key());
            assertTrue(queue.offer(existing));

            assertSame(failure, assertThrows(IllegalStateException.class,
                    () -> queue.offerAll(List.of(prefix, overflow, failing))));
            assertEquals(capacity - 1, queue.remainingCapacity());
            assertSame(existing, queue.offerOrGet(new Item(1, 5)));
            assertEquals(1, queue.offerAll(List.of(prefix)));
            assertSame(existing, queue.poll());
            assertSame(prefix, queue.poll());
            assertTrue(queue.isEmpty());
        }
    }

    @Test
    void sameKeyWithinBatchKeepsFirstObjectAndReturnsOneInsertion() {
        var queue = new DeduplicatingBlockingQueue<Item>(3, Item::key);
        Item first = new Item(7, 1);
        Item second = new Item(7, 2);
        assertEquals(1, queue.offerAll(List.of(first, second)));
        assertSame(first, queue.poll());
        assertTrue(queue.isEmpty());
    }

    @Test
    void emptyBatchStillHonorsClosedState() {
        var queue = new DeduplicatingBlockingQueue<Item>(1, Item::key);
        queue.closeForInsertions();
        assertThrows(RejectedExecutionException.class, () -> queue.offerAll(List.of()));
    }

    @Test
    void batchMayUseQueueSnapshotAsItsSource() {
        var queue = new DeduplicatingBlockingQueue<Item>(3, Item::key);
        Item first = new Item(1, 1);
        Item second = new Item(2, 2);
        assertEquals(2, queue.offerAll(List.of(first, second)));
        assertEquals(0, queue.offerAll(queue));
        assertSame(first, queue.poll());
        assertSame(second, queue.poll());
    }

    @Test
    void keyPreparationRunsBeforeAnyQueueMutation() {
        AtomicInteger calls = new AtomicInteger();
        var queue = new DeduplicatingBlockingQueue<Item>(3, item -> {
            calls.incrementAndGet();
            return item.key();
        });
        assertEquals(2, queue.offerAll(List.of(new Item(1, 1), new Item(2, 2))));
        assertEquals(2, calls.get());
        assertEquals(2, queue.size());
    }

    @Test
    void earlierPublishedElementsRemainWhenLaterEqualityThrows() {
        final class Key {
            private final int value;
            private final boolean fail;
            Key(int value, boolean fail) { this.value = value; this.fail = fail; }
            @Override public int hashCode() { return 0; }
            @Override public boolean equals(Object other) {
                if (fail) throw new IllegalStateException("equals failure");
                return other instanceof Key key && value == key.value;
            }
        }
        record Keyed(Key key, int identity) { }
        var queue = new DeduplicatingBlockingQueue<Keyed>(4, Keyed::key);
        Keyed existing = new Keyed(new Key(99, false), 0);
        Keyed prefix = new Keyed(new Key(1, false), 1);
        Keyed failing = new Keyed(new Key(2, true), 2);
        assertTrue(queue.offer(existing));
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> queue.offerAll(List.of(prefix, failing)));
        assertEquals("equals failure", error.getMessage());
        assertSame(existing, queue.poll());
        assertSame(prefix, queue.poll());
        assertTrue(queue.isEmpty());
    }

    private record Key(int value, Runnable onCompare) {
        Key(int value) { this(value, () -> { }); }

        @Override public int hashCode() { return 0; }

        @Override public boolean equals(Object other) {
            onCompare.run();
            return other instanceof Key key && value == key.value;
        }
    }

    private static ReentrantLock producerLock(DeduplicatingBlockingQueue<?> queue)
            throws ReflectiveOperationException {
        var field = DeduplicatingBlockingQueue.class.getDeclaredField("putLock");
        field.setAccessible(true);
        return (ReentrantLock) field.get(queue);
    }

    private static void awaitProducers(DeduplicatingBlockingQueue<?> queue,
                                       ReentrantLock lock, int expected) throws Exception {
        var field = DeduplicatingBlockingQueue.class.getDeclaredField("notFull");
        field.setAccessible(true);
        var condition = (Condition) field.get(queue);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (lock.tryLock()) {
                try {
                    if (lock.getWaitQueueLength(condition) == expected) return;
                } finally {
                    lock.unlock();
                }
            }
            Thread.sleep(1);
        }
        fail("Producers did not reach notFull");
    }

    @Test
    void fullBatchWakesAllDuplicateWaitersEvenAfterLaterFailure() throws Exception {
        for (boolean exceptional : new boolean[]{false, true}) {
            var queue = new DeduplicatingBlockingQueue<Key>(1);
            var lock = producerLock(queue);
            var original = new Key(1);
            var winner = new Key(2);
            var failure = new IllegalStateException("after refill");
            var failing = new Key(3, () -> { throw failure; });
            assertTrue(queue.offer(original));
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                var first = pool.submit(() -> queue.offer(new Key(2), 1, TimeUnit.DAYS));
                var second = pool.submit(() -> queue.offer(new Key(2), 1, TimeUnit.DAYS));
                try {
                    awaitProducers(queue, lock, 2);
                    // Keep the signalled producer from claiming capacity before the batch.
                    lock.lock();
                    try {
                        assertSame(original, queue.poll());
                        if (exceptional) {
                            assertSame(failure, assertThrows(IllegalStateException.class,
                                    () -> queue.offerAll(List.of(winner, failing))));
                        } else {
                            assertEquals(1, queue.offerAll(List.of(winner)));
                        }
                    } finally {
                        lock.unlock();
                    }
                    assertFalse(first.get(5, TimeUnit.SECONDS));
                    assertFalse(second.get(5, TimeUnit.SECONDS));
                    assertSame(winner, queue.poll());
                } finally {
                    first.cancel(true);
                    second.cancel(true);
                }
            }
        }
    }

    @Test
    void dequeueFromFullWakesProducerWhenFirstComparisonFails() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Key>(1);
        var original = new Key(1);
        var waiting = new Key(2);
        var failure = new IllegalStateException("before admission");
        var comparing = new CountDownLatch(1);
        var failing = new Key(3, () -> {
            comparing.countDown();
            // take() publishes the removal before it can reacquire putLock.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!queue.isEmpty() && System.nanoTime() < deadline) Thread.yield();
            assertTrue(queue.isEmpty());
            throw failure;
        });
        assertTrue(queue.offer(original));
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var producer = pool.submit(() -> queue.offer(waiting, 1, TimeUnit.DAYS));
            try {
                awaitProducers(queue, producerLock(queue), 1);
                var consumer = pool.submit(() -> {
                    assertTrue(comparing.await(5, TimeUnit.SECONDS));
                    return queue.poll();
                });
                assertSame(failure, assertThrows(IllegalStateException.class,
                        () -> queue.offerAll(List.of(failing))));
                assertSame(original, consumer.get(5, TimeUnit.SECONDS));
                assertTrue(producer.get(5, TimeUnit.SECONDS));
                assertSame(waiting, queue.poll());
            } finally {
                producer.cancel(true);
            }
        }
    }
}
