package io.github.xuminghai1.concurrent.benchmarks;

import io.github.xuminghai1.concurrent.DeduplicatingBlockingQueue;
import io.github.xuminghai1.concurrent.examples.DeduplicatingThreadPool;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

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
import org.openjdk.jmh.infra.Blackhole;
import org.openjdk.jmh.infra.ThreadParams;

/**
 * Completed-task throughput, zero duplicates, fixed virtual worker count.
 * LBQ is the JDK's unmodified LinkedBlockingQueue, without deduplication.
 * Both sides submit Runnable tasks, create Futures, and await the entire batch.
 * Each producer has up to 64 tasks outstanding; capacity 4096 prevents overload
 * rejection for the largest case (32 producers x 64 tasks = 2048).
 * This measures the pool submission/queue/completion path, not queue-only ops.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 2, jvmArgsAppend = {"-Xms512m", "-Xmx512m"})
public class QueuePoolBenchmark {
    private static final int BATCH = 64;

    @State(Scope.Benchmark)
    public static class PoolState {
        @Param({"DEDUP", "LBQ"}) public String implementation;
        @Param({"1", "8"}) public int workers;
        @Param({"0", "1000"}) public int tokens;
        private DeduplicatingThreadPool dedup;
        private ThreadPoolExecutor lbq;

        @Setup(Level.Trial)
        public void setup() {
            if (implementation.equals("DEDUP")) {
                dedup = new DeduplicatingThreadPool(workers, 4096);
            } else {
                lbq = new ThreadPoolExecutor(workers, workers, 0L, TimeUnit.MILLISECONDS,
                        new LinkedBlockingQueue<>(4096),
                        Thread.ofVirtual().name("lbq-worker-", 0).factory(),
                        new ThreadPoolExecutor.AbortPolicy());
                if (lbq.prestartAllCoreThreads() != workers) {
                    throw new IllegalStateException("Cannot start LBQ workers");
                }
            }
        }

        private Future<?> submit(Work task) {
            return dedup != null ? dedup.submit(task) : lbq.submit(task);
        }

        @TearDown(Level.Trial)
        public void teardown() throws InterruptedException {
            if (dedup != null) {
                dedup.shutdown();
                if (!dedup.awaitTermination(30, TimeUnit.SECONDS)) {
                    dedup.shutdownNow();
                    throw new IllegalStateException("Dedup pool did not terminate");
                }
            } else {
                lbq.shutdown();
                if (!lbq.awaitTermination(30, TimeUnit.SECONDS)) {
                    lbq.shutdownNow();
                    throw new IllegalStateException("LBQ pool did not terminate");
                }
            }
        }
    }

    @State(Scope.Thread)
    public static class ProducerState {
        private final Future<?>[] pending = new Future<?>[BATCH];
        private long sequence;

        @Setup(Level.Trial)
        public void setup(ThreadParams params) {
            sequence = (long) params.getThreadIndex() << 48;
        }
    }

    private static final class Work implements Runnable {
        private final long key;
        private final int tokens;

        private Work(long key, int tokens) {
            this.key = key;
            this.tokens = tokens;
        }

        @Override public int hashCode() { return Long.hashCode(key); }
        @Override public boolean equals(Object other) {
            return other instanceof Work work && key == work.key;
        }
        @Override public void run() {
            if (tokens > 0) {
                Blackhole.consumeCPU(tokens);
            }
        }
    }

    private static void submitAndJoin(PoolState pool, ProducerState producer)
            throws ExecutionException, InterruptedException {
        for (int i = 0; i < BATCH; i++) {
            producer.pending[i] = pool.submit(new Work(producer.sequence++, pool.tokens));
        }
        for (int i = 0; i < BATCH; i++) {
            producer.pending[i].get();
            producer.pending[i] = null;
        }
    }

    @Benchmark @Threads(1) @OperationsPerInvocation(BATCH)
    public void producers1(PoolState pool, ProducerState producer)
            throws ExecutionException, InterruptedException {
        submitAndJoin(pool, producer);
    }

    @Benchmark @Threads(8) @OperationsPerInvocation(BATCH)
    public void producers8(PoolState pool, ProducerState producer)
            throws ExecutionException, InterruptedException {
        submitAndJoin(pool, producer);
    }

    @Benchmark @Threads(32) @OperationsPerInvocation(BATCH)
    public void producers32(PoolState pool, ProducerState producer)
            throws ExecutionException, InterruptedException {
        submitAndJoin(pool, producer);
    }
}
