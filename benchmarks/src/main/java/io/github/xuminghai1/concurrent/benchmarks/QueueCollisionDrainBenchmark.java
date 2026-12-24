package io.github.xuminghai1.concurrent.benchmarks;

import io.github.xuminghai1.concurrent.DeduplicatingBlockingQueue;
import java.util.ArrayList;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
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
import org.openjdk.jmh.annotations.Warmup;

/**
 * Diagnostic for draining a prefilled queue, including retired-index cleanup.
 * Filling/validation occur outside the timed invocation. This isolates drain cost;
 * it is not end-to-end throughput or part of the zero-duplicate reference gate.
 * Invocation fixture overhead and profiler accounting limit interpretation.
 */
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 2, jvmArgsAppend = {"-Xms512m", "-Xmx512m"})
public class QueueCollisionDrainBenchmark {
    private static final int BATCH = 256;

    public record Item(int id, boolean collision) {
        @Override public int hashCode() { return collision ? 0 : id; }
    }

    @State(Scope.Thread)
    public static class DrainState {
        @Param({"DEDUP", "LBQ"}) public String implementation;
        @Param({"false", "true"}) public boolean collision;
        private BlockingQueue<Item> queue;
        private final Item[] items = new Item[BATCH];
        private final ArrayList<Item> drained = new ArrayList<>(BATCH);

        @Setup(Level.Trial)
        public void initialize() {
            queue = implementation.equals("DEDUP")
                    ? new DeduplicatingBlockingQueue<>(BATCH) : new LinkedBlockingQueue<>(BATCH);
            for (int i = 0; i < BATCH; i++) { items[i] = new Item(i, collision); }
        }

        @Setup(Level.Invocation)
        public void fill() throws InterruptedException {
            drained.clear();
            for (Item item : items) { queue.put(item); }
        }

        @TearDown(Level.Invocation)
        public void validate() {
            if (!queue.isEmpty() || drained.size() != BATCH) {
                throw new AssertionError("incomplete drain");
            }
            for (int i = 0; i < BATCH; i++) {
                if (drained.get(i) != items[i]) { throw new AssertionError("FIFO/identity changed"); }
            }
        }
    }

    @Benchmark
    @OperationsPerInvocation(BATCH)
    public int drain(DrainState state) {
        return state.queue.drainTo(state.drained);
    }
}
