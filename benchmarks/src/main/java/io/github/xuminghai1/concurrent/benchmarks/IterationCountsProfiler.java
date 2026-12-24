package io.github.xuminghai1.concurrent.benchmarks;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.infra.BenchmarkParams;
import org.openjdk.jmh.infra.IterationParams;
import org.openjdk.jmh.profile.InternalProfiler;
import org.openjdk.jmh.results.IterationResult;
import org.openjdk.jmh.results.IterationResultMetaData;
import org.openjdk.jmh.results.Result;

/** Opt-in diagnostic only: exact JMH counters, not timing or acceptance evidence. */
public final class IterationCountsProfiler implements InternalProfiler {
    private final Path directory;
    private Path output;
    private long iteration;

    public IterationCountsProfiler(String directory) {
        this.directory = Path.of(directory).toAbsolutePath();
        if (!Files.isDirectory(this.directory)) {
            throw new IllegalArgumentException("An existing output directory is required");
        }
    }

    @Override public String getDescription() {
        return "Diagnostic exact iteration counters (JMH 1.37, throughput, batchSize=1)";
    }

    @Override public void beforeIteration(BenchmarkParams benchmark, IterationParams params) {
        requireSupported(benchmark.getJmhVersion(), benchmark.getMode(), params.getBatchSize());
    }

    static void requireSupported(String version, Mode mode, int batchSize) {
        if (!"1.37".equals(version) || mode != Mode.Throughput || batchSize != 1) {
            throw new IllegalArgumentException("Requires JMH 1.37 Throughput with batchSize=1");
        }
    }

    static String counters(IterationResultMetaData metadata) {
        if (metadata == null || metadata.getMeasuredOps() < 0
                || metadata.getAllOps() < metadata.getMeasuredOps()) {
            throw new IllegalArgumentException("Missing or inconsistent JMH counters");
        }
        return metadata.getMeasuredOps() + "\t" + metadata.getAllOps();
    }

    @SuppressWarnings("rawtypes") // JMH 1.37 InternalProfiler signature uses raw Result.
    @Override public Collection<? extends Result> afterIteration(
            BenchmarkParams benchmark, IterationParams params, IterationResult result) {
        beforeIteration(benchmark, params);
        String counts = counters(result.getMetadata());
        try {
            if (output == null) {
                output = directory.resolve("counts-" + ProcessHandle.current().pid()
                        + "-" + UUID.randomUUID() + ".tsv");
                Files.writeString(output,
                        "iteration\ttype\tbenchmarkIdBase64\tthreads\topsPerInvocation\tmeasuredOps\tallOps\n",
                        StandardOpenOption.CREATE_NEW);
            }
            String id = Base64.getEncoder().encodeToString(
                    benchmark.id().getBytes(StandardCharsets.UTF_8));
            Files.writeString(output, (++iteration) + "\t" + params.getType() + "\t" + id
                    + "\t" + benchmark.getThreads() + "\t" + benchmark.getOpsPerInvocation()
                    + "\t" + counts + "\n", StandardOpenOption.APPEND);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        return List.of();
    }
}
