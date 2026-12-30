package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class DeduplicatingBlockingQueueFactoryOutsideLockTest {
    private record Item(String key, int identity) { }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS), "latch timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    @Test
    void fullQueueDoesNotMaskEqualityFailureDuringSecondLookup() throws Exception {
        var failure = new IllegalStateException("collision during recheck");
        class Key {
            @Override public int hashCode() { return 0; }
            @Override public boolean equals(Object other) {
                if (other instanceof Key && this != other) throw failure;
                return this == other;
            }
        }
        var queue = new DeduplicatingBlockingQueue<Key>(1);
        var candidate = new Key();
        var winner = new Key();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pending = new FutureTask<>(() -> queue.offerOrGetOutsideLock(candidate, key -> {
            entered.countDown();
            await(release);
            return key; // Identity validation succeeds without invoking equals.
        }));
        Thread producer = Thread.startVirtualThread(pending);
        try {
            await(entered);
            assertTrue(queue.offer(winner));
            release.countDown();
            var thrown = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertSame(failure, thrown.getCause());
            assertEquals(0, queue.remainingCapacity());
            assertSame(winner, queue.poll());
            assertSame(candidate, queue.offerOrGetOutsideLock(candidate, key -> key));
            assertSame(candidate, queue.poll());
            assertEquals(1, queue.remainingCapacity());
        } finally {
            release.countDown();
            producer.join(TimeUnit.SECONDS.toMillis(5));
            assertFalse(producer.isAlive());
        }
    }

    @Test
    void factoryDoesNotHoldProducerLock() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Item>(4, Item::key);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var first = new FutureTask<>(() -> queue.offerOrGetOutsideLock("factory", key -> {
            entered.countDown();
            await(release);
            return new Item(key, 1);
        }));
        Thread producer = Thread.ofVirtual().start(first);
        try {
            await(entered);
            var concurrent = new FutureTask<>(() -> queue.offer(new Item("other", 2)));
            Thread.ofVirtual().start(concurrent);
            assertTrue(concurrent.get(2, TimeUnit.SECONDS),
                    "another producer was blocked by the factory callback");
            release.countDown();
            assertEquals(new Item("factory", 1), first.get(2, TimeUnit.SECONDS));
            assertEquals(new Item("other", 2), queue.take());
            assertEquals(new Item("factory", 1), queue.take());
        } finally {
            release.countDown();
            producer.join(TimeUnit.SECONDS.toMillis(5));
            assertFalse(producer.isAlive(), "factory producer did not finish");
        }
    }

    @ParameterizedTest
    @CsvSource({"4, false", "1, false", "1, true"})
    void racingFactoryRechecksClosureBeforeDuplicateAndDuplicateBeforeCapacity(
            int capacity, boolean closeBeforeRecheck) throws Exception {
        var queue = new DeduplicatingBlockingQueue<Item>(capacity, Item::key);
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        var first = new FutureTask<>(() -> queue.offerOrGetOutsideLock("same", key -> {
            calls.incrementAndGet();
            firstEntered.countDown();
            await(releaseFirst);
            return new Item(key, 1);
        }));
        Thread producer = Thread.ofVirtual().start(first);
        try {
            await(firstEntered);
            Item canonical = queue.offerOrGetOutsideLock("same", key -> {
                calls.incrementAndGet();
                return new Item(key, 2);
            });
            assertEquals(new Item("same", 2), canonical);
            if (closeBeforeRecheck) {
                queue.closeForInsertions();
            }
            releaseFirst.countDown();
            if (closeBeforeRecheck) {
                var failure = assertThrows(ExecutionException.class, () -> first.get(2, TimeUnit.SECONDS));
                assertInstanceOf(RejectedExecutionException.class, failure.getCause());
            } else {
                assertSame(canonical, first.get(2, TimeUnit.SECONDS));
            }
            assertEquals(2, calls.get());
            assertSame(canonical, queue.poll());
            assertTrue(queue.isEmpty());
        } finally {
            releaseFirst.countDown();
            producer.join(TimeUnit.SECONDS.toMillis(5));
            assertFalse(producer.isAlive(), "factory producer did not finish");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void validationFailurePrecedesConcurrentWinnerAndClose(boolean close) throws Exception {
        Item candidate = new Item("same", 1);
        Item winner = new Item("same", 2);
        var failure = new IllegalStateException("candidate key extraction failed");
        var queue = new DeduplicatingBlockingQueue<Item>(1, item -> {
            if (item == candidate) {
                throw failure;
            }
            return item.key();
        });
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pending = new FutureTask<>(() -> queue.offerOrGetOutsideLock("same", key -> {
            entered.countDown();
            await(release);
            return candidate;
        }));
        Thread producer = Thread.ofVirtual().start(pending);
        try {
            await(entered);
            assertTrue(queue.offer(winner));
            if (close) {
                queue.closeForInsertions();
            }
            release.countDown();
            var thrown = assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertSame(failure, thrown.getCause());
            assertSame(winner, queue.poll());
            assertTrue(queue.isEmpty());
        } finally {
            release.countDown();
            producer.join(TimeUnit.SECONDS.toMillis(5));
            assertFalse(producer.isAlive());
        }
    }

    @Test
    void dequeuedWinnerDoesNotSuppressPendingCandidate() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Item>(1, Item::key);
        Item candidate = new Item("same", 1);
        Item winner = new Item("same", 2);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pending = new FutureTask<>(() -> queue.offerOrGetOutsideLock("same", key -> {
            entered.countDown();
            await(release);
            return candidate;
        }));
        Thread producer = Thread.ofVirtual().start(pending);
        try {
            await(entered);
            assertSame(winner, queue.offerOrGetOutsideLock("same", key -> winner));
            assertSame(winner, queue.poll());
            release.countDown();
            assertSame(candidate, pending.get(5, TimeUnit.SECONDS));
            assertSame(candidate, queue.poll());
            assertTrue(queue.isEmpty());
        } finally {
            release.countDown();
            producer.join(TimeUnit.SECONDS.toMillis(5));
            assertFalse(producer.isAlive());
        }
    }

    @Test
    void capacityCanBeLostWhileFactoryRuns() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Item>(1, Item::key);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        var first = new FutureTask<>(() -> queue.offerOrGetOutsideLock("candidate", key -> {
            calls.incrementAndGet();
            entered.countDown();
            await(release);
            return new Item(key, 1);
        }));
        Thread producer = Thread.ofVirtual().start(first);
        try {
            await(entered);
            Item occupying = new Item("occupying", 2);
            assertTrue(queue.offer(occupying));
            release.countDown();
            assertNull(first.get(2, TimeUnit.SECONDS));
            assertEquals(1, calls.get());
            assertSame(occupying, queue.take());
            assertTrue(queue.isEmpty());
        } finally {
            release.countDown();
            producer.join(TimeUnit.SECONDS.toMillis(5));
            assertFalse(producer.isAlive(), "factory producer did not finish");
        }
    }

    @Test
    void existingDuplicateAndFullQueueSkipFactory() throws InterruptedException {
        var queue = new DeduplicatingBlockingQueue<Item>(1, Item::key);
        Item original = new Item("same", 1);
        assertTrue(queue.offer(original));
        AtomicInteger calls = new AtomicInteger();
        assertSame(original, queue.offerOrGetOutsideLock("same", key -> {
            calls.incrementAndGet();
            return new Item(key, 2);
        }));
        assertNull(queue.offerOrGetOutsideLock("other", key -> {
            calls.incrementAndGet();
            return new Item(key, 3);
        }));
        assertEquals(0, calls.get());
        assertSame(original, queue.take());
    }

    @Test
    void factoryFailureAndCloseDoNotPublishCandidate() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Item>(2, Item::key);
        IllegalStateException failure = new IllegalStateException("factory failure");
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> queue.offerOrGetOutsideLock("failure", key -> { throw failure; })));
        assertThrows(IllegalArgumentException.class,
                () -> queue.offerOrGetOutsideLock("expected", key -> new Item("different", 1)));
        assertTrue(queue.isEmpty());

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var pending = new FutureTask<>(() -> queue.offerOrGetOutsideLock("closed", key -> {
            entered.countDown();
            await(release);
            return new Item(key, 2);
        }));
        Thread producer = Thread.ofVirtual().start(pending);
        try {
            await(entered);
            queue.closeForInsertions();
            release.countDown();
            ExecutionException exception = assertThrows(ExecutionException.class,
                    () -> pending.get(2, TimeUnit.SECONDS));
            assertInstanceOf(RejectedExecutionException.class, exception.getCause());
            assertTrue(queue.isEmpty());
        } finally {
            release.countDown();
            producer.join(TimeUnit.SECONDS.toMillis(5));
            assertFalse(producer.isAlive(), "factory producer did not finish");
        }
    }
}
