package io.github.xuminghai1.concurrent.examples;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Behavioral and concurrency tests; this is not a benchmark. */
public final class DeduplicatingThreadPoolTest {
    private static final int TIMEOUT_SECONDS = 20;


    @Test
    void collidingKeys() throws Exception {
        DeduplicatingThreadPool pool = new DeduplicatingThreadPool(1, 64);
        try {
            for (int round = 0; round < 3; round++) {
                Gate gate = new Gate();
                try {
                    pool.submit(gate);
                    await(gate.started);
                    List<Integer> order = new ArrayList<>();
                    List<Future<Void>> futures = new ArrayList<>();
                    for (int i = 0; i < 64; i++) {
                        int key = i;
                        futures.add(pool.submit(new CollidingTask(key, () -> order.add(key))));
                    }
                    for (int i = 63; i >= 0; i--) {
                        check(futures.get(i) == pool.submit(new CollidingTask(i, () -> {})),
                                "hash collision broke Future identity");
                    }
                    gate.release.countDown();
                    for (Future<Void> future : futures) {
                        get(future);
                    }
                    check(order.size() == 64, "collision lost work");
                    for (int i = 0; i < 64; i++) {
                        check(order.get(i) == i, "collision changed FIFO order");
                    }
                } finally {
                    gate.release.countDown();
                }
            }
        } finally {
            pool.shutdownNow();
            terminated(pool);
        }
    }

    private record CollidingTask(int key, Runnable body) implements Runnable {
        @Override public int hashCode() { return 1; }
        @Override public boolean equals(Object other) {
            return other instanceof CollidingTask task && key == task.key;
        }
        @Override public void run() { body.run(); }
    }

    @Test
    void virtualWorkers() throws Exception {
        DeduplicatingThreadPool pool = new DeduplicatingThreadPool(3, 4);
        CountDownLatch started = new CountDownLatch(3);
        CountDownLatch release = new CountDownLatch(1);
        List<Future<Void>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 3; i++) {
                futures.add(pool.submit(() -> {
                    check(Thread.currentThread().isVirtual(), "worker must be virtual");
                    started.countDown();
                    await(release);
                }));
            }
            await(started);
            Future<Void> next = pool.submit(() ->
                    check(Thread.currentThread().isVirtual(), "replacement work must stay virtual"));
            check(pool.queuedTaskCount() == 1 && !next.isDone(),
                    "fixed worker count must leave the fourth task queued");
            release.countDown();
            for (Future<Void> future : futures) {
                get(future);
            }
            get(next);
        } finally {
            release.countDown();
            pool.shutdownNow();
            terminated(pool);
        }
    }

    @Test
    void fifoDuplicateAndFullQueue() throws Exception {
        DeduplicatingThreadPool pool = new DeduplicatingThreadPool(1, 3);
        Gate gate = new Gate();
        try {
            pool.submit(gate);
            await(gate.started);
            List<Integer> order = new ArrayList<>();
            Future<Void> a = pool.submitLazy(new KeyedTask(1, () -> order.add(1)));
            pool.submit(new KeyedTask(2, () -> order.add(2)));
            pool.submit(new KeyedTask(3, () -> order.add(3)));
            Future<Void> duplicate = pool.submit(new KeyedTask(1,
                    () -> { throw new AssertionError("duplicate body executed"); }));
            check(a == duplicate, "duplicate must return the same Future, even when full");
            Runnable rejected = new KeyedTask(4, () -> order.add(4));
            expectRejected(() -> pool.submit(rejected));
            gate.release.countDown();
            get(a);
            // Wait for the queue to drain without using timing-based sleeps.
            pool.shutdown();
            terminated(pool);
            check(order.equals(List.of(1, 2, 3)), "FIFO was not preserved: " + order);
            expectRejected(() -> pool.submit(rejected));
        } finally {
            gate.release.countDown();
            pool.shutdownNow();
        }

        DeduplicatingThreadPool recoveryPool = new DeduplicatingThreadPool(1, 1);
        Gate secondGate = new Gate();
        try {
            recoveryPool.submit(secondGate);
            await(secondGate.started);
            CountDownLatch queuedStarted = new CountDownLatch(1);
            recoveryPool.submit(new KeyedTask(1, queuedStarted::countDown));
            KeyedTask rejected = new KeyedTask(2, () -> {});
            expectRejected(() -> recoveryPool.submit(rejected));
            secondGate.release.countDown();
            await(queuedStarted);
            get(recoveryPool.submit(rejected));
        } finally {
            secondGate.release.countDown();
            recoveryPool.shutdownNow();
        }
    }

    @Test
    void dequeuedTaskCanBeResubmitted() throws Exception {
        DeduplicatingThreadPool pool = new DeduplicatingThreadPool(1, 1);
        Gate gate = new Gate();
        try {
            Future<Void> running = pool.submit(new KeyedTask(7, gate));
            await(gate.started);
            AtomicInteger reruns = new AtomicInteger();
            Future<Void> queued = pool.submit(new KeyedTask(7, reruns::incrementAndGet));
            check(running != queued, "running task must no longer deduplicate");
            check(queued == pool.submit(new KeyedTask(7, () -> {})),
                    "second queued task must deduplicate");
            gate.release.countDown();
            get(running);
            get(queued);
            check(reruns.get() == 1, "queued successor must run exactly once");
        } finally {
            gate.release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentDuplicates() throws Exception {
        DeduplicatingThreadPool pool = new DeduplicatingThreadPool(1, 1);
        ExecutorService producers = Executors.newVirtualThreadPerTaskExecutor();
        Gate gate = new Gate();
        try {
            pool.submit(gate);
            await(gate.started);
            AtomicInteger executions = new AtomicInteger();
            CountDownLatch start = new CountDownLatch(1);
            List<Future<List<Future<Void>>>> submissions = new ArrayList<>();
            for (int p = 0; p < 8; p++) {
                submissions.add(producers.submit(() -> {
                    await(start);
                    List<Future<Void>> results = new ArrayList<>();
                    for (int i = 0; i < 2000; i++) {
                        KeyedTask task = new KeyedTask(42, executions::incrementAndGet);
                        results.add((i & 1) == 0 ? pool.submit(task) : pool.submitLazy(task));
                    }
                    return results;
                }));
            }
            start.countDown();
            HashSet<Future<Void>> unique = new HashSet<>();
            for (Future<List<Future<Void>>> submission : submissions) {
                unique.addAll(get(submission));
            }
            check(unique.size() == 1, "duplicate producers obtained different Futures");
            gate.release.countDown();
            get(unique.iterator().next());
            check(executions.get() == 1, "coalesced task executed multiple times");
        } finally {
            gate.release.countDown();
            producers.shutdownNow();
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentProducerConsumerStress() throws Exception {
        DeduplicatingThreadPool pool = new DeduplicatingThreadPool(4, 128);
        ExecutorService producers = Executors.newFixedThreadPool(8);
        try {
            AtomicInteger executions = new AtomicInteger();
            CountDownLatch start = new CountDownLatch(1);
            List<Future<List<Future<Void>>>> submissions = new ArrayList<>();
            for (int p = 0; p < 8; p++) {
                final int offset = p;
                submissions.add(producers.submit(() -> {
                    await(start);
                    List<Future<Void>> results = new ArrayList<>();
                    for (int i = 0; i < 10000; i++) {
                        results.add(pool.submit(new KeyedTask((i + offset) % 64,
                                executions::incrementAndGet)));
                    }
                    return results;
                }));
            }
            start.countDown();
            HashSet<Future<Void>> unique = new HashSet<>();
            for (Future<List<Future<Void>>> submission : submissions) {
                unique.addAll(get(submission));
            }
            pool.shutdown();
            terminated(pool);
            for (Future<Void> future : unique) {
                get(future);
            }
            check(executions.get() == unique.size(), "execution/Future count mismatch");
            check(pool.queuedTaskCount() == 0, "queue did not drain");
        } finally {
            producers.shutdownNow();
            pool.shutdownNow();
        }
    }

    @Test
    void cancellationAndFailures() throws Exception {
        DeduplicatingThreadPool pool = new DeduplicatingThreadPool(1, 2);
        Gate gate = new Gate();
        try {
            pool.submit(gate);
            await(gate.started);
            AtomicInteger cancelledExecutions = new AtomicInteger();
            Future<Void> cancelled = pool.submit(new KeyedTask(1,
                    cancelledExecutions::incrementAndGet));
            check(cancelled.cancel(false), "cancellation failed");
            check(cancelled == pool.submit(new KeyedTask(1, () -> {})),
                    "queued cancellation should be shared");
            Future<Void> failure = pool.submit(new KeyedTask(2,
                    () -> { throw new IllegalStateException("expected failure"); }));
            gate.release.countDown();
            try {
                get(failure);
                throw new AssertionError("failure must reach Future.get");
            } catch (ExecutionException expected) {
                check(expected.getCause() instanceof IllegalStateException,
                        "wrong failure cause");
            }
            get(pool.submit(new KeyedTask(2, () -> {})));
            pool.shutdown();
            terminated(pool);
            check(cancelledExecutions.get() == 0, "cancelled body executed");
        } finally {
            gate.release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void immediateShutdown() throws Exception {
        DeduplicatingThreadPool pool = new DeduplicatingThreadPool(1, 2);
        Gate gate = new Gate();
        try {
            Future<Void> running = pool.submit(gate);
            await(gate.started);
            KeyedTask first = new KeyedTask(1, () -> {});
            KeyedTask second = new KeyedTask(2, () -> {});
            Future<Void> a = pool.submit(first);
            Future<Void> b = pool.submit(second);
            List<Runnable> drained = pool.shutdownNow();
            check(drained.size() == 2 && drained.get(0) == first && drained.get(1) == second,
                    "shutdownNow must return original queued tasks in order");
            check(a.isCancelled() && b.isCancelled(), "drained Futures must be cancelled");
            await(gate.interrupted);
            get(running);
            terminated(pool);
            check(pool.isShutdown() && pool.isTerminated(), "wrong lifecycle state");
            expectRejected(() -> pool.submit(first));
        } finally {
            gate.release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void shutdownRace() throws Exception {
        DeduplicatingThreadPool pool = new DeduplicatingThreadPool(4, 128);
        ExecutorService producers = Executors.newFixedThreadPool(5);
        try {
            AtomicInteger executions = new AtomicInteger();
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch accepted = new CountDownLatch(1);
            List<Future<List<Future<Void>>>> submissions = new ArrayList<>();
            for (int p = 0; p < 4; p++) {
                submissions.add(producers.submit(() -> {
                    await(start);
                    List<Future<Void>> results = new ArrayList<>();
                    for (int i = 0; i < 3000; i++) {
                        try {
                            results.add(pool.submit(new KeyedTask(i % 64,
                                    executions::incrementAndGet)));
                            accepted.countDown();
                        } catch (RejectedExecutionException expected) {
                            check(pool.isShutdown(), "unexpected capacity rejection");
                        }
                    }
                    return results;
                }));
            }
            Future<?> closer = producers.submit(() -> {
                await(accepted);
                pool.shutdown();
            });
            start.countDown();
            HashSet<Future<Void>> unique = new HashSet<>();
            for (Future<List<Future<Void>>> submission : submissions) {
                unique.addAll(get(submission));
            }
            get(closer);
            terminated(pool);
            for (Future<Void> future : unique) {
                get(future);
            }
            check(executions.get() == unique.size(), "shutdown lost accepted work");
        } finally {
            producers.shutdownNow();
            pool.shutdownNow();
        }
    }

    private static final class KeyedTask implements Runnable {
        private final int key;
        private final Runnable body;

        private KeyedTask(int key, Runnable body) {
            this.key = key;
            this.body = body;
        }

        @Override public void run() { body.run(); }
        @Override public int hashCode() { return key; }
        @Override public boolean equals(Object other) {
            return other instanceof KeyedTask task && key == task.key;
        }
    }

    private static final class Gate implements Runnable {
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final CountDownLatch interrupted = new CountDownLatch(1);

        @Override
        public void run() {
            started.countDown();
            try {
                check(release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "gate timed out");
            } catch (InterruptedException expected) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
            }
        }
    }

    private static <T> T get(Future<T> future) throws Exception {
        return future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private static void await(CountDownLatch latch) {
        try {
            check(latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "latch timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("test interrupted", interrupted);
        }
    }

    private static void terminated(DeduplicatingThreadPool pool) throws Exception {
        check(pool.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                "pool did not terminate");
    }

    private static void expectRejected(Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected rejection");
        } catch (RejectedExecutionException expected) {
            // Expected: neither a Future nor a deduplication marker was created.
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
