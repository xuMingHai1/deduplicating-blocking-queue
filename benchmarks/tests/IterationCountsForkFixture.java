package io.github.xuminghai1.concurrent.benchmarks;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.IterationParams;
import org.openjdk.jmh.infra.ThreadParams;

/** Diagnostic oracle only. Never included in the production benchmark matrix. */
@State(Scope.Thread)
public class IterationCountsForkFixture {
    private long calls;
    private int iteration;

    @Setup(Level.Iteration)
    public void reset() { calls = 0; iteration++; }

    @Benchmark
    @OperationsPerInvocation(64)
    public long batch() { return ++calls; }

    @TearDown(Level.Iteration)
    public void record(IterationParams params, ThreadParams thread) throws Exception {
        Path output = Path.of(System.getProperty("counts.oracle"));
        Files.writeString(output.resolve("oracle-" + ProcessHandle.current().pid()
                + "-" + UUID.randomUUID() + ".tsv"),
                iteration + "\t" + params.getType() + "\t" + thread.getThreadIndex()
                + "\t" + calls + "\n");
    }
}
