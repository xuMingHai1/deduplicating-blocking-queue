package io.github.xuminghai1.concurrent.tools;

import static io.github.xuminghai1.concurrent.tools.Evidence.*;
import static io.github.xuminghai1.concurrent.tools.QueueTool.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class MapStudy {
    private static final String CLASS = "io.github.xuminghai1.concurrent.MapQueueComparisonBenchmark";
    private static final String FULL = "DIAGNOSTIC-NOT-ACCEPTANCE";
    private final Benchmarks job;
    private final JsonArray runs = new JsonArray();
    private final JsonArray inputs = new JsonArray();
    private final Path comparison;
    private final Path runtime;
    private final int warmups;
    private final int iterations;

    private record Cell(String method, int producers, int workers) {
        List<String> order(int repeat) {
            var order = new ArrayList<>(List.of("LBQ", "ARRAY", "LHM", "CHM"));
            if (method.equals("duplicateHit")) order.remove("LBQ");
            return repeat == 0 ? order : order.reversed();
        }
    }

    private static List<Cell> cells(boolean smoke) {
        var cells = new ArrayList<Cell>();
        for (int p : List.of(1, 8, 32)) {
            for (int w : List.of(1, 8)) {
                if (!smoke || p == 32 && w == 8) cells.add(new Cell("transfer", p, w));
            }
        }
        cells.add(new Cell("roundTrip", 1, 0));
        cells.add(new Cell("duplicateHit", 1, 0));
        return cells;
    }

    MapStudy(Benchmarks job) {
        this.job = job;
        comparison = job.options.input("benchmarkjar");
        runtime = job.options.input("runtimejar");
        warmups = job.smoke ? 0 : 3;
        iterations = job.smoke ? 1 : 5;
        job.meta.addProperty("kind", job.smoke ? "SMOKE-NOT-PERFORMANCE" : FULL);
        job.meta.add("logicalProcessors", job.meta.get("processors"));
        job.meta.add("boundedRunnerSha256", job.meta.get("processRunnerSha256"));
        job.meta.addProperty("expectedRuns", job.smoke ? 11 : 62);
        job.meta.addProperty("repetitions", job.smoke ? 1 : 2);
        job.meta.addProperty("warmups", warmups);
        job.meta.addProperty("measurements", iterations);
        job.meta.addProperty("measurementTime", job.smoke ? "100ms" : "1s");
        job.meta.addProperty("completedRuns", 0);
        job.meta.add("cells", JSON.toJsonTree(cells(job.smoke)));
        job.meta.add("runs", runs);
        job.meta.add("inputs", inputs);
    }

    void freeze() throws IOException {
        Path dir = Files.createDirectory(job.root.resolve("artifacts"));
        freeze(comparison, dir.resolve("comparison.jar"));
        freeze(runtime, dir.resolve("runtime.jar"));
    }

    private void freeze(Path from, Path to) throws IOException {
        String digest = hash(from);
        Files.copy(from, to);
        require(hash(to).equals(digest), "Changed input");
        inputs.add(obj("source", from.toString(), "path", to.toString(), "sha256", digest));
    }

    private static String checkInputs(JsonArray inputs, Path root) throws IOException {
        require(inputs.size() == 2, "Expected two JARs");
        var jars = new ArrayList<String>();
        for (String name : List.of("comparison.jar", "runtime.jar")) {
            var binding = inputs.get(jars.size()).getAsJsonObject();
            Path file = root.resolve("artifacts").resolve(name);
            require(name.equals(leaf(text(binding, "path"))) && hash(file).equalsIgnoreCase(text(binding, "sha256")),
                    "Frozen JAR hash mismatch");
            jars.add(file.toString());
        }
        return String.join(File.pathSeparator, jars);
    }

    void run() throws Exception {
        for (Cell cell : cells(job.smoke)) {
            for (int repeat = 0; repeat < (job.smoke ? 1 : 2); repeat++) {
                for (String impl : cell.order(repeat)) runFork(cell, repeat, impl);
            }
        }
        require(runs.size() == integer(job.meta, "expectedRuns"), "Incomplete Map comparison");
        checkInputs(inputs, job.root);
    }

    private void runFork(Cell cell, int repeat, String impl) throws Exception {
        String cp = checkInputs(inputs, job.root);
        String name = String.format(Locale.ROOT, "%02d-%s-p%d-c%d-r%d-%s", runs.size(), cell.method,
                cell.producers, cell.workers, repeat, impl);
        Path dir = Files.createDirectory(job.root.resolve(name));
        Path counts = Files.createDirectory(dir.resolve("counts"));
        var args = new ArrayList<>(List.of("-Djava.io.tmpdir=" + dir.resolve("tmp"),
                "-Dmap.comparison.completed=" + dir.resolve("completed.json"), "-cp", cp,
                "org.openjdk.jmh.Main", "^" + CLASS + "." + cell.method + "$", "-p", "implementation=" + impl,
                "-t", "" + cell.producers, "-wi", "" + warmups, "-w", "1s", "-i", "" + iterations,
                "-r", text(job.meta, "measurementTime"), "-f", "1"));
        Benchmarks.outputs(args, dir);
        args.addAll(List.of("-prof", "gc", "-prof", PACKAGE + "IterationCountsProfiler:" + counts));
        if (cell.workers > 0) args.addAll(List.of("-p", "workers=" + cell.workers));
        var row = obj("name", name, "method", cell.method, "producers", cell.producers, "workers", cell.workers,
                "implementation", impl, "repeat", repeat, "arguments", args, "status", "running", "startedUtc", Instant.now().toString());
        runs.add(row);
        job.checkpoint();
        try {
            job.launch(dir, args, row);
            var checked = checkFork(dir, cell, impl, warmups, iterations);
            checked.entrySet().forEach(e -> row.add(e.getKey(), e.getValue()));
            row.addProperty("status", "complete");
            job.meta.addProperty("completedRuns", runs.size());
        } finally {
            if (!text(row, "status").equals("complete")) row.addProperty("status", "failed");
            row.addProperty("completedUtc", Instant.now().toString());
            row.add("outputs", inventory(dir, job.root, true));
            job.checkpoint();
        }
    }

    private static JsonObject checkFork(Path dir, Cell c, String impl, int warmups, int iterations) throws IOException {
        var results = results(dir);
        require(results.size() == 1, "Expected one result");
        var r = results.get(0).getAsJsonObject();
        var params = r.getAsJsonObject("params");
        require(text(r, "benchmark").equals(CLASS + "." + c.method) && text(params, "implementation").equals(impl)
                && integer(r, "threads") == c.producers && integer(r, "forks") == 1 && integer(r, "warmupIterations") == warmups
                && integer(r, "measurementIterations") == iterations && text(r, "mode").equals("thrpt")
                && (c.workers == 0 || text(params, "workers").equals("" + c.workers)), "Map workload mismatch");
        Comparison.runtime(r);
        double score = Comparison.checkSamples(r.getAsJsonObject("primaryMetric"), iterations);
        double alloc = number(r.getAsJsonObject("secondaryMetrics").getAsJsonObject("gc.alloc.rate.norm").get("score"));
        require(alloc >= 0, "Negative allocation");
        var done = read(dir.resolve("completed.json"));
        String id = CLASS + "." + c.method + "-Throughput-implementation-" + impl
                + (c.workers == 0 ? "" : "-workers-" + c.workers);
        var count = Counts.readSingle(dir.resolve("counts"), integer(done, "pid"), id, c.producers, warmups, iterations);
        require(text(done, "implementation").equals(impl) && text(done, "kind").equals(c.method)
                && integer(done, "completed") == count.all() && (c.method.equals("duplicateHit")
                || integer(done, "consumed") == count.all()), "Completed count mismatch");
        return obj("score", score, "allocatedBytesPerOp", alloc, "allCompleted", count.all(),
                "measurementCompleted", count.measured(), "jvmAvailableProcessors", integer(done, "availableProcessors"));
    }

    static void summarize(Path root) throws IOException {
        var path = root.resolve("comparison.json");
        var meta = read(path);
        var runs = meta.getAsJsonArray("runs");
        require(FULL.equals(text(meta, "kind")) && "complete".equals(text(meta, "status"))
                && integer(meta, "completedRuns") == 62 && runs.size() == 62, "A complete 62-fork diagnostic is required");
        checkInputs(meta.getAsJsonArray("inputs"), root);
        var rows = new ArrayList<JsonObject>();
        int index = 0;
        String signature = null;
        for (var cell : cells(false)) {
            Map<String, JsonArray> groups = new LinkedHashMap<>();
            for (int repeat : List.of(0, 1)) {
                for (String impl : cell.order(repeat)) {
                    var run = runs.get(index++).getAsJsonObject();
                    require(text(run, "status").equals("complete") && text(run, "implementation").equals(impl)
                            && integer(run, "repeat") == repeat && text(run, "method").equals(cell.method)
                            && integer(run, "producers") == cell.producers && integer(run, "workers") == cell.workers,
                            "Unexpected Map fork order");
                    Path dir = inside(root, text(run, "name"));
                    var verified = new java.util.HashSet<Path>();
                    for (var entry : array(run, "outputs")) {
                        var file = entry.getAsJsonObject();
                        Path output = inside(root, text(file, "path"));
                        require(output.startsWith(dir) && verified.add(output)
                                && hash(output).equalsIgnoreCase(text(file, "sha256")), "Changed raw output");
                    }
                    require(verified.contains(dir.resolve("results.json")) && verified.contains(dir.resolve("completed.json"))
                            && verified.stream().anyMatch(file -> file.getParent().equals(dir.resolve("counts"))),
                            "Missing Map output binding");
                    var fork = checkFork(dir, cell, impl, 3, 5);
                    for (String field : fork.keySet()) require(fork.get(field).equals(run.get(field)), "Changed " + field);
                    var r = results(dir).get(0).getAsJsonObject();
                    String vm = String.join("|", text(r, "jdkVersion"), text(r, "vmName"), text(r, "vmVersion"),
                            "" + integer(run, "jvmAvailableProcessors"));
                    if (signature == null) signature = vm;
                    require(signature.equals(vm), "JVM identity mismatch");
                    groups.computeIfAbsent(impl, key -> new JsonArray()).add(fork);
                }
            }
            for (var pair : groups.entrySet()) {
                var first = pair.getValue().get(0).getAsJsonObject();
                var last = pair.getValue().get(1).getAsJsonObject();
                double a = number(first.get("score")), b = number(last.get("score"));
                double x = number(first.get("allocatedBytesPerOp")), y = number(last.get("allocatedBytesPerOp"));
                double mean = (a + b) / 2;
                rows.add(obj("method", cell.method, "producers", cell.producers, "workers", cell.workers,
                        "implementation", pair.getKey(), "meanOpsPerSecond", mean, "forkOpsPerSecond", List.of(a, b),
                        "minForkOpsPerSecond", Math.min(a, b), "maxForkOpsPerSecond", Math.max(a, b),
                        "forkSpreadPercent", Math.abs(a - b) / mean * 100, "allocatedBytesPerOperation", (x + y) / 2,
                        "forkAllocatedBytesPerOperation", List.of(x, y),
                        "measuredCompleted", Math.addExact(integer(first, "measurementCompleted"), integer(last, "measurementCompleted")),
                        "allCompleted", Math.addExact(integer(first, "allCompleted"), integer(last, "allCompleted")),
                        "relativeToArrayPercent", relative(mean, groups.get("ARRAY")), "relativeToLbqPercent", relative(mean, groups.get("LBQ"))));
            }
        }
        rows.sort(Comparator.comparing((JsonObject row) -> text(row, "method"))
                .thenComparingLong(row -> integer(row, "producers")).thenComparingLong(row -> integer(row, "workers"))
                .thenComparing(row -> text(row, "implementation")));
        Path output = root.resolve("summary.json");
        save(output, obj("kind", FULL, "performanceAcceptance", "not-assessed", "runtime", signature,
                "elapsedSeconds", meta.get("elapsedSeconds"), "completedForks", index, "comparisonManifestSha256", hash(path),
                "note", "Two independent JVMs. Duplicate hits are lookups. Totals include warmup and warmdown.", "rows", rows));
        System.out.println("Summary: " + output);
    }

    private static Double relative(double value, JsonArray pair) {
        if (pair == null) return null;
        return value * 200 / (number(pair.get(0).getAsJsonObject().get("score")) + number(pair.get(1).getAsJsonObject().get("score")));
    }
}
