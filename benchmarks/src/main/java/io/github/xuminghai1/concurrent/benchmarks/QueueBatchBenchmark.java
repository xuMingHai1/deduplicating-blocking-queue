package io.github.xuminghai1.concurrent.benchmarks;

import io.github.xuminghai1.concurrent.DeduplicatingBlockingQueue;

import java.util.List;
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

/** Diagnostic comparison of single-item and 64-item producer submissions. */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 2, jvmArgsAppend = {"-Xms512m", "-Xmx512m"})
public class QueueBatchBenchmark {
    private static final int BATCH = 64;

    private static final class Item {
        private final long key;
        private volatile CountDownLatch completion;
        private Item(long key) { this.key = key; }
        @Override public int hashCode() { return Long.hashCode(key); }
        @Override public boolean equals(Object other) {
            return other instanceof Item item && key == item.key;
        }
    }

    @State(Scope.Benchmark)
    public static class QueueState {
        @Param({"DEDUP_SINGLE", "DEDUP_BATCH", "LBQ_SINGLE", "LBQ_BATCH"})
        public String implementation;
        private BlockingQueue<Item> queue;
        private Thread[] consumers;
        private volatile boolean stopping;
        private final AtomicReference<Throwable> failure = new AtomicReference<>();

        @Setup(Level.Trial)
        public void setup() {
            queue = implementation.startsWith("DEDUP")
                    ? new DeduplicatingBlockingQueue<>(4096) : new LinkedBlockingQueue<>(4096);
            consumers = new Thread[1];
            consumers[0] = Thread.ofVirtual().name("batch-consumer").start(() -> {
                try {
                    while (!stopping) {
                        queue.take().completion.countDown();
                    }
                } catch (InterruptedException interrupted) {
                    if (!stopping) failure.compareAndSet(null, interrupted);
                } catch (Throwable unexpected) {
                    failure.compareAndSet(null, unexpected);
                }
            });
        }

        @TearDown(Level.Trial)
        public void teardown() throws InterruptedException {
            stopping = true;
            consumers[0].interrupt();
            consumers[0].join(10000L);
            if (consumers[0].isAlive()) throw new IllegalStateException("consumer did not stop");
            if (failure.get() != null) throw new AssertionError("consumer failure", failure.get());
            if (!queue.isEmpty()) throw new AssertionError("unconsumed benchmark elements");
        }
    }

    @State(Scope.Thread)
    public static class ProducerState {
        private final Item[] items = new Item[BATCH];
        private List<Item> batch;
        private long sequence;

        @Setup(Level.Trial)
        public void setup(ThreadParams params) {
            sequence = (long) params.getThreadIndex() << 48;
            for (int i = 0; i < BATCH; i++) items[i] = new Item(sequence | i);
            batch = List.of(items);
        }
    }

    private static void transfer(QueueState state, ProducerState producer)
            throws InterruptedException {
        CountDownLatch completion = new CountDownLatch(BATCH);
        for (Item item : producer.items) item.completion = completion;
        if (state.implementation.endsWith("BATCH")) {
            int inserted = state.queue instanceof DeduplicatingBlockingQueue<?> dedup
                    ? offerDeduplicatingBatch(dedup, producer.batch)
                    : state.queue.addAll(producer.batch) ? BATCH : -1;
            if (inserted != BATCH) throw new AssertionError("batch admission was incomplete");
        } else {
            for (Item item : producer.items) state.queue.put(item);
        }
        if (!completion.await(10, TimeUnit.SECONDS)) {
            throw new AssertionError("transfer timed out", state.failure.get());
        }
    }

    @SuppressWarnings("unchecked")
    private static int offerDeduplicatingBatch(DeduplicatingBlockingQueue<?> queue, List<Item> items) {
        return ((DeduplicatingBlockingQueue<Item>) queue).offerAll(items);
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
