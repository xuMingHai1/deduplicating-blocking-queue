package io.github.xuminghai1.concurrent.tools;

import static io.github.xuminghai1.concurrent.tools.Evidence.*;
import static io.github.xuminghai1.concurrent.tools.QueueTool.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

final class Comparison {
    record Cell(String name, String filter, List<String> parameters) {}
    record Protocol(String study, String kind, List<String> order, List<Cell> cells,
                    int warmups, int iterations, String time) {
        int count() { return cells.size() * order.size(); }
    }

    static Protocol protocol(String input, boolean smoke) {
        String study = List.of("Control", "Reference", "Drain").stream().filter(input::equalsIgnoreCase)
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown study"));
        var cells = new ArrayList<Cell>();
        boolean control = study.equals("Control");
        var order = control
                ? List.of("baselineA", "candidate", "baselineB", "LBQ", "LBQ", "baselineB", "candidate", "baselineA")
                : List.of("baseline", "candidate", "LBQ", "LBQ", "candidate", "baseline");
        if (control) {
            cells.add(new Cell("Transfer-8-1", "QueueTransferBenchmark.producers8$", List.of("-p", "workers=1")));
        } else if (study.equals("Drain")) {
            for (boolean collision : List.of(false, true)) {
                cells.add(new Cell("drain-" + collision, "QueueCollisionDrainBenchmark.drain$",
                        List.of("-p", "collision=" + collision)));
            }
        } else {
            for (String suite : List.of("Pool", "Transfer")) {
                for (int p : List.of(1, 8, 32)) {
                    for (int w : List.of(1, 8)) {
                        cells.add(new Cell(suite + "-" + p + "-" + w, "Queue" + suite + "Benchmark.producers" + p + "$",
                                List.of("-p", "workers=" + w, "-p", "tokens=0")));
                    }
                }
            }
        }
        String kind = study.equals("Reference") ? "interleaved-reference-measurement" : "diagnostic-not-acceptance-evidence";
        return new Protocol(study, smoke ? SMOKE : kind, order, smoke ? List.of(cells.getFirst()) : cells,
                smoke ? 0 : control ? 5 : 3, smoke ? 1 : 5, smoke ? "100 ms" : control ? "2 s" : "1 s");
    }

    private final Benchmarks job;
    private final Protocol spec;
    private final JsonObject inputs = new JsonObject();

    Comparison(Benchmarks job) throws IOException {
        this.job = job;
        spec = protocol(job.options.get("study", "Reference"), job.smoke);
        for (String label : List.of("baseline", "candidate")) {
            Path jar = job.options.input(label + "jar");
            Path manifest = job.options.input(label + "manifest");
            String digest = hash(jar);
            checkBinding(manifest, digest);
            inputs.add(label, obj("jar", jar.toString(), "manifest", manifest.toString(), "sha256", digest,
                    "manifestSha256", hash(manifest)));
        }
        job.meta.add("inputs", inputs);
        job.meta.addProperty("study", spec.study);
        job.meta.addProperty("kind", spec.kind);
        job.meta.addProperty("completedRuns", 0);
        job.meta.addProperty("expectedRuns", spec.count());
        job.meta.add("cells", JSON.toJsonTree(spec.cells));
        job.meta.add("order", JSON.toJsonTree(spec.order));
    }

    private static void checkBinding(Path path, String digest) throws IOException {
        var binding = read(path);
        require(integer(binding, "exitCode") == 0 && digest.equalsIgnoreCase(text(binding.getAsJsonObject("jar"), "Hash"))
                && (!binding.has("status") || text(binding, "status").equals("complete")), "Invalid successful run binding");
    }

    void freeze() throws IOException {
        Path dir = Files.createDirectory(job.root.resolve("artifacts"));
        for (String label : inputs.keySet()) {
            var i = inputs.getAsJsonObject(label);
            Path jar = Files.copy(Path.of(text(i, "jar")), dir.resolve(label + ".jar"));
            Path source = Files.copy(Path.of(text(i, "manifest")), dir.resolve(label + "-manifest.json"));
            require(hash(jar).equals(text(i, "sha256")) && hash(source).equals(text(i, "manifestSha256")), "Input changed");
            checkBinding(source, hash(jar));
            i.addProperty("snapshot", jar.toString());
            i.addProperty("manifestSnapshot", source.toString());
        }
    }

    private static String artifact(String label) { return label.equals("candidate") ? "candidate" : "baseline"; }
    private static String impl(String label) { return label.equals("LBQ") ? "LBQ" : "DEDUP"; }

    void run() throws Exception {
        int completed = 0;
        for (Cell cell : spec.cells) {
            for (int round = 0; round < spec.order.size(); round++) {
                String label = spec.order.get(round);
                var input = inputs.getAsJsonObject(artifact(label));
                Path jar = Path.of(text(input, "snapshot"));
                require(hash(jar).equals(text(input, "sha256")), "Snapshot JAR changed");
                Path dir = Files.createDirectory(job.root.resolve(cell.name + "-" + round + "-" + label));
                var args = new ArrayList<>(List.of("-Djava.io.tmpdir=" + dir.resolve("tmp"), "-jar", jar.toString(), cell.filter));
                args.addAll(cell.parameters);
                args.addAll(List.of("-p", "implementation=" + impl(label), "-wi", "" + spec.warmups, "-w", "1s",
                        "-i", "" + spec.iterations, "-r", spec.time.replace(" ", ""), "-f", "1"));
                Benchmarks.outputs(args, dir);
                if (!spec.study.equals("Drain")) args.addAll(List.of("-prof", "gc"));
                var row = obj("kind", spec.kind, "study", spec.study, "cell", cell.name, "label", label,
                        "round", round, "startedUtc", Instant.now().toString(), "arguments", args,
                        "jar", binding(jar), "exitCode", null, "status", "running");
                Path path = dir.resolve("manifest.json");
                save(path, row);
                boolean done = false;
                try {
                    job.launch(dir, args, row);
                    var results = results(dir);
                    require(results.size() == 1 && impl(label).equals(text(results.get(0).getAsJsonObject()
                            .getAsJsonObject("params"), "implementation")), "Unexpected JMH result");
                    require(hash(jar).equals(text(input, "sha256")), "Snapshot JAR changed during run");
                    done = true;
                    job.meta.addProperty("completedRuns", ++completed);
                } finally {
                    row.addProperty("status", done ? "complete" : "failed");
                    row.addProperty("completedUtc", Instant.now().toString());
                    row.add("outputs", inventory(dir, null, false));
                    Files.writeString(path, JSON.toJson(row));
                    job.checkpoint();
                }
            }
        }
    }

    static void summarize(Path root, Path output) throws IOException {
        require(!Files.exists(output), "Summary already exists");
        Path path = root.resolve("comparison.json");
        var meta = read(path);
        var p = protocol(text(meta, "study"), SMOKE.equals(text(meta, "kind")));
        require(p.kind.equals(text(meta, "kind")) && JSON.toJsonTree(p.order).equals(meta.get("order"))
                && JSON.toJsonTree(p.cells).equals(meta.get("cells")), "Comparison protocol mismatch");
        require("complete".equals(text(meta, "status")) && integer(meta, "expectedRuns") == p.count()
                && integer(meta, "completedRuns") == p.count(), "Comparison is incomplete or failed");
        var inputs = meta.getAsJsonObject("inputs");
        for (String label : List.of("baseline", "candidate")) {
            var i = inputs.getAsJsonObject(label);
            Path manifest = root.resolve("artifacts/" + label + "-manifest.json");
            String digest = hash(root.resolve("artifacts/" + label + ".jar"));
            require(digest.equalsIgnoreCase(text(i, "sha256")) && hash(manifest).equalsIgnoreCase(text(i, "manifestSha256")),
                    "Artifact or manifest digest mismatch");
            checkBinding(manifest, digest);
        }
        JsonObject runtime = null;
        var summaries = new JsonArray();
        for (Cell cell : p.cells) {
            var stats = new JsonObject();
            for (String label : new LinkedHashSet<>(p.order)) {
                stats.add(label, obj("forkMeans", new JsonArray(), "forks", new JsonArray()));
            }
            for (int i = 0; i < p.order.size(); i++) {
                String label = p.order.get(i);
                Path dir = root.resolve(cell.name + "-" + i + "-" + label);
                var row = read(dir.resolve("manifest.json"));
                require(text(row, "status").equals("complete") && integer(row, "exitCode") == 0
                        && text(row, "cell").equals(cell.name) && text(row, "kind").equals(p.kind)
                        && text(row, "study").equalsIgnoreCase(p.study) && text(row, "label").equals(label)
                        && integer(row, "round") == i && text(row.getAsJsonObject("jar"), "Hash")
                        .equalsIgnoreCase(text(inputs.getAsJsonObject(artifact(label)), "sha256")), "Run identity mismatch");
                int digests = 0;
                for (var entry : row.getAsJsonArray("outputs")) {
                    var file = entry.getAsJsonObject();
                    String name = leaf(text(file, "Path"));
                    if (name.equals("results.json")) digests++;
                    require(hash(inside(dir, name)).equalsIgnoreCase(text(file, "Hash")), "Output digest mismatch");
                }
                require(digests == 1, "Missing or repeated results digest");
                var results = results(dir);
                require(results.size() == 1, "Expected exactly one result");
                var r = results.get(0).getAsJsonObject();
                var identity = runtime(r);
                if (runtime == null) runtime = identity;
                require(identity.equals(runtime) && text(meta, "java").equals(text(r, "jvm")), "JMH runtime differs");
                JsonObject fork = metric(p, cell, r, label, i);
                var group = stats.getAsJsonObject(label);
                group.getAsJsonArray("forks").add(fork);
                group.getAsJsonArray("forkMeans").add(fork.get("mean"));
            }
            summaries.add(aggregate(cell.name, stats));
        }
        String digest = hash(LOCATION);
        save(output, obj("kind", p.kind, "study", p.study, "completedRuns", p.count(), "performanceAcceptance", "not-assessed",
                "runtime", runtime, "comparisonSha256", hash(path), "summarizerSha256", digest, "protocolSha256", digest,
                "limitations", "Point estimates only. Fork intervals do not establish confidence bounds for ratios or machine stability.",
                "cells", summaries));
        System.out.println("Summary: " + output);
    }

    static JsonObject runtime(JsonObject r) {
        require(text(r, "jdkVersion").matches("21(?:\\.\\d+)*(?:[+-][^\\s]+)?"), "JMH runtime must be Java 21");
        var args = new JsonArray();
        int min = 0, max = 0, tmp = 0;
        for (var a : r.getAsJsonArray("jvmArgs")) {
            require(a.isJsonPrimitive() && a.getAsJsonPrimitive().isString() && !a.getAsString().isBlank(), "Bad JVM argument");
            String value = a.getAsString();
            if (value.startsWith("-Xms")) require(value.equals("-Xms512m") && ++min == 1, "Initial heap mismatch");
            if (value.startsWith("-Xmx")) require(value.equals("-Xmx512m") && ++max == 1, "Maximum heap mismatch");
            require(!value.matches("-XX:(InitialHeapSize|MinHeapSize|MaxHeapSize)=.*"), "Heap alias");
            // A bare -Dname also assigns the property, with an empty value.
            require(!value.equals("-Djava.io.tmpdir"), "Empty temporary directory");
            if (value.startsWith("-Djava.io.tmpdir=")) {
                require(!value.substring("-Djava.io.tmpdir=".length()).isBlank(), "Empty temporary directory");
                value = "-Djava.io.tmpdir=<per-run>";
                tmp++;
            }
            args.add(value);
        }
        require(min == 1 && max == 1 && tmp == 1, "Missing or duplicate JVM arguments");
        return obj("java", text(r, "jvm"), "jdkVersion", text(r, "jdkVersion"), "vmName", text(r, "vmName"),
                "vmVersion", text(r, "vmVersion"), "normalizedJvmArgs", args);
    }

    static JsonObject metric(Protocol p, Cell cell, JsonObject r, String label, int round) {
        String benchmark = PACKAGE + cell.filter.substring(0, cell.filter.length() - 1);
        var params = obj("implementation", impl(label));
        for (int i = 1; i < cell.parameters.size(); i += 2) {
            String[] pair = cell.parameters.get(i).split("=", 2);
            if (!pair[0].equals("tokens") || !benchmark.contains("QueueTransferBenchmark")) params.addProperty(pair[0], pair[1]);
        }
        int threads = p.study.equals("Drain") ? 1 : Integer.parseInt(cell.name.split("-")[1]);
        require(benchmark.equals(text(r, "benchmark")) && params.equals(r.get("params")), "JMH workload mismatch");
        checkExecution(r, threads, p.warmups, p.iterations, p.time);
        var metric = r.getAsJsonObject("primaryMetric");
        double score = checkSamples(metric, p.iterations);
        var ci = array(metric, "scoreConfidence");
        require(ci.size() == 2 && ((p.iterations == 1 && ci.equals(JSON.toJsonTree(List.of("NaN", "NaN"))))
                || (number(ci.get(0)) <= score && number(ci.get(1)) >= score)), "Invalid confidence interval");
        return obj("round", round, "mean", score, "confidenceInterval", ci, "iterationSamples", metric.getAsJsonArray("rawData").get(0));
    }

    static void checkExecution(JsonObject r, int threads, int warmups, int iterations, String time) {
        require(text(r, "mode").equals("thrpt") && text(r, "jmhVersion").equals("1.37")
                && integer(r, "forks") == 1 && integer(r, "threads") == threads
                && integer(r, "warmupIterations") == warmups && text(r, "warmupTime").equals("1 s")
                && integer(r, "measurementIterations") == iterations && text(r, "measurementTime").equals(time)
                && integer(r, "warmupBatchSize") == 1 && integer(r, "measurementBatchSize") == 1, "JMH execution mismatch");
    }

    static double checkSamples(JsonObject metric, int count) {
        double score = number(metric.get("score"));
        var raw = array(metric, "rawData");
        require(text(metric, "scoreUnit").equals("ops/s") && score > 0 && raw.size() == 1
                && raw.get(0).isJsonArray() && raw.get(0).getAsJsonArray().size() == count, "Incorrect throughput samples");
        double mean = 0;
        for (JsonElement sample : raw.get(0).getAsJsonArray()) {
            double value = number(sample);
            require(value >= 0, "Negative iteration");
            mean += value / count;
        }
        require(Math.abs(mean / score - 1) <= 1e-10, "Score differs from sample mean");
        return score;
    }

    static JsonObject aggregate(String name, JsonObject stats) {
        for (var entry : stats.entrySet()) {
            var group = entry.getValue().getAsJsonObject();
            var means = group.getAsJsonArray("forkMeans");
            require(means.size() == 2, "Each label requires two JVMs");
            group.addProperty("mean", number(means.get(0)) / 2 + number(means.get(1)) / 2);
        }
        double candidate = number(stats.getAsJsonObject("candidate").get("mean"));
        double lbq = number(stats.getAsJsonObject("LBQ").get("mean"));
        double baseline;
        Double ratio = null;
        if (stats.has("baselineA")) {
            double a = number(stats.getAsJsonObject("baselineA").get("mean"));
            double b = number(stats.getAsJsonObject("baselineB").get("mean"));
            baseline = a / 2 + b / 2;
            ratio = a / b * 100;
        } else baseline = number(stats.getAsJsonObject("baseline").get("mean"));
        return obj("cell", name, "candidateToBaselinePercent", candidate / baseline * 100,
                "candidateToLbqPercent", candidate / lbq * 100, "sameArtifactAToBPercent", ratio, "stats", stats);
    }
}
