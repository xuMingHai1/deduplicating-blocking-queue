package io.github.xuminghai1.concurrent;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Directed shutdown histories; barriers are test-only, not supported callback usage. */
final class DeduplicatingBlockingQueueCloseTest {
    private static final long TIMEOUT_SECONDS = 5L;

    private record Element(int key, String submission) {}

    private record Operation<T>(Thread thread, FutureTask<T> result) {
        T await() throws Exception {
            return result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void admittedFactoryCanReturnAfterCloseCompletes() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Element>(2, Element::key);
        Element accepted = new Element(1, "accepted factory");
        ReentrantLock putLock = field(queue, "putLock", ReentrantLock.class);
        ReentrantLock takeLock = field(queue, "takeLock", ReentrantLock.class);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        try {
            Operation<Element> admission;
            assertTrue(takeLock.tryLock(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            try {
                admission = start(threads, () -> queue.offerOrGet(accepted.key(), key -> {
                    entered.countDown();
                    awaitRelease(release);
                    return accepted;
                }));
                assertTrue(entered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                Operation<Void> close = start(threads, () -> {
                    queue.closeForInsertions();
                    return null;
                });
                awaitLockWaiter(putLock, close.thread());
                assertFalse(queue.isClosedForInsertions(), "close bypassed the active factory");
                release.countDown();
                close.await();
                // Admission has published, but its empty-to-nonempty signal is
                // held behind takeLock. Close need not wait for the method return.
                awaitLockWaiter(takeLock, admission.thread());
                assertTrue(queue.isClosedForInsertions());
                assertEquals(1, queue.size());
                assertFalse(admission.result().isDone());
            } finally {
                takeLock.unlock();
            }
            assertSame(accepted, admission.await());
            assertRejectedInsertions(queue, accepted.key());
            assertSame(accepted, queue.poll(), "close discarded or replaced accepted work");
            assertTrue(queue.isEmpty());
            queue.closeForInsertions();
            assertTrue(queue.isClosedForInsertions(), "repeated close reopened the queue");
        } finally {
            release.countDown();
            stop(threads);
        }
    }

    @Test
    void closeBeforeLockAdmissionRejectsQueuedFactoriesWithoutCallingThem() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Element>(2, Element::key);
        Element original = new Element(1, "original");
        queue.add(original);
        ReentrantLock putLock = field(queue, "putLock", ReentrantLock.class);
        AtomicInteger calls = new AtomicInteger();
        List<Thread> threads = new ArrayList<>();
        List<Operation<RejectedExecutionException>> submissions = new ArrayList<>();
        try {
            assertTrue(putLock.tryLock(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            try {
                // Both an existing key and a new key have invoked the API before
                // close, but neither has acquired the insertion lock yet.
                for (int key : new int[]{1, 2}) {
                    var submission = start(threads, () -> assertThrows(
                            RejectedExecutionException.class, () -> queue.offerOrGet(key, k -> {
                                calls.incrementAndGet();
                                return new Element(k, "must not be created");
                            })));
                    submissions.add(submission);
                    awaitLockWaiter(putLock, submission.thread());
                }
                queue.closeForInsertions();
                assertTrue(queue.isClosedForInsertions());
            } finally {
                putLock.unlock();
            }
            for (var submission : submissions) {
                submission.await();
            }
            assertEquals(0, calls.get());
            assertRejectedInsertions(queue, original.key());
            assertEquals(1, queue.size());
            assertSame(original, queue.poll());
            assertTrue(queue.isEmpty());
        } finally {
            stop(threads);
        }
    }

    @Test
    void failedFactoryReleasesQueuedCloseAndPreservesAcceptedTail() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Element>(3, Element::key);
        Element first = new Element(1, "first");
        Element second = new Element(2, "second");
        queue.add(first);
        queue.add(second);
        ReentrantLock putLock = field(queue, "putLock", ReentrantLock.class);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var failure = new IllegalStateException("factory failed while close was queued");
        List<Thread> threads = new ArrayList<>();
        try {
            var admission = start(threads, () -> assertThrows(IllegalStateException.class,
                    () -> queue.offerOrGet(3, key -> {
                        entered.countDown();
                        awaitRelease(release);
                        throw failure;
                    })));
            assertTrue(entered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            var close = start(threads, () -> {
                queue.closeForInsertions();
                return null;
            });
            awaitLockWaiter(putLock, close.thread());
            assertFalse(queue.isClosedForInsertions());
            release.countDown();
            assertSame(failure, admission.await());
            close.await();
            assertTrue(queue.isClosedForInsertions());
            assertEquals(2, queue.size(), "failed factory published an element");
            assertSame(first, queue.poll());
            assertSame(second, queue.poll());
            assertTrue(queue.isEmpty());
        } finally {
            release.countDown();
            stop(threads);
        }
    }

    @Test
    void closeRejectsAllConditionWaitersWithoutReleasingCapacity() throws Exception {
        var queue = new DeduplicatingBlockingQueue<Element>(1, Element::key);
        Element original = new Element(0, "original");
        queue.add(original);
        ReentrantLock putLock = field(queue, "putLock", ReentrantLock.class);
        Condition notFull = field(queue, "notFull", Condition.class);
        List<Thread> threads = new ArrayList<>();
        try {
            var put = start(threads, () -> assertThrows(RejectedExecutionException.class,
                    () -> queue.put(new Element(1, "blocked put"))));
            awaitConditionWaiters(putLock, notFull, 1);
            var offer = start(threads, () -> assertThrows(RejectedExecutionException.class,
                    () -> queue.offer(new Element(2, "blocked offer"), 1, TimeUnit.DAYS)));
            awaitConditionWaiters(putLock, notFull, 2);

            queue.closeForInsertions();
            // No dequeue, second close, or extra signal can rescue either waiter.
            // The operation timeout is much longer than this test's completion bound.
            put.await();
            offer.await();
            assertTrue(queue.isClosedForInsertions());
            assertEquals(1, queue.size());
            assertEquals(0, queue.remainingCapacity());
            assertRejectedInsertions(queue, original.key());
            assertSame(original, queue.poll());
            assertTrue(queue.isEmpty());
        } finally {
            stop(threads);
        }
    }

    @Test
    void closeRejectsSignalledProducersBeforeLockReacquisition() throws Exception {
        for (boolean timed : new boolean[]{false, true}) {
            for (boolean duplicate : new boolean[]{false, true}) {
                var queue = new DeduplicatingBlockingQueue<Element>(2, Element::key);
                Element head = new Element(0, "removed head");
                Element tail = new Element(1, "accepted tail");
                Element candidate = new Element(2, "waiting submission");
                Element canonical = new Element(2, "accepted representative");
                queue.add(head);
                queue.add(tail);
                ReentrantLock lock = field(queue, "putLock", ReentrantLock.class);
                Condition condition = field(queue, "notFull", Condition.class);
                List<Thread> threads = new ArrayList<>();
                try {
                    var admission = start(threads, () -> assertThrows(
                            RejectedExecutionException.class, () -> {
                                if (timed) {
                                    queue.offer(candidate, 1, TimeUnit.DAYS);
                                } else {
                                    queue.put(candidate);
                                }
                            }));
                    awaitConditionWaiters(lock, condition, 1);
                    assertTrue(lock.tryLock(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                    try {
                        assertSame(head, queue.poll());
                        // Poll has signalled, but this lock prevents re-admission.
                        awaitLockWaiter(lock, admission.thread());
                        assertEquals(0, lock.getWaitQueueLength(condition));
                        assertFalse(admission.result().isDone());
                        if (duplicate) {
                            assertSame(canonical, queue.offerOrGet(canonical));
                        }
                        queue.closeForInsertions();
                    } finally {
                        lock.unlock();
                    }
                    // No further dequeue or signal may be needed for rejection.
                    admission.await();
                    assertTrue(queue.isClosedForInsertions());
                    assertEquals(duplicate ? 2 : 1, queue.size());
                    assertEquals(duplicate ? 0 : 1, queue.remainingCapacity());
                    assertSame(tail, queue.poll());
                    if (duplicate) {
                        assertSame(canonical, queue.poll());
                    }
                    assertTrue(queue.isEmpty());
                    assertEquals(2, queue.remainingCapacity());
                    assertRejectedInsertions(queue, candidate.key());
                } finally {
                    stop(threads);
                }
            }
        }
    }

    private static void assertRejectedInsertions(DeduplicatingBlockingQueue<Element> queue,
                                                 int existingKey) {
        for (int key : new int[]{existingKey, 99}) {
            Element value = new Element(key, "after close");
            assertThrows(RejectedExecutionException.class, () -> queue.offer(value));
            assertThrows(RejectedExecutionException.class, () -> queue.put(value));
            assertThrows(RejectedExecutionException.class,
                    () -> queue.offer(value, 0, TimeUnit.NANOSECONDS));
            assertThrows(RejectedExecutionException.class, () -> queue.offerOrGet(value));
            assertThrows(RejectedExecutionException.class, () -> queue.offerOrGet(key, k -> {
                throw new AssertionError("closed queue invoked a factory");
            }));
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
        Field field = DeduplicatingBlockingQueue.class.getDeclaredField(name);
        field.setAccessible(true);
        return type.cast(field.get(queue));
    }

    private static void awaitRelease(CountDownLatch release) {
        try {
            assertTrue(release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "factory not released");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("factory barrier interrupted", interrupted);
        }
    }

    private static void awaitLockWaiter(ReentrantLock lock, Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (!lock.hasQueuedThread(thread)) {
            assertTrue(System.nanoTime() < deadline, "operation did not enter lock queue");
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }

    private static void awaitConditionWaiters(ReentrantLock lock, Condition condition, int count)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        for (;;) {
            assertTrue(lock.tryLock(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            try {
                if (lock.getWaitQueueLength(condition) == count) {
                    return;
                }
            } finally {
                lock.unlock();
            }
            assertTrue(System.nanoTime() < deadline, "producers did not await capacity");
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }

    private static void stop(List<Thread> threads) throws InterruptedException {
        for (Thread thread : threads) {
            thread.interrupt();
        }
        List<Thread> survivors = new ArrayList<>();
        for (Thread thread : threads) {
            thread.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            if (thread.isAlive()) {
                survivors.add(thread);
            }
        }
        assertTrue(survivors.isEmpty(), "close history threads survived: " + survivors);
    }
}
