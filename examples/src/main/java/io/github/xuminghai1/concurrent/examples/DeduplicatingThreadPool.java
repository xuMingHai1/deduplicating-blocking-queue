package io.github.xuminghai1.concurrent.examples;

import io.github.xuminghai1.concurrent.DeduplicatingBlockingQueue;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Java 21 fixed virtual-worker adapter for DeduplicatingBlockingQueue.
 * Equal queued Runnables share the exact same Future. Dequeue releases the key.
 * FIFO is dequeue order, not concurrent task start/completion order.
 * A cancelled queued Future remains canonical until dequeued.
 * Virtual workers are daemon threads: await completion before exiting the JVM.
 */
public final class DeduplicatingThreadPool implements AutoCloseable {
    private final DeduplicatingBlockingQueue<Runnable> queue;
    private final ThreadPoolExecutor workers;

    public DeduplicatingThreadPool(int threads, int capacity) {
        if (threads <= 0) {
            throw new IllegalArgumentException("threads must be positive");
        }
        queue = new DeduplicatingBlockingQueue<>(capacity, task -> ((Task) task).original);
        workers = new ThreadPoolExecutor(
                threads, threads, 0L, TimeUnit.MILLISECONDS, queue,
                Thread.ofVirtual().name("dedup-worker-", 0).factory(),
                new ThreadPoolExecutor.AbortPolicy());
        try {
            // Queue-only admission requires prestarted, non-expiring workers.
            // Keep the executor private so external changes cannot break this.
            if (workers.prestartAllCoreThreads() != threads) {
                throw new IllegalStateException("Could not start all workers");
            }
        } catch (RuntimeException | Error failure) {
            queue.closeForInsertions();
            workers.shutdownNow();
            throw failure;
        }
    }

    /** Returns an existing queued Future, or accepts a new task; rejects if full/closed. */
    public Future<Void> submit(Runnable original) {
        Objects.requireNonNull(original, "original");
        // Match ExecutorService's allocation outside queue admission. Keeping
        // allocation outside the producer lock improves distinct-task throughput.
        // A duplicate discards this fresh wrapper and returns the queued Future.
        Task task = (Task) queue.offerOrGet(new Task(original));
        if (task == null) {
            throw new RejectedExecutionException("Queue is full");
        }
        return task;
    }

    /** Alternative for duplicate-heavy traffic: allocate only after a key miss. */
    public Future<Void> submitLazy(Runnable original) {
        Objects.requireNonNull(original, "original");
        Task task = (Task) queue.offerOrGet(original, Task::new);
        if (task == null) {
            throw new RejectedExecutionException("Queue is full");
        }
        return task;
    }

    public void shutdown() {
        queue.closeForInsertions();
        workers.shutdown();
    }

    /** Interrupts workers, cancels queued Futures, returns their original tasks. */
    public List<Runnable> shutdownNow() {
        queue.closeForInsertions();
        List<Runnable> pending = workers.shutdownNow();
        List<Runnable> originals = new ArrayList<>(pending.size());
        for (Runnable item : pending) {
            Task task = (Task) item;
            originals.add(task.original);
            task.original = null;
            task.cancel(false);
        }
        return originals;
    }

    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        return workers.awaitTermination(timeout, unit);
    }

    public boolean isShutdown() { return queue.isClosedForInsertions(); }
    public boolean isTerminated() { return workers.isTerminated(); }
    public int queuedTaskCount() { return queue.size(); }

    /** Starts orderly shutdown; does not wait. Use awaitTermination when needed. */
    @Override public void close() { shutdown(); }

    private static final class Task extends FutureTask<Void> {
        private Runnable original;

        private Task(Runnable original) {
            super(original, null);
            this.original = original;
        }

        @Override
        public void run() {
            try {
                super.run();
            } finally {
                original = null;
            }
        }
    }
}
