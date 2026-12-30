package io.github.xuminghai1.concurrent.examples;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

final class DeduplicatingThreadPoolFutureTest {
    @Test
    void duplicateCallersObserveTheOriginalOutcome() throws Exception {
        var pool = new DeduplicatingThreadPool(1, 4);
        var release = new CountDownLatch(1);
        try {
            // FIFO keeps all three representatives queued until the sole worker passes this gate.
            var gate = blockWorker(pool, release);
            var cause = new IllegalArgumentException("original failure");
            Runnable failing = () -> { throw cause; };
            Runnable succeeding = () -> {};
            var ran = new AtomicBoolean();
            Runnable cancelled = () -> ran.set(true);

            var failure = pool.submitLazy(failing);
            var success = pool.submit(succeeding);
            var cancellation = pool.submit(cancelled);
            assertSame(failure, pool.submit(failing));
            assertSame(success, pool.submitLazy(succeeding));
            assertSame(cancellation, pool.submitLazy(cancelled));

            assertThrows(TimeoutException.class, () -> failure.get(0, TimeUnit.SECONDS));
            assertEquals(Future.State.RUNNING, failure.state());
            assertThrows(IllegalStateException.class, failure::resultNow);
            assertThrows(IllegalStateException.class, failure::exceptionNow);

            assertTrue(cancellation.cancel(false));
            assertEquals(Future.State.CANCELLED, cancellation.state());
            assertThrows(CancellationException.class, () -> cancellation.get(5, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, cancellation::resultNow);
            assertThrows(IllegalStateException.class, cancellation::exceptionNow);

            release.countDown();
            gate.get(5, TimeUnit.SECONDS);
            var thrown = assertThrows(ExecutionException.class, () -> failure.get(5, TimeUnit.SECONDS));
            assertSame(cause, thrown.getCause());
            assertEquals(Future.State.FAILED, failure.state());
            assertSame(cause, failure.exceptionNow());
            assertThrows(IllegalStateException.class, failure::resultNow);

            assertNull(success.get(5, TimeUnit.SECONDS));
            assertEquals(Future.State.SUCCESS, success.state());
            assertNull(success.resultNow());
            assertThrows(IllegalStateException.class, success::exceptionNow);

            pool.shutdown();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
            assertFalse(ran.get());
            // Future completion can precede Task.run's finally. Wait for termination above.
            assertAll(() -> assertNull(originalOf(success)),
                    () -> assertNull(originalOf(failure)),
                    () -> assertNull(originalOf(cancellation)));
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void shutdownNowDetachesOriginalsEvenForAlreadyCancelledFutures() throws Exception {
        var pool = new DeduplicatingThreadPool(1, 3);
        var release = new CountDownLatch(1);
        try {
            blockWorker(pool, release);
            Runnable first = () -> fail("pending task ran");
            Runnable second = () -> fail("cancelled task ran");
            var pending = pool.submit(first);
            var cancelled = pool.submitLazy(second);
            assertTrue(cancelled.cancel(false));
            assertSame(first, originalOf(pending));
            assertSame(second, originalOf(cancelled));

            var drained = pool.shutdownNow();
            assertEquals(2, drained.size());
            assertSame(first, drained.getFirst());
            assertSame(second, drained.getLast());
            assertTrue(pending.isCancelled());
            assertAll(() -> assertNull(originalOf(pending)),
                    () -> assertNull(originalOf(cancelled)));
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static Future<Void> blockWorker(
            DeduplicatingThreadPool pool, CountDownLatch release) throws InterruptedException {
        var started = new CountDownLatch(1);
        var gate = pool.submit(() -> {
            try {
                started.countDown();
                release.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        return gate;
    }

    static Object originalOf(Future<Void> future) throws ReflectiveOperationException {
        var taskField = future.getClass().getDeclaredField("task");
        taskField.setAccessible(true);
        var task = taskField.get(future);
        var original = task.getClass().getDeclaredField("original");
        original.setAccessible(true);
        return original.get(task);
    }
}
