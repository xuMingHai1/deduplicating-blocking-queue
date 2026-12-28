package io.github.xuminghai1.concurrent.tools;

import static io.github.xuminghai1.concurrent.tools.Evidence.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/** Synthetic comparison oracle. Keep its matrix independent of the runner's protocol. */
final class ComparisonChecks {
    private static final String SMOKE = "smoke-not-performance-evidence";
    private static final String FULL = "interleaved-reference-measurement";
    private static final String DIAGNOSTIC = "diagnostic-not-acceptance-evidence";
    private static final String NOTICE = "Synthetic fixture. No JMH measurements.";
    private static final List<Integer> SCORES = List.of(100, 300, 200, 400, 800, 600, 500, 300);
    private final Path root;
    private final JsonArray checks = new JsonArray();

    private ComparisonChecks(Path root) { this.root = root; }

    private record Fork(JsonObject meta, JsonObject run, JsonObject result) {
        JsonArray args() { return array(result, "jvmArgs"); }
        JsonObject metric() { return result.getAsJsonObject("primaryMetric"); }
        JsonObject params() { return result.getAsJsonObject("params"); }
        JsonArray samples() { return array(metric(), "rawData").get(0).getAsJsonArray(); }
        JsonArray cells() { return array(meta, "cells"); }
        JsonObject first() { return cells().get(0).getAsJsonObject(); }
    }

    private static JsonObject inputs(Path dir, String name) throws IOException {
        Path files = Files.createDirectory(dir.resolve("artifacts"));
        var bindings = obj();
        for (String label : List.of("baseline", "candidate")) {
            String digest = hash(Files.writeString(files.resolve(label + ".jar"), NOTICE + label));
            var source = obj("exitCode", 0, "jar", obj("Hash", digest), "kind", NOTICE);
            String prefix = "source-binding-" + label + "-";
            if (name.startsWith(prefix)) {
                switch (name.substring(prefix.length())) {
                    case "jar-hash" -> source.getAsJsonObject("jar").addProperty("Hash", "0".repeat(64));
                    case "failed-exit" -> source.addProperty("exitCode", 1);
                    case "missing-exit" -> source.remove("exitCode");
                    case "failed-status" -> source.addProperty("status", "failed");
                    default -> throw new AssertionError(name);
                }
            }
            Path manifest = files.resolve(label + "-manifest.json");
            save(manifest, source);
            bindings.add(label, obj("sha256", digest, "manifestSha256", hash(manifest)));
        }
        return bindings;
    }

    private void test(String name, String study, boolean smoke, boolean accepted, boolean every, Consumer<Fork> change)
            throws IOException {
        Path dir = Files.createDirectory(root.resolve(name));
        boolean control = study.equals("Control"), drain = study.equals("Drain");
        var order = control
                ? List.of("baselineA", "candidate", "baselineB", "LBQ", "LBQ", "baselineB", "candidate", "baselineA")
                : List.of("baseline", "candidate", "LBQ", "LBQ", "candidate", "baseline");
        var cells = control ? List.of("Transfer-8-1") : drain ? List.of("drain-false", "drain-true")
                : List.of("Pool-1-1", "Pool-1-8", "Pool-8-1", "Pool-8-8", "Pool-32-1", "Pool-32-8",
                "Transfer-1-1", "Transfer-1-8", "Transfer-8-1", "Transfer-8-8", "Transfer-32-1", "Transfer-32-8");
        if (smoke || name.equals("missing-reference-cells") || name.equals("missing-drain-cell")) cells = cells.subList(0, 1);
        String kind = smoke ? SMOKE : control || drain ? DIAGNOSTIC : FULL;
        var inputs = inputs(dir, name);
        int count = cells.size() * order.size();
        var definitions = new JsonArray();
        var meta = obj("kind", kind, "study", study, "java", "synthetic-java", "status", "complete",
                "fixtureNotice", NOTICE, "inputs", inputs, "order", order, "cells", definitions,
                "expectedRuns", count, "completedRuns", count);
        for (String cell : cells) {
            String[] parts = cell.split("-");
            String method = drain ? "QueueCollisionDrainBenchmark.drain" : "Queue" + parts[0] + "Benchmark.producers" + parts[1];
            var parameters = drain ? List.of("-p", "collision=" + parts[1]) : control ? List.of("-p", "workers=1")
                    : List.of("-p", "workers=" + parts[2], "-p", "tokens=0");
            definitions.add(obj("name", cell, "filter", method + "$", "parameters", parameters));
        }
        int index = 0;
        JsonElement firstInterval = null;
        for (String cell : cells) {
            String[] parts = cell.split("-");
            String method = drain ? "QueueCollisionDrainBenchmark.drain" : "Queue" + parts[0] + "Benchmark.producers" + parts[1];
            for (int i = 0; i < order.size(); i++) {
                String label = order.get(i);
                Path sub = Files.createDirectory(dir.resolve(cell + "-" + i + "-" + label));
                var params = obj("implementation", label.equals("LBQ") ? "LBQ" : "DEDUP");
                if (drain) params.addProperty("collision", parts[1]);
                else params.addProperty("workers", parts[2]);
                if (parts[0].equals("Pool")) params.addProperty("tokens", "0");
                var result = obj("fixtureNotice", NOTICE, "jmhVersion", "1.37", "jvm", "synthetic-java",
                        "jdkVersion", "21.0.12", "vmName", "OpenJDK 64-Bit Server VM", "vmVersion", "21.0.12+8-LTS",
                        "jvmArgs", List.of("-Djava.io.tmpdir=" + sub.resolve("tmp"), "-Xms512m", "-Xmx512m"),
                        "benchmark", "io.github.xuminghai1.concurrent.benchmarks." + method,
                        "mode", "thrpt", "threads", drain ? 1 : Integer.parseInt(parts[1]), "forks", 1, "params", params,
                        "warmupIterations", smoke ? 0 : control ? 5 : 3, "warmupTime", "1 s", "warmupBatchSize", 1,
                        "measurementIterations", smoke ? 1 : 5, "measurementTime", smoke ? "100 ms" : control ? "2 s" : "1 s",
                        "measurementBatchSize", 1, "primaryMetric", obj("score", 100, "scoreUnit", "ops/s",
                                "scoreConfidence", List.of(90, 110), "rawData", List.of(Collections.nCopies(smoke ? 1 : 5, 100))));
                String artifact = label.equals("candidate") ? label : "baseline";
                var row = obj("kind", kind, "study", study, "status", "complete", "exitCode", 0, "cell", cell,
                        "label", label, "round", i, "jar", obj("Hash", inputs.getAsJsonObject(artifact).get("sha256")));
                var fork = new Fork(meta, row, result);
                if (index == 0 || every) change.accept(fork);
                if (index++ == 0) firstInterval = fork.metric().get("scoreConfidence");
                Path data = sub.resolve("results.json");
                save(data, JSON.toJsonTree(List.of(result)));
                // Bind the mutated data so a stale digest cannot mask a validation bug.
                row.add("outputs", JSON.toJsonTree(List.of(binding(data))));
                save(sub.resolve("manifest.json"), row);
            }
        }
        save(dir.resolve("comparison.json"), meta);
        Path out = root.resolve(name + ".summary.json");
        if (accepted) {
            Comparison.summarize(dir, out);
            var summary = read(out);
            var runtime = summary.getAsJsonObject("runtime");
            var first = array(summary, "cells").get(0).getAsJsonObject();
            var group = first.getAsJsonObject("stats").getAsJsonObject(order.getFirst());
            require(array(summary, "cells").size() == cells.size() && integer(summary, "completedRuns") == count
                    && study.equals(text(summary, "study")) && "not-assessed".equals(text(summary, "performanceAcceptance"))
                    && "21.0.12".equals(text(runtime, "jdkVersion"))
                    && array(runtime, "normalizedJvmArgs").contains(new JsonPrimitive("-Djava.io.tmpdir=<per-run>"))
                    && firstInterval.equals(array(group, "forks").get(0).getAsJsonObject().get("confidenceInterval")), name);
            if (name.equals("distinct-fork-aggregation")) verifyMeans(first);
            record(name, true, null);
        } else {
            try {
                Comparison.summarize(dir, out);
                throw new AssertionError("Accepted " + name);
            } catch (IllegalArgumentException | ArithmeticException expected) {
                require(!Files.exists(out), name);
                record(name, false, expected.getMessage());
            }
        }
    }

    private static void verifyMeans(JsonObject cell) {
        int i = 0;
        for (String key : List.of("baselineA", "candidate", "baselineB", "LBQ")) {
            var group = cell.getAsJsonObject("stats").getAsJsonObject(key);
            require(integer(group, "mean") == List.of(200, 400, 400, 600).get(i)
                    && array(group, "forkMeans").size() == 2 && array(group, "forks").size() == 2, key);
            for (int j = 0; j < 2; j++) {
                int round = j == 0 ? i : 7 - i;
                int score = SCORES.get(round);
                var fork = array(group, "forks").get(j).getAsJsonObject();
                require(integer(fork, "round") == round && integer(fork, "mean") == score
                        && number(array(group, "forkMeans").get(j)) == score
                        && JSON.toJsonTree(List.of(score - 50, score + 50)).equals(fork.get("confidenceInterval"))
                        && JSON.toJsonTree(List.of(score - 20, score - 10, score, score + 10, score + 20))
                        .equals(fork.get("iterationSamples")), "Lost fork evidence: " + round);
            }
            i++;
        }
        require(Math.abs(number(cell.get("candidateToBaselinePercent")) - 400.0 / 3) < 1e-10
                && Math.abs(number(cell.get("candidateToLbqPercent")) - 200.0 / 3) < 1e-10
                && number(cell.get("sameArtifactAToBPercent")) == 50, "Incorrect ratio of means");
    }

    private void record(String name, boolean accepted, String error) {
        checks.add(obj("name", name, "result", "PASS", "expected", accepted ? "accepted" : "rejected", "error", error));
    }

    private void bad(String name, Consumer<Fork> change) throws IOException {
        test(name, "Control", false, false, false, change);
    }

    private void reference(String name, Consumer<Fork> change) throws IOException {
        test(name, "Reference", false, false, false, change);
    }

    private void runtime() throws IOException {
        bad("mixed-jdk-patch", f -> f.result.addProperty("jdkVersion", "21.0.13"));
        bad("mixed-vm-build", f -> f.result.addProperty("vmVersion", "21.0.12+9-LTS"));
        bad("mixed-vm-name", f -> f.result.addProperty("vmName", "Another VM"));
        bad("mixed-gc-arguments", f -> f.args().add("-XX:+UseSerialGC"));
        test("overridden-heap-all-runs", "Control", false, false, true, f -> f.args().add("-Xmx1g"));
        test("non-java21-all-runs", "Control", false, false, true, f -> {
            f.result.addProperty("jdkVersion", "27.0.1");
            f.result.addProperty("vmVersion", "27.0.1+3");
        });
        bad("missing-jdk-version", f -> f.result.remove("jdkVersion"));
        bad("blank-vm-name", f -> f.result.addProperty("vmName", " "));
        bad("missing-vm-version", f -> f.result.remove("vmVersion"));
        bad("reordered-jvm-arguments", f -> Collections.swap(f.args().asList(), 0, 1));
        bad("case-sensitive-vm-name", f -> f.result.addProperty("vmName", "openjdk 64-bit server vm"));
        bad("duplicate-temp-property", f -> f.args().add("-Djava.io.tmpdir=elsewhere"));
        bad("empty-temp-property", f -> f.args().set(0, new JsonPrimitive("-Djava.io.tmpdir=")));
        bad("missing-temp-property", f -> f.args().remove(0));
        test("overridden-initial-heap-all-runs", "Control", false, false, true, f -> f.args().add("-Xms256m"));
        test("heap-alias-all-runs", "Control", false, false, true, f -> f.args().add("-XX:MaxHeapSize=1073741824"));
        test("distinct-temp-paths-valid", "Control", false, true, false, f -> {});
        test("shared-extra-jvm-options-valid", "Control", false, true, true, f -> {
            f.args().add("-XX:+UseG1GC");
            f.args().add("-Dfixture.case=Value");
        });
    }

    private void metrics() throws IOException {
        test("distinct-fork-aggregation", "Control", false, true, true, f -> {
            int n = SCORES.get((int) integer(f.run, "round"));
            f.metric().addProperty("score", n);
            f.metric().add("scoreConfidence", JSON.toJsonTree(List.of(n - 50, n + 50)));
            for (int i = 0; i < 5; i++) f.samples().set(i, new JsonPrimitive(n - 20 + 10 * i));
        });
        test("legacy-lowercase-study", "Control", false, true, true, f -> {
            f.meta.addProperty("study", "control");
            f.run.addProperty("study", "control");
        });
        test("zero-iteration-rounding-valid", "Control", false, true, false, f -> {
            f.samples().set(0, new JsonPrimitive(0));
            f.metric().addProperty("score", 80 * (1 + 1e-12));
            f.metric().add("scoreConfidence", JSON.toJsonTree(List.of(0, 160)));
        });
        for (Object value : new Object[]{null, "NaN", "Infinity", "100", true, -1}) {
            bad("invalid-iteration-" + (Boolean.TRUE.equals(value) ? "True" : value),
                    f -> f.samples().set(0, JSON.toJsonTree(value)));
        }
        for (Object value : new Object[]{null, "NaN", "Infinity", true, 0, -1}) {
            bad("invalid-score-" + (Boolean.TRUE.equals(value) ? "True" : value),
                    f -> f.metric().add("score", JSON.toJsonTree(value)));
        }
        bad("string-score", f -> f.metric().addProperty("score", "100"));
        bad("score-sample-mismatch", f -> f.metric().addProperty("score", 200));
        bad("missing-raw-data", f -> f.metric().remove("rawData"));
        int i = 0;
        for (Object value : new Object[]{null, 100, List.of(90), List.of(90, 100, 110), List.of("90", "110"),
                new Object[]{null, 110}, List.of(true, 110), List.of(110, 90), List.of(101, 110), List.of(90, 99), List.of("NaN", "NaN")}) {
            bad("invalid-confidence-" + i++, f -> f.metric().add("scoreConfidence", JSON.toJsonTree(value)));
        }
        bad("missing-confidence", f -> f.metric().remove("scoreConfidence"));
        interval("smoke-nan-confidence", true, true, "NaN", "NaN");
        interval("negative-confidence-bound", false, true, -10, 210);
        interval("zero-width-confidence", false, true, 100, 100);
        interval("smoke-mixed-nan-confidence", true, false, "NaN", 110);
    }

    private void interval(String name, boolean smoke, boolean valid, Object low, Object high) throws IOException {
        test(name, "Control", smoke, valid, false, f -> f.metric().add("scoreConfidence", JSON.toJsonTree(List.of(low, high))));
    }

    private void protocol() throws IOException {
        reference("missing-reference-cells", f -> {});
        test("missing-drain-cell", "Drain", false, false, false, f -> {});
        reference("duplicate-cell", f -> f.cells().set(1, f.first()));
        reference("reordered-cells", f -> Collections.swap(f.cells().asList(), 0, 1));
        reference("renamed-cell", f -> f.first().addProperty("name", "Pool-1-2"));
        reference("changed-filter", f -> f.first().addProperty("filter", ".*"));
        reference("changed-parameters", f -> array(f.first(), "parameters").set(3, new JsonPrimitive("tokens=1000")));
        reference("removed-parameter", f -> f.first().add("parameters", JSON.toJsonTree(List.of("-p", "workers=1"))));
        bad("reordered-labels", f -> Collections.swap(array(f.meta, "order").asList(), 0, 1));
        bad("missing-label-rounds", f -> {
            array(f.meta, "order").asList().removeIf(v -> v.getAsString().equals("candidate"));
            f.meta.addProperty("expectedRuns", 6);
            f.meta.addProperty("completedRuns", 6);
        });
        reference("unknown-study", f -> f.meta.addProperty("study", "Unspecified"));
        reference("unknown-kind", f -> f.meta.addProperty("kind", "custom-complete"));
        bad("wrong-kind-for-study", f -> f.meta.addProperty("kind", FULL));
        test("smoke-promoted-to-reference", "Reference", true, false, false, f -> f.meta.addProperty("kind", FULL));
        test("control-smoke-promoted-to-diagnostic", "Control", true, false, true, f -> {
            f.meta.addProperty("kind", DIAGNOSTIC);
            f.run.addProperty("kind", DIAGNOSTIC);
        });
        reference("reference-labeled-as-smoke", f -> f.meta.addProperty("kind", SMOKE));
        bad("run-kind-mismatch", f -> f.run.addProperty("kind", SMOKE));
        bad("run-study-mismatch", f -> f.run.addProperty("study", "Reference"));
        bad("wrong-benchmark-package", f -> f.result.addProperty("benchmark", "another.package.QueueTransferBenchmark.producers8"));
        bad("wrong-jmh-threads", f -> f.result.addProperty("threads", 1));
        bad("wrong-jmh-iterations", f -> f.result.addProperty("measurementIterations", 1));
        bad("wrong-jmh-warmup", f -> f.result.addProperty("warmupIterations", 3));
        for (String field : List.of("threads", "forks", "warmupIterations", "measurementIterations",
                "exitCode", "round", "expectedRuns", "completedRuns", "warmupBatchSize", "measurementBatchSize")) {
            boolean batch = field.endsWith("BatchSize");
            for (String fault : List.of("string", "boolean", "array", "null", "missing", "zero", "two", "fraction")) {
                if (!batch && (fault.equals("zero") || fault.equals("two"))) continue;
                bad((batch ? "batch-" : "numeric-") + field + "-" + fault, f -> {
                    var target = f.meta.has(field) ? f.meta : f.run.has(field) ? f.run : f.result;
                    long n = integer(target, field);
                    target.remove(field);
                    if (!fault.equals("missing")) target.add(field, JSON.toJsonTree(switch (fault) {
                        case "string" -> Long.toString(n);
                        case "boolean" -> n != 0;
                        case "array" -> List.of(n);
                        case "null" -> null;
                        case "zero" -> 0;
                        case "two" -> 2;
                        case "fraction" -> n + 0.25;
                        default -> throw new AssertionError(fault);
                    }));
                });
            }
        }
        bad("wrong-jmh-workers", f -> f.params().addProperty("workers", "8"));
        reference("wrong-jmh-tokens", f -> f.params().addProperty("tokens", "1000"));
        bad("extra-jmh-parameter", f -> f.params().addProperty("tokens", "0"));
        reference("missing-jmh-parameter", f -> f.params().remove("tokens"));
        test("wrong-jmh-collision", "Drain", false, false, false, f -> f.params().addProperty("collision", "true"));
        for (String label : List.of("baseline", "candidate")) {
            for (String fault : List.of("jar-hash", "failed-exit", "missing-exit", "failed-status")) {
                bad("source-binding-" + label + "-" + fault, f -> {});
            }
        }
    }

    static void run(Path root) throws Exception {
        var suite = new ComparisonChecks(root);
        Files.writeString(root.resolve("NOT-PERFORMANCE-EVIDENCE.txt"), NOTICE);
        suite.runtime();
        for (String study : List.of("Reference", "Control", "Drain")) {
            for (boolean smoke : List.of(false, true)) {
                suite.test("valid-" + study + (smoke ? "-smoke" : "-full"), study, smoke, true, false, f -> {});
            }
        }
        suite.metrics();
        suite.protocol();
        Path existing = Files.writeString(root.resolve("existing-output.json"), "preserve this existing output");
        String before = hash(existing);
        Validation.reject(() -> Comparison.summarize(root.resolve("valid-Control-full"), existing));
        require(hash(existing).equals(before), "Existing output changed");
        suite.record("existing-output-preserved", false, null);
        save(root.resolve("validation.json"), obj("kind", "synthetic-regression-not-performance-evidence",
                "summarizerSha256", hash(QueueTool.LOCATION), "checks", suite.checks));
    }
}
