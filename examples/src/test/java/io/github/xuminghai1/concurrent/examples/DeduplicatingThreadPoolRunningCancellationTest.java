package io.github.xuminghai1.concurrent.examples;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

final class DeduplicatingThreadPoolRunningCancellationTest {
    @Test
    void cancelTrueInterruptsOnlyTheRunningSubmission() throws Exception {
        checkRunningCancellation(true);
    }

    @Test
    void cancelFalseLetsTheRunningBodyFinish() throws Exception {
        checkRunningCancellation(false);
    }

    @Test
    void cancellingFirstOfTwoEqualRunningTasksLeavesSecondAndQueuedCopyAlone() throws Exception {
        var pool = new DeduplicatingThreadPool(2, 1);
        var firstStarted = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var firstInterrupted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var runs = new AtomicInteger();
        Runnable task = () -> {
            int invocation = runs.incrementAndGet();
            if (invocation == 1) {
                firstStarted.countDown();
                try {
                    release.await();
                } catch (InterruptedException expected) {
                    firstInterrupted.countDown();
                }
            } else if (invocation == 2) {
                secondStarted.countDown();
            }
            // Keep both workers occupied even after cancellation until queue identity is checked.
            try {
                release.await();
            } catch (InterruptedException unexpected) {
                throw new AssertionError("unexpected interrupt on invocation " + invocation, unexpected);
            }
        };
        try {
            var first = pool.submit(task);
            assertTrue(firstStarted.await(5, TimeUnit.SECONDS));
            var second = pool.submitLazy(task);
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
            var queued = pool.submit(task);
            assertNotSame(first, second);
            assertNotSame(second, queued);
            assertNotSame(first, queued);

            assertTrue(first.cancel(true));
            assertTrue(firstInterrupted.await(5, TimeUnit.SECONDS));
            assertFalse(second.isDone());
            assertSame(queued, pool.submitLazy(task));
            assertFalse(queued.isDone());
            release.countDown();
            second.get(5, TimeUnit.SECONDS);
            queued.get(5, TimeUnit.SECONDS);
            assertEquals(3, runs.get());
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }


    private static void checkRunningCancellation(boolean interrupt) throws Exception {
        var pool = new DeduplicatingThreadPool(1, 1);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var runs = new AtomicInteger();
        var successorInterrupted = new AtomicBoolean();
        Runnable task = () -> {
            if (runs.incrementAndGet() == 1) {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException expected) {
                    interrupted.countDown();
                }
            } else {
                successorInterrupted.set(Thread.currentThread().isInterrupted());
            }
        };
        try {
            var running = pool.submit(task);
            assertTrue(started.await(5, TimeUnit.SECONDS));
            // Dequeue has released the key even though the first invocation is still running.
            var successor = pool.submitLazy(task);
            assertNotSame(running, successor);
            assertSame(successor, pool.submit(task));

            assertTrue(running.cancel(interrupt));
            assertThrows(CancellationException.class, () -> running.get(5, TimeUnit.SECONDS));
            assertFalse(running.cancel(true));
            if (interrupt) {
                assertTrue(interrupted.await(5, TimeUnit.SECONDS), "running task missed interrupt");
            } else {
                assertFalse(successor.isDone());
                assertSame(successor, pool.submitLazy(task));
            }
            release.countDown();
            successor.get(5, TimeUnit.SECONDS);
            // Cancellation alone can precede cleanup. The sole worker has now left Task.run.
            assertNull(DeduplicatingThreadPoolFutureTest.originalOf(running));
            assertEquals(interrupt, interrupted.getCount() == 0);
            assertFalse(successorInterrupted.get());
            assertEquals(2, runs.get());
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }
}
