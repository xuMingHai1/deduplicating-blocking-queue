package io.github.xuminghai1.concurrent.benchmarks;

import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.results.IterationResultMetaData;
import org.openjdk.jmh.results.IterationResult;
import org.openjdk.jmh.infra.BenchmarkParams;
import org.openjdk.jmh.infra.IterationParams;
import org.openjdk.jmh.runner.IterationType;
import org.openjdk.jmh.runner.WorkloadParams;
import org.openjdk.jmh.runner.options.TimeValue;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Deterministic metadata contract checks; not a benchmark or throughput measurement. */
public final class IterationCountsFixture {
    private IterationCountsFixture() { }

    public static void main(String[] args) throws Exception {
        // Three threads, seven measured 64-item invocations each, two extra each.
        equal("1344\t1728", IterationCountsProfiler.counters(
                new IterationResultMetaData(3L * 9 * 64, 3L * 7 * 64)));
        equal("9007199254740993\t9007199254740994", IterationCountsProfiler.counters(
                new IterationResultMetaData(9007199254740994L, 9007199254740993L)));
        equal("0\t0", IterationCountsProfiler.counters(new IterationResultMetaData(0, 0)));
        rejects(() -> IterationCountsProfiler.counters(null));
        rejects(() -> IterationCountsProfiler.counters(new IterationResultMetaData(1, 2)));
        rejects(() -> IterationCountsProfiler.counters(new IterationResultMetaData(0, -1)));
        IterationCountsProfiler.requireSupported("1.37", Mode.Throughput, 1);
        rejects(() -> IterationCountsProfiler.requireSupported("1.38", Mode.Throughput, 1));
        rejects(() -> IterationCountsProfiler.requireSupported("1.37", Mode.SingleShotTime, 1));
        rejects(() -> IterationCountsProfiler.requireSupported("1.37", Mode.Throughput, 2));
        Path directory = Files.createTempDirectory(Path.of(args[0]), "fixture-");
        var warmup = new IterationParams(IterationType.WARMUP, 1, TimeValue.seconds(1), 1);
        var measurement = new IterationParams(IterationType.MEASUREMENT, 1, TimeValue.seconds(1), 1);
        var benchmark = new BenchmarkParams("fixture", "fixture.generated", true, 3,
                new int[]{3}, List.of(), 1, 0, warmup, measurement, Mode.Throughput,
                new WorkloadParams(), TimeUnit.SECONDS, 64, "java", List.of(), "21",
                "fixture VM", "fixture version", "1.37", TimeValue.seconds(10));
        var profiler = new IterationCountsProfiler(directory.toString());
        profiler.afterIteration(benchmark, warmup, new IterationResult(benchmark, warmup,
                new IterationResultMetaData(192, 64)));
        profiler.afterIteration(benchmark, measurement, new IterationResult(benchmark, measurement,
                new IterationResultMetaData(1728, 1344)));
        try (var files = Files.list(directory)) {
            var outputs = files.toList();
            if (outputs.size() != 1) { throw new AssertionError(outputs); }
            var lines = Files.readAllLines(outputs.getFirst());
            equal("1\tWARMUP\tZml4dHVyZS1UaHJvdWdocHV0\t3\t64\t64\t192", lines.get(1));
            equal("2\tMEASUREMENT\tZml4dHVyZS1UaHJvdWdocHV0\t3\t64\t1344\t1728", lines.get(2));
            if (lines.size() != 3) { throw new AssertionError(lines); }
        }
        System.out.println("PASS: known batch arithmetic, exact long counters, invalid metadata/protocol");
        System.out.println("PASS: separate warmup/measurement rows and exact TSV file contents");
    }

    private static void equal(String expected, String actual) {
        if (!expected.equals(actual)) { throw new AssertionError(actual); }
    }

    private static void rejects(Runnable action) {
        try { action.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Expected rejection");
    }
}
