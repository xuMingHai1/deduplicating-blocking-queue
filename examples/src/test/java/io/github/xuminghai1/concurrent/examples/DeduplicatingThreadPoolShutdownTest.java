package io.github.xuminghai1.concurrent.examples;

import io.github.xuminghai1.concurrent.DeduplicatingBlockingQueue;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Directed adapter histories; the private lock is held only to delay admission's return. */
final class DeduplicatingThreadPoolShutdownTest {
    private static final long TIMEOUT_SECONDS = 5;

    @Test
    void orderlyShutdownPreservesLazyAdmissionThatHasNotReturned() throws Exception {
        checkPublishedAdmission(false);
    }

    @Test
    void shutdownNowCancelsSharedLazyFutureBeforeAdmissionReturns() throws Exception {
        checkPublishedAdmission(true);
    }

    private static void checkPublishedAdmission(boolean immediate) throws Exception {
        var pool = new DeduplicatingThreadPool(1, 2);
        var gate = new WorkerGate();
        var order = new ArrayList<Integer>();
        var first = new KeyedTask(1, () -> order.add(1));
        var second = new KeyedTask(2, () -> order.add(2));
        var duplicate = new KeyedTask(1, () -> {
            throw new AssertionError("duplicate body executed");
        });
        var admission = new FutureTask<>(() -> pool.submitLazy(first));
        Thread submitter = Thread.ofPlatform().daemon().unstarted(admission);
        try {
            Future<Void> running = pool.submit(gate);
            await(gate.started);
            Object queue = field(pool, "queue", DeduplicatingBlockingQueue.class);
            ReentrantLock takeLock = field(queue, "takeLock", ReentrantLock.class);
            Future<Void> canonical;
            Future<Void> tail;
            assertTrue(takeLock.tryLock(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            try {
                submitter.start();
                awaitLockWaiter(takeLock, submitter);
                // The worker is occupied, and the only producer has released
                // putLock after publication. Its empty-to-nonempty notification
                // is waiting here. No other actor can hold putLock while waiting
                // for this lock when the test calls shutdown below.
                assertEquals(1, pool.queuedTaskCount());
                assertFalse(admission.isDone());
                canonical = pool.submit(duplicate);
                assertSame(canonical, pool.submitLazy(duplicate));
                tail = pool.submitLazy(second);
                assertEquals(2, pool.queuedTaskCount());

                if (immediate) {
                    // A caller's cancellation does not remove the queued original.
                    assertTrue(tail.cancel(false));
                    var equalTail = new KeyedTask(2, () -> {
                        throw new AssertionError("cancelled duplicate body executed");
                    });
                    assertSame(tail, pool.submit(equalTail));
                    assertSame(tail, pool.submitLazy(equalTail));
                    List<Runnable> drained = pool.shutdownNow();
                    assertEquals(2, drained.size());
                    assertSame(first, drained.get(0));
                    assertSame(second, drained.get(1));
                    assertCancelled(canonical);
                    assertCancelled(tail);
                    assertEquals(0, pool.queuedTaskCount());
                    await(gate.interrupted);
                    assertFalse(running.isDone(), "interrupt must not automatically cancel running work");
                    assertFalse(pool.isTerminated());
                } else {
                    pool.shutdown();
                    assertEquals(2, pool.queuedTaskCount());
                    assertFalse(canonical.isDone());
                    assertFalse(tail.isDone());
                }
                assertTrue(pool.isShutdown());
                assertFalse(admission.isDone(), "shutdown must finish before the delayed submission");
                for (Runnable rejected : List.of(duplicate, new KeyedTask(3, () -> {}))) {
                    assertThrows(RejectedExecutionException.class, () -> pool.submit(rejected));
                    assertThrows(RejectedExecutionException.class, () -> pool.submitLazy(rejected));
                }
            } finally {
                takeLock.unlock();
            }
            Future<Void> returnedAfterShutdown = admission.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertSame(canonical, returnedAfterShutdown);
            if (immediate) {
                assertCancelled(returnedAfterShutdown);
            }
            gate.release.countDown();
            running.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertFalse(running.isCancelled());
            if (!immediate) {
                canonical.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                tail.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
            assertTrue(pool.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertEquals(immediate ? List.of() : List.of(1, 2), order);
            assertEquals(0, pool.queuedTaskCount());
            assertTrue(pool.isTerminated());
        } finally {
            gate.release.countDown();
            submitter.interrupt();
            submitter.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
            pool.shutdownNow();
            assertFalse(submitter.isAlive(), "submission thread leaked");
            assertTrue(pool.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS), "worker leaked");
        }
    }

    private record KeyedTask(int key, Runnable body) implements Runnable {
        @Override public void run() { body.run(); }
        @Override public int hashCode() { return key; }
        @Override public boolean equals(Object other) {
            return other instanceof KeyedTask task && key == task.key;
        }
    }

    /** Keeps the worker occupied even after shutdownNow's interrupt, until released. */
    private static final class WorkerGate implements Runnable {
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final CountDownLatch interrupted = new CountDownLatch(1);

        @Override public void run() {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
            boolean wasInterrupted = false;
            started.countDown();
            try {
                for (;;) {
                    try {
                        assertTrue(release.await(Math.max(0, deadline - System.nanoTime()),
                                TimeUnit.NANOSECONDS), "worker gate timed out");
                        return;
                    } catch (InterruptedException expected) {
                        wasInterrupted = true;
                        interrupted.countDown();
                    }
                }
            } finally {
                if (wasInterrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private static void assertCancelled(Future<?> future) {
        assertTrue(future.isCancelled());
        assertThrows(CancellationException.class,
                () -> future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "latch timed out");
    }

    private static void awaitLockWaiter(ReentrantLock lock, Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (!lock.hasQueuedThread(thread)) {
            assertTrue(thread.isAlive(), "submission exited before reaching notification");
            assertTrue(System.nanoTime() < deadline, "submission did not reach notification");
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }

    private static <T> T field(Object owner, String name, Class<T> type)
            throws ReflectiveOperationException {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return type.cast(field.get(owner));
    }
}
