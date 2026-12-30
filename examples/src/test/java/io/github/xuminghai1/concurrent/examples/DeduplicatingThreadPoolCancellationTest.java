package io.github.xuminghai1.concurrent.examples;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Controlled dequeue boundaries, not timing-based cancellation races. */
final class DeduplicatingThreadPoolCancellationTest {
    @Test
    void cancelledRepresentativeIsReleasedOnlyByDequeue() throws Exception {
        for (boolean lazy : new boolean[]{false, true}) {
            for (boolean interrupt : new boolean[]{false, true}) {
                checkReentry(lazy, interrupt);
            }
        }
    }

    @Test
    void sharedFutureCannotRunOrDetachPendingTask() throws Exception {
        for (boolean lazy : new boolean[]{false, true}) {
            var pool = new DeduplicatingThreadPool(1, 1);
            var gate = new Gate();
            var runs = new AtomicInteger();
            var original = new Keyed(7, runs::incrementAndGet);
            try {
                pool.submit(gate);
                assertTrue(gate.started.await(5, TimeUnit.SECONDS));
                var pending = submit(pool, lazy, original);
                var duplicate = submit(pool, !lazy, new Keyed(7, () -> fail("duplicate ran")));
                assertSame(pending, duplicate);
                if (duplicate instanceof Runnable executable) {
                    executable.run();
                }
                var drained = pool.shutdownNow();
                assertEquals(1, drained.size());
                assertSame(original, drained.getFirst());
                assertEquals(0, runs.get());
                assertTrue(pending.isCancelled());
                assertFalse(duplicate instanceof Runnable);
            } finally {
                gate.release.countDown();
                pool.shutdownNow();
                assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
            }
        }
    }

    private static void checkReentry(boolean lazy, boolean interrupt) throws Exception {
        var pool = new DeduplicatingThreadPool(1, 2);
        var before = new Gate();
        var after = new Gate();
        var cancelledRuns = new AtomicInteger();
        var duplicateRuns = new AtomicInteger();
        var successorRuns = new AtomicInteger();
        try {
            Future<Void> first = pool.submit(before);
            assertTrue(before.started.await(5, TimeUnit.SECONDS));
            Future<Void> cancelled = submit(pool, lazy, new Keyed(7, cancelledRuns::incrementAndGet));
            Future<Void> boundary = pool.submit(after);
            assertTrue(cancelled.cancel(interrupt));
            assertTrue(cancelled.isCancelled());
            assertThrows(CancellationException.class, () -> cancelled.get(5, TimeUnit.SECONDS));
            assertSame(cancelled, pool.submit(new Keyed(7, duplicateRuns::incrementAndGet)));
            assertSame(cancelled, pool.submitLazy(new Keyed(7, duplicateRuns::incrementAndGet)));
            assertEquals(2, pool.queuedTaskCount(), "cancellation must not remove the queued representative");

            before.release.countDown();
            assertTrue(after.started.await(5, TimeUnit.SECONDS));
            first.get(5, TimeUnit.SECONDS);
            // A single worker has passed the cancelled entry and is now held
            // in the following task: the old key is definitely dequeued.
            assertEquals(0, pool.queuedTaskCount());
            Future<Void> successor = submit(pool, !lazy, new Keyed(7, successorRuns::incrementAndGet));
            assertNotSame(cancelled, successor);
            assertFalse(successor.isDone());
            assertSame(successor, pool.submit(new Keyed(7, duplicateRuns::incrementAndGet)));
            assertSame(successor, pool.submitLazy(new Keyed(7, duplicateRuns::incrementAndGet)));
            assertEquals(1, pool.queuedTaskCount());
            after.release.countDown();
            boundary.get(5, TimeUnit.SECONDS);
            successor.get(5, TimeUnit.SECONDS);
            pool.shutdown();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
            assertEquals(0, cancelledRuns.get());
            assertEquals(0, duplicateRuns.get());
            assertEquals(1, successorRuns.get());
            assertEquals(0, pool.queuedTaskCount());
        } finally {
            before.release.countDown();
            after.release.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static Future<Void> submit(DeduplicatingThreadPool pool, boolean lazy, Runnable task) {
        return lazy ? pool.submitLazy(task) : pool.submit(task);
    }

    private record Keyed(int key, Runnable body) implements Runnable {
        @Override public int hashCode() { return key; }
        @Override public boolean equals(Object other) { return other instanceof Keyed k && key == k.key; }
        @Override public void run() { body.run(); }
    }

    private static final class Gate implements Runnable {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        @Override public void run() {
            started.countDown();
            try {
                assertTrue(release.await(5, TimeUnit.SECONDS), "worker gate timed out");
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError(failure);
            }
        }
    }
}
