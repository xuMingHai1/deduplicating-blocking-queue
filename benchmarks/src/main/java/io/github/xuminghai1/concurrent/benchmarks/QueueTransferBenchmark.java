package io.github.xuminghai1.concurrent.benchmarks;

import io.github.xuminghai1.concurrent.DeduplicatingBlockingQueue;
import io.github.xuminghai1.concurrent.examples.DeduplicatingThreadPool;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.ThreadParams;

/**
 * Standalone queue transfer benchmark, without a thread-pool/Future adapter.
 * Reuses 64 distinct elements per producer; each batch waits for all 64 takes.
 * Keys are never reinserted before their previous dequeue, so duplicates are zero.
 * Counts completed transfers, not failed offers or empty polls. Consumers are
 * fixed virtual threads. A per-batch latch is the same on both sides.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 2, jvmArgsAppend = {"-Xms512m", "-Xmx512m"})
public class QueueTransferBenchmark {
    private static final int BATCH = 64;

    public static final class Item {
        private final long key;
        private CountDownLatch completion;
        private Item(long key) { this.key = key; }
        @Override public int hashCode() { return Long.hashCode(key); }
        @Override public boolean equals(Object other) {
            return other instanceof Item item && key == item.key;
        }
    }

    @State(Scope.Benchmark)
    public static class QueueState {
        @Param({"DEDUP", "LBQ"}) public String implementation;
        @Param({"1", "8"}) public int workers;
        private BlockingQueue<Item> queue;
        private Thread[] consumers;
        private volatile boolean stopping;
        private final AtomicReference<Throwable> failure = new AtomicReference<>();

        @Setup(Level.Trial)
        public void setup() {
            queue = implementation.equals("DEDUP")
                    ? new DeduplicatingBlockingQueue<>(4096) : new LinkedBlockingQueue<>(4096);
            consumers = new Thread[workers];
            for (int i = 0; i < workers; i++) {
                consumers[i] = Thread.ofVirtual().name("transfer-consumer-" + i).start(() -> {
                    try {
                        while (!stopping) {
                            queue.take().completion.countDown();
                        }
                    } catch (InterruptedException interrupted) {
                        if (!stopping) { failure.compareAndSet(null, interrupted); }
                    } catch (Throwable unexpected) {
                        failure.compareAndSet(null, unexpected);
                    }
                });
            }
        }

        @TearDown(Level.Trial)
        public void teardown() throws InterruptedException {
            stopping = true;
            for (Thread thread : consumers) { thread.interrupt(); }
            for (Thread thread : consumers) {
                thread.join(10000L);
                if (thread.isAlive()) { throw new IllegalStateException("consumer did not stop"); }
            }
            if (failure.get() != null) { throw new AssertionError("consumer failure", failure.get()); }
            if (!queue.isEmpty()) { throw new AssertionError("unconsumed benchmark elements"); }
        }
    }

    @State(Scope.Thread)
    public static class ProducerState {
        private final Item[] items = new Item[BATCH];
        @Setup(Level.Trial)
        public void setup(ThreadParams params) {
            for (int i = 0; i < BATCH; i++) {
                items[i] = new Item(((long) params.getThreadIndex() << 48) | i);
            }
        }
    }

    private static void transfer(QueueState state, ProducerState producer)
            throws InterruptedException {
        CountDownLatch completion = new CountDownLatch(BATCH);
        for (Item item : producer.items) {
            item.completion = completion;
            state.queue.put(item);
        }
        if (!completion.await(10, TimeUnit.SECONDS)) {
            throw new AssertionError("transfer timed out", state.failure.get());
        }
    }

    @Benchmark @Threads(1) @OperationsPerInvocation(BATCH)
    public void producers1(QueueState state, ProducerState producer) throws InterruptedException {
        transfer(state, producer);
    }
    @Benchmark @Threads(8) @OperationsPerInvocation(BATCH)
    public void producers8(QueueState state, ProducerState producer) throws InterruptedException {
        transfer(state, producer);
    }
    @Benchmark @Threads(32) @OperationsPerInvocation(BATCH)
    public void producers32(QueueState state, ProducerState producer) throws InterruptedException {
        transfer(state, producer);
    }
}
