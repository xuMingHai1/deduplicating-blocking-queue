package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Directed timeout/lock histories, not wall-clock latency assertions. */
final class DeduplicatingBlockingQueueTimedTest {
    private static final long BOUND_SECONDS = 5L;
    private static final long WAIT_SECONDS = 1L;

    private record Element(int key, String submission) {}

    private static final class FailingKey {
        private final int id;
        private final IllegalStateException failure = new IllegalStateException("equality failure");
        private boolean fail; // Set and read under the queue's producer lock.

        private FailingKey(int id) { this.id = id; }
        @Override public int hashCode() { return 0; }
        @Override public boolean equals(Object other) {
            if (fail) { throw failure; }
            return other instanceof FailingKey key && id == key.id;
        }
    }

    @Test
    void timedOfferEqualityFailureAfterAwaitHandsOffCapacity() throws Exception {
        var queue = new DeduplicatingBlockingQueue<FailingKey>(2);
        var head = new FailingKey(0);
        var tail = new FailingKey(1);
        var failing = new FailingKey(2);
        var healthy = new FailingKey(3);
        queue.add(head);
        queue.add(tail);
        ReentrantLock lock = field(queue, "putLock", ReentrantLock.class);
        Condition condition = field(queue, "notFull", Condition.class);
        List<Thread> threads = new ArrayList<>();
        try {
            var first = start(threads, () -> assertThrows(IllegalStateException.class,
                    () -> queue.offer(failing, 1, TimeUnit.DAYS)));
            lockAfterConditionWait(lock, condition);
            lock.unlock();
            var second = start(threads, () -> queue.offer(healthy, 1, TimeUnit.DAYS));
            lockAfterConditionWait(lock, condition, 2);
            try {
                failing.fail = true;
                assertSame(head, queue.poll());
                // The single dequeue transfers only the oldest condition waiter.
                assertTrue(lock.hasQueuedThread(first.thread()));
                assertEquals(1, lock.getWaitQueueLength(condition));
                assertFalse(second.result().isDone());
            } finally {
                lock.unlock();
            }
            assertSame(failing.failure, first.await());
            // No further dequeue or test signal may rescue this producer.
            assertTrue(second.await());
            assertEquals(2, queue.size());
            assertEquals(0, queue.remainingCapacity());
            assertSame(tail, queue.poll());
            assertSame(healthy, queue.poll());
            assertNull(queue.poll());
            failing.fail = false; // Both producer operations have completed.
            assertSame(failing, queue.offerOrGet(failing));
            assertSame(failing, queue.poll());
            assertEquals(2, queue.remainingCapacity());
        } finally {
            stop(threads);
        }
    }

    private record Operation<T>(Thread thread, FutureTask<T> result) {
        T await() throws Exception { return result.get(BOUND_SECONDS, TimeUnit.SECONDS); }
    }

    @Test
    void saturatedPositiveTimeoutWaitsForRealQueueProgress() throws Exception {
        for (boolean producer : new boolean[]{true, false}) {
            var queue = new DeduplicatingBlockingQueue<Element>(2, Element::key);
            Element first = new Element(0, "first");
            Element second = new Element(1, "second");
            Element candidate = new Element(2, "candidate");
            if (producer) {
                queue.add(first);
                queue.add(second);
            }
            ReentrantLock lock = field(queue, producer ? "putLock" : "takeLock", ReentrantLock.class);
            Condition condition = field(queue, producer ? "notFull" : "notEmpty", Condition.class);
            List<Thread> threads = new ArrayList<>();
            try {
                var operation = start(threads, () -> producer
                        ? queue.offer(candidate, Long.MAX_VALUE, TimeUnit.DAYS)
                        : queue.poll(Long.MAX_VALUE, TimeUnit.DAYS));
                lockAfterConditionWait(lock, condition);
                try {
                    assertFalse(operation.result().isDone());
                } finally {
                    lock.unlock();
                }
                // Only a real queue transition releases the observed waiter.
                if (producer) {
                    assertSame(first, queue.poll());
                    assertEquals(Boolean.TRUE, operation.await());
                    assertSame(second, queue.poll());
                    assertSame(candidate, queue.offerOrGet(new Element(2, "duplicate")));
                    assertSame(candidate, queue.poll());
                } else {
                    assertTrue(queue.offer(candidate));
                    assertSame(candidate, operation.await());
                }
                assertNull(queue.poll());
                assertEquals(2, queue.remainingCapacity());
                assertSame(candidate, queue.offerOrGet(candidate));
                assertSame(candidate, queue.poll());
            } finally {
                stop(threads);
            }
        }
    }

    @Test
    void nonpositiveTimeoutStillChecksImmediateQueueState() throws Exception {
        for (long timeout : new long[]{0, -1, Long.MIN_VALUE}) {
            var queue = new DeduplicatingBlockingQueue<Element>(1, Element::key);
            Element original = new Element(0, "original");
            Element candidate = new Element(1, "candidate");
            List<Thread> threads = new ArrayList<>();
            try {
                // Bound the worker so an accidental saturated positive wait cannot hang the suite.
                var operation = start(threads, () -> {
                    assertNull(queue.poll(timeout, TimeUnit.DAYS));
                    assertTrue(queue.offer(original, timeout, TimeUnit.DAYS));
                    assertFalse(queue.offer(new Element(0, "duplicate"), timeout, TimeUnit.DAYS));
                    assertFalse(queue.offer(candidate, timeout, TimeUnit.DAYS));
                    assertSame(original, queue.poll(timeout, TimeUnit.DAYS));
                    assertTrue(queue.offer(candidate, timeout, TimeUnit.DAYS));
                    assertSame(candidate, queue.poll(timeout, TimeUnit.DAYS));
                    return queue.remainingCapacity();
                });
                assertEquals(1, operation.await());
                assertTrue(queue.isEmpty());
            } finally {
                stop(threads);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(QueueImplementation.class)
    void timedOfferRejectsCloseAfterTimeoutBeforeReacquiringLock(QueueImplementation implementation)
            throws Exception {
        var subject = implementation.<Element>create(1, Element::key);
        var queue = subject.queue();
        var original = new Element(0, "original");
        var candidate = new Element(1, "timed offer");
        queue.add(original);
        String lockName = implementation == QueueImplementation.LINKED_HASH_MAP ? "lock" : "putLock";
        ReentrantLock lock = field(queue, lockName, ReentrantLock.class);
        Condition condition = field(queue, "notFull", Condition.class);
        List<Thread> threads = new ArrayList<>();
        try {
            var operation = start(threads, () -> assertThrows(RejectedExecutionException.class,
                    () -> queue.offer(candidate, WAIT_SECONDS, TimeUnit.SECONDS)));
            lockAfterConditionWait(lock, condition);
            try {
                // Let the wait expire without a signal, then close before the producer can recheck.
                awaitLockWaiter(lock, operation.thread());
                assertEquals(0, lock.getWaitQueueLength(condition));
                assertFalse(operation.result().isDone());
                subject.closeForInsertions();
            } finally {
                lock.unlock();
            }
            operation.await();
            assertTrue(subject.isClosedForInsertions());
            assertSame(original, queue.poll());
            assertTrue(queue.isEmpty());
            assertEquals(1, queue.remainingCapacity());
        } finally {
            stop(threads);
        }
    }

    @Test
    void timedOfferRechecksQueueAfterTimeoutBeforeReacquiringLock() throws Exception {
        for (boolean releaseCapacity : new boolean[]{false, true}) {
            var queue = new DeduplicatingBlockingQueue<Element>(1, Element::key);
            Element original = new Element(0, "original");
            Element candidate = new Element(1, "timed offer");
            queue.add(original);
            ReentrantLock lock = field(queue, "putLock", ReentrantLock.class);
            Condition condition = field(queue, "notFull", Condition.class);
            List<Thread> threads = new ArrayList<>();
            try {
                var operation = start(threads,
                        () -> queue.offer(candidate, WAIT_SECONDS, TimeUnit.SECONDS));
                lockAfterConditionWait(lock, condition);
                try {
                    // No signal or interrupt: transfer to the lock queue proves
                    // the finite condition wait expired. Keep reacquisition blocked.
                    awaitLockWaiter(lock, operation.thread());
                    assertEquals(0, lock.getWaitQueueLength(condition));
                    assertFalse(operation.result().isDone());
                    if (releaseCapacity) {
                        assertSame(original, queue.poll());
                    }
                } finally {
                    lock.unlock();
                }
                assertEquals(releaseCapacity, operation.await());
                Element expected = releaseCapacity ? candidate : original;
                assertEquals(1, queue.size());
                assertEquals(0, queue.remainingCapacity());
                assertSame(expected, queue.offerOrGet(new Element(expected.key(), "lookup")));
                assertSame(expected, queue.poll());
                assertTrue(queue.isEmpty());
                // Expired submissions must not reserve a key.
                assertSame(candidate, queue.offerOrGet(candidate));
                assertSame(candidate, queue.poll());
                System.out.println("Timed offer after timeout transfer: capacityReleased=" + releaseCapacity);
            } finally {
                stop(threads);
            }
        }
    }

    @Test
    void timedPollRechecksQueueAfterTimeoutBeforeReacquiringLock() throws Exception {
        for (boolean insert : new boolean[]{false, true}) {
            var queue = new DeduplicatingBlockingQueue<Element>(1);
            Element element = new Element(1, "late arrival");
            ReentrantLock put = field(queue, "putLock", ReentrantLock.class);
            ReentrantLock take = field(queue, "takeLock", ReentrantLock.class);
            Condition condition = field(queue, "notEmpty", Condition.class);
            List<Thread> threads = new ArrayList<>();
            try {
                var operation = start(threads,
                        () -> queue.poll(WAIT_SECONDS, TimeUnit.SECONDS));
                // Any insertion below takes put then take, including test control.
                assertTrue(put.tryLock(BOUND_SECONDS, TimeUnit.SECONDS));
                try {
                    lockAfterConditionWait(take, condition);
                    try {
                        awaitLockWaiter(take, operation.thread());
                        assertEquals(0, take.getWaitQueueLength(condition));
                        assertFalse(operation.result().isDone());
                        if (insert) {
                            assertTrue(queue.offer(element));
                        }
                    } finally {
                        take.unlock();
                    }
                } finally {
                    put.unlock();
                }
                assertSame(insert ? element : null, operation.await());
                assertTrue(queue.isEmpty());
                assertEquals(1, queue.remainingCapacity());
                assertSame(element, queue.offerOrGet(element));
                assertSame(element, queue.poll());
                System.out.println("Timed poll after timeout transfer: inserted=" + insert);
            } finally {
                stop(threads);
            }
        }
    }

    @Test
    void timedOperationsRespondToInterruptWhileAcquiringInitialLock() throws Exception {
        for (boolean producer : new boolean[]{true, false}) {
            var queue = new DeduplicatingBlockingQueue<Element>(2);
            Element original = new Element(0, "original");
            Element candidate = new Element(1, "candidate");
            queue.add(original);
            ReentrantLock lock = field(queue, producer ? "putLock" : "takeLock", ReentrantLock.class);
            List<Thread> threads = new ArrayList<>();
            try {
                assertTrue(lock.tryLock(BOUND_SECONDS, TimeUnit.SECONDS));
                try {
                    var operation = start(threads, () -> {
                        assertThrows(InterruptedException.class, () -> {
                            if (producer) {
                                queue.offer(candidate, 1, TimeUnit.DAYS);
                            } else {
                                queue.poll(1, TimeUnit.DAYS);
                            }
                        });
                        return Thread.currentThread().isInterrupted();
                    });
                    awaitLockWaiter(lock, operation.thread());
                    operation.thread().interrupt();
                    // Completion must not require releasing the initial lock.
                    assertFalse(operation.await(), "InterruptedException did not clear status");
                } finally {
                    lock.unlock();
                }
                assertEquals(1, queue.size());
                assertSame(original, queue.poll());
                assertNull(queue.poll());
                assertSame(candidate, queue.offerOrGet(candidate));
                assertSame(candidate, queue.poll());
            } finally {
                stop(threads);
            }
        }
    }

    private static <T> Operation<T> start(List<Thread> threads, Callable<T> action) {
        var result = new FutureTask<T>(action);
        Thread thread = Thread.ofVirtual().start(result);
        threads.add(thread);
        return new Operation<>(thread, result);
    }

    private static <T> T field(Object queue, String name, Class<T> type)
            throws ReflectiveOperationException {
        Field field = queue.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return type.cast(field.get(queue));
    }

    /** Returns with the lock held only after observing an actual condition waiter. */
    private static void lockAfterConditionWait(ReentrantLock lock, Condition condition)
            throws InterruptedException {
        lockAfterConditionWait(lock, condition, 1);
    }

    private static void lockAfterConditionWait(ReentrantLock lock, Condition condition, int count)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(BOUND_SECONDS);
        for (;;) {
            long remaining = deadline - System.nanoTime();
            assertTrue(remaining > 0L, "operation did not await its condition");
            assertTrue(lock.tryLock(remaining, TimeUnit.NANOSECONDS));
            if (lock.getWaitQueueLength(condition) == count) {
                return;
            }
            lock.unlock();
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }

    private static void awaitLockWaiter(ReentrantLock lock, Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(BOUND_SECONDS);
        while (!lock.hasQueuedThread(thread)) {
            assertTrue(System.nanoTime() < deadline, "operation did not enter lock queue");
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }

    private static void stop(List<Thread> threads) throws InterruptedException {
        for (Thread thread : threads) {
            thread.interrupt();
        }
        for (Thread thread : threads) {
            thread.join(TimeUnit.SECONDS.toMillis(BOUND_SECONDS));
            assertFalse(thread.isAlive(), "timed operation survived cleanup");
        }
    }
}
