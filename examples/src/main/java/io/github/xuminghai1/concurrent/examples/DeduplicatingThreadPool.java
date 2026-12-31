package io.github.xuminghai1.concurrent.examples;

import io.github.xuminghai1.concurrent.DeduplicatingBlockingQueue;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
        return task.future;
    }

    /** Alternative for duplicate-heavy traffic: allocate only after a key miss. */
    public Future<Void> submitLazy(Runnable original) {
        Objects.requireNonNull(original, "original");
        Task task = (Task) queue.offerOrGet(original, Task::new);
        if (task == null) {
            throw new RejectedExecutionException("Queue is full");
        }
        return task.future;
    }

    public void shutdown() {
        queue.closeForInsertions();
        workers.shutdown();
    }

    /** Interrupts workers, cancels queued Futures, returns their original tasks. */
    public List<Runnable> shutdownNow() {
        queue.closeForInsertions();
        List<Runnable> pending = workers.shutdownNow();
        // Reuse the JDK's private drain result so a second large allocation
        // cannot fail after dequeue but before cancellation. Other executors
        // may return a list that does not support set.
        List<Runnable> originals = pending.getClass() == ArrayList.class
                ? pending : new ArrayList<>(pending);
        for (int i = 0; i < originals.size(); i++) {
            Task task = (Task) originals.get(i);
            originals.set(i, task.original);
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

    // Exposing Task itself would let a caller run it before dequeue and clear original.
    private static final class SharedFuture implements Future<Void> {
        private final Task task;

        private SharedFuture(Task task) {
            this.task = task;
        }

        @Override public boolean cancel(boolean interrupt) { return task.cancel(interrupt); }
        @Override public boolean isCancelled() { return task.isCancelled(); }
        @Override public boolean isDone() { return task.isDone(); }
        @Override public State state() { return task.state(); }
        @Override public Void resultNow() { return task.resultNow(); }
        @Override public Throwable exceptionNow() { return task.exceptionNow(); }

        @Override
        public Void get() throws InterruptedException, ExecutionException {
            return task.get();
        }

        @Override
        public Void get(long timeout, TimeUnit unit)
                throws InterruptedException, ExecutionException, TimeoutException {
            return task.get(timeout, unit);
        }
    }

    private static final class Task extends FutureTask<Void> {
        private final Future<Void> future = new SharedFuture(this);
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
