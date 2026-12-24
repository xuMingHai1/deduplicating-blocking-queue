package diagnostic;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;

/** Isolated real-JMH failure fixture, never performance evidence. */
@State(Scope.Benchmark)
public class FailureQueueTransferBenchmark {
    @Param("0") public int tokens;
    @Param("1") public int workers;

    @Benchmark
    public void producers1() {
        throw new IllegalStateException("intentional-real-jmh-fork-failure");
    }
}
