package io.github.xuminghai1.concurrent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.BenchmarkParams;
import org.openjdk.jmh.infra.ThreadParams;

/** Diagnostic only; compile alongside the two test-only map queues, without editing them. */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 1, jvmArgsAppend = {"-Xms512m", "-Xmx512m"})
public class MapQueueComparisonBenchmark {
    private static final int BATCH = 64;

    public static final class Item {
        final long key;
        CountDownLatch completion;
        Item(long key) { this.key = key; }
        @Override public int hashCode() { return Long.hashCode(key); }
        @Override public boolean equals(Object other) {
            return other instanceof Item item && key == item.key;
        }
    }

    private static BlockingQueue<Item> create(String implementation) {
        return switch (implementation) {
            case "ARRAY" -> new DeduplicatingBlockingQueue<>(4096);
            case "LHM" -> new LinkedHashMapDeduplicatingBlockingQueue<>(4096);
            case "CHM" -> new ConcurrentHashMapDeduplicatingBlockingQueue<>(4096);
            case "LBQ" -> new LinkedBlockingQueue<>(4096);
            default -> throw new IllegalArgumentException(implementation);
        };
    }

    private static void record(String kind, String implementation, long completed, long consumed)
            throws Exception {
        String destination = System.getProperty("map.comparison.completed");
        if (destination == null) throw new IllegalStateException("Missing completed-count destination");
        Files.writeString(Path.of(destination), "{\"kind\":\"" + kind
                + "\",\"implementation\":\"" + implementation + "\",\"completed\":" + completed
                + ",\"consumed\":" + consumed + ",\"availableProcessors\":"
                + Runtime.getRuntime().availableProcessors() + ",\"pid\":"
                + ProcessHandle.current().pid() + "}\n", StandardOpenOption.CREATE_NEW);
    }

    @State(Scope.Benchmark)
    public static class TransferState {
        @Param({"ARRAY", "LHM", "CHM", "LBQ"}) public String implementation;
        @Param({"1", "8"}) public int workers;
        BlockingQueue<Item> queue;
        ProducerState[] producers;
        Thread[] consumers;
        long[] consumed;
        volatile boolean stopping;
        final AtomicReference<Throwable> failure = new AtomicReference<>();

        @Setup(Level.Trial)
        public void setup(BenchmarkParams params) {
            queue = create(implementation);
            producers = new ProducerState[params.getThreads()];
            consumers = new Thread[workers];
            consumed = new long[workers];
            for (int i = 0; i < workers; i++) {
                final int consumer = i;
                consumers[i] = Thread.ofVirtual().name("map-comparison-" + i).start(() -> {
                    long completed = 0;
                    try {
                        while (!stopping) {
                            Item item = queue.take();
                            completed++;
                            item.completion.countDown();
                        }
                    } catch (InterruptedException interrupted) {
                        if (!stopping) failure.compareAndSet(null, interrupted);
                    } catch (Throwable unexpected) {
                        failure.compareAndSet(null, unexpected);
                    } finally {
                        consumed[consumer] = completed;
                    }
                });
            }
        }

        @TearDown(Level.Trial)
        public void teardown() throws Exception {
            stopping = true;
            for (Thread thread : consumers) thread.interrupt();
            for (Thread thread : consumers) {
                thread.join(10_000);
                if (thread.isAlive()) throw new AssertionError("Consumer survived teardown");
            }
            if (failure.get() != null) throw new AssertionError("Consumer failed", failure.get());
            long completed = 0, taken = 0;
            for (ProducerState producer : producers) completed += producer.completed;
            for (long count : consumed) taken += count;
            if (!queue.isEmpty() || completed != taken) {
                throw new AssertionError("Transfer mismatch: completed=" + completed + ", taken=" + taken);
            }
            record("transfer", implementation, completed, taken);
        }
    }

    @State(Scope.Thread)
    public static class ProducerState {
        final Item[] items = new Item[BATCH];
        long completed;
        @Setup(Level.Trial)
        public void setup(ThreadParams thread, TransferState state) {
            for (int i = 0; i < BATCH; i++) {
                items[i] = new Item(((long) thread.getThreadIndex() << 48) | i);
            }
            state.producers[thread.getThreadIndex()] = this;
        }
    }

    @Benchmark
    @OperationsPerInvocation(BATCH)
    public void transfer(TransferState state, ProducerState producer) throws InterruptedException {
        CountDownLatch completion = new CountDownLatch(BATCH);
        for (Item item : producer.items) {
            item.completion = completion;
            state.queue.put(item);
        }
        if (!completion.await(10, TimeUnit.SECONDS)) {
            throw new AssertionError("Transfer timed out", state.failure.get());
        }
        producer.completed += BATCH;
    }

    @State(Scope.Thread)
    public static class SerialState {
        @Param({"ARRAY", "LHM", "CHM", "LBQ"}) public String implementation;
        BlockingQueue<Item> queue;
        final Item[] items = new Item[BATCH];
        long completed;
        @Setup(Level.Trial)
        public void setup() {
            queue = create(implementation);
            for (int i = 0; i < BATCH; i++) items[i] = new Item(i);
        }
        @TearDown(Level.Trial)
        public void teardown() throws Exception {
            if (!queue.isEmpty()) throw new AssertionError("Serial queue not empty");
            record("roundTrip", implementation, completed, completed);
        }
    }

    @Benchmark
    @Threads(1)
    @OperationsPerInvocation(BATCH)
    public void roundTrip(SerialState state) {
        for (Item item : state.items) {
            if (!state.queue.offer(item) || state.queue.poll() != item) {
                throw new AssertionError("Round trip lost original identity");
            }
        }
        state.completed += BATCH;
    }

    @State(Scope.Thread)
    public static class DuplicateState {
        @Param({"ARRAY", "LHM", "CHM"}) public String implementation;
        BlockingQueue<Item> queue;
        Function<Item, Item> canonical;
        final Item[] originals = new Item[BATCH];
        final Item[] probes = new Item[BATCH];
        long completed;
        @Setup(Level.Trial)
        public void setup() {
            switch (implementation) {
                case "ARRAY" -> {
                    var target = new DeduplicatingBlockingQueue<Item>(4096);
                    queue = target; canonical = target::offerOrGet;
                }
                case "LHM" -> {
                    var target = new LinkedHashMapDeduplicatingBlockingQueue<Item>(4096);
                    queue = target; canonical = target::offerOrGet;
                }
                case "CHM" -> {
                    var target = new ConcurrentHashMapDeduplicatingBlockingQueue<Item>(4096);
                    queue = target; canonical = target::offerOrGet;
                }
                default -> throw new IllegalArgumentException(implementation);
            }
            for (int i = 0; i < BATCH; i++) {
                originals[i] = new Item(i);
                probes[i] = new Item(i);
                if (!queue.offer(originals[i])) throw new AssertionError("Prefill failed");
            }
        }
        @TearDown(Level.Trial)
        public void teardown() throws Exception {
            for (Item original : originals) {
                if (queue.poll() != original) throw new AssertionError("Duplicate lookup changed FIFO/identity");
            }
            if (!queue.isEmpty()) throw new AssertionError("Duplicate lookup admitted new elements");
            record("duplicateHit", implementation, completed, 0);
        }
    }

    @Benchmark
    @Threads(1)
    @OperationsPerInvocation(BATCH)
    public void duplicateHit(DuplicateState state) {
        for (int i = 0; i < BATCH; i++) {
            if (state.canonical.apply(state.probes[i]) != state.originals[i]) {
                throw new AssertionError("Noncanonical duplicate result");
            }
        }
        state.completed += BATCH;
    }
}
