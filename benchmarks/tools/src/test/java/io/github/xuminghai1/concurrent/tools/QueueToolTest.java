package io.github.xuminghai1.concurrent.tools;

import static io.github.xuminghai1.concurrent.tools.Evidence.*;
import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QueueToolTest {
    @TempDir Path tmp;

    @Test
    void barePropertiesCannotOverrideRequiredForkPaths() {
        var fork = obj("jvm", "/jdk/bin/java", "jdkVersion", "21", "vmName", "VM", "vmVersion", "21",
                "jvmArgs", List.of("-Djava.io.tmpdir=/a/tmp", "-Dmap.comparison.completed=/a/completed.json",
                        "-Xms512m", "-Xmx512m", "-Dunrelated"));
        MapStudy.runtime(fork, "a");
        var args = fork.getAsJsonArray("jvmArgs");
        args.add("-Djava.io.tmpdir");
        assertThrows(IllegalArgumentException.class, () -> Comparison.runtime(fork));
        args.remove(args.size() - 1);
        args.add("-Dmap.comparison.completed");
        assertThrows(IllegalArgumentException.class, () -> MapStudy.runtime(fork, "a"));
    }

    @Test
    void mapManifestKeepsExactCompletionCounts() {
        var fork = obj("allCompleted", 9_007_199_254_740_992L, "measurementCompleted", 64, "score", 1.25);
        var run = JsonParser.parseString(fork.toString()).getAsJsonObject();
        MapStudy.checkMetrics(fork, run);
        run.add("allCompleted", JsonParser.parseString("9007199254740993"));
        assertThrows(IllegalArgumentException.class, () -> MapStudy.checkMetrics(fork, run));
        run.addProperty("allCompleted", 9_007_199_254_740_992L);
        run.add("measurementCompleted", JsonParser.parseString("64.000000000000001"));
        assertThrows(IllegalArgumentException.class, () -> MapStudy.checkMetrics(fork, run));
    }

    @Test
    void mapCompletionSeparatesLookupsFromDequeues() {
        for (String method : List.of("transfer", "roundTrip", "duplicateHit")) {
            int consumed = method.equals("duplicateHit") ? 0 : 64;
            var done = obj("kind", method, "implementation", "ARRAY", "completed", 64, "consumed", consumed);
            MapStudy.checkCompletion(done, method, "ARRAY", 64);
            assertThrows(IllegalArgumentException.class, () -> MapStudy.checkCompletion(done, method, "ARRAY", 128));
            done.addProperty("consumed", 64 - consumed);
            assertThrows(IllegalArgumentException.class, () -> MapStudy.checkCompletion(done, method, "ARRAY", 64), method);
            done.remove("consumed");
            assertThrows(IllegalArgumentException.class, () -> MapStudy.checkCompletion(done, method, "ARRAY", 64), method);
        }
    }

    @Test
    void mapRuntimeAllowsPerForkPathsButDetectsJvmDrift() {
        var first = obj("jvm", "/jdk/bin/java", "jdkVersion", "21.0.12", "vmName", "VM", "vmVersion", "21",
                "jvmArgs", List.of("-Djava.io.tmpdir=/a/tmp", "-Dmap.comparison.completed=/a/completed.json",
                        "-Xms512m", "-Xmx512m", "-XX:+UseG1GC"));
        var expected = MapStudy.runtime(first, "a");
        assertThrows(IllegalArgumentException.class, () -> MapStudy.runtime(first, "b"));
        var second = first.deepCopy();
        second.add("jvmArgs", JSON.toJsonTree(List.of("-Djava.io.tmpdir=/b/tmp",
                "-Dmap.comparison.completed=C:\\old root\\b\\completed.json", "-Xms512m", "-Xmx512m", "-XX:+UseG1GC")));
        assertEquals(expected, MapStudy.runtime(second, "b"));
        second.addProperty("jvm", "/other/bin/java");
        assertNotEquals(expected, MapStudy.runtime(second, "b"));
        second.addProperty("jvm", "/jdk/bin/java");
        second.getAsJsonArray("jvmArgs").set(4, JSON.toJsonTree("-XX:+UseParallelGC"));
        assertNotEquals(expected, MapStudy.runtime(second, "b"));
        second.getAsJsonArray("jvmArgs").remove(1);
        assertThrows(IllegalArgumentException.class, () -> MapStudy.runtime(second, "b"));
        second.getAsJsonArray("jvmArgs").add("-Dmap.comparison.completed=");
        assertThrows(IllegalArgumentException.class, () -> MapStudy.runtime(second, "b"));
        second.getAsJsonArray("jvmArgs").add("-Dmap.comparison.completed=/b/completed.json");
        assertThrows(IllegalArgumentException.class, () -> MapStudy.runtime(second, "b"));
    }

    @Test
    void mapAllocationChecksRawSamplesIncludingImplicitZeros() {
        var metric = obj("score", 10, "scoreUnit", "B/op", "rawData", List.of(List.of(12, 18)));
        assertEquals(10, MapStudy.checkAllocation(metric, 3));
        assertThrows(IllegalArgumentException.class, () -> MapStudy.checkAllocation(metric, 2));
        for (var raw : List.of(List.of(), List.of(List.of()), List.of(List.of(30), List.of(0)),
                List.of(List.of(10, 10, 5, 5)), List.of(List.of(-1, 31)), List.of(List.of("30")))) {
            var changed = obj("score", 10, "scoreUnit", "B/op", "rawData", raw);
            assertThrows(IllegalArgumentException.class, () -> MapStudy.checkAllocation(changed, 3));
        }
        metric.remove("rawData");
        assertThrows(IllegalArgumentException.class, () -> MapStudy.checkAllocation(metric, 3));
    }

    @Test
    void mapAllocationRequiresBytesPerOperation() {
        var zero = obj("score", 0, "scoreUnit", "B/op", "rawData", List.of(List.of(0)));
        assertEquals(0, MapStudy.checkAllocation(zero, 1));
        var metric = obj("score", 12.5, "scoreUnit", "B/op", "rawData", List.of(List.of(12.5)));
        assertEquals(12.5, MapStudy.checkAllocation(metric, 1));
        metric.addProperty("scoreUnit", "MB/sec");
        assertThrows(IllegalArgumentException.class, () -> MapStudy.checkAllocation(metric, 1));
        metric.remove("scoreUnit");
        assertThrows(IllegalArgumentException.class, () -> MapStudy.checkAllocation(metric, 1));
        metric.addProperty("scoreUnit", "B/op");
        metric.addProperty("score", -1);
        assertThrows(IllegalArgumentException.class, () -> MapStudy.checkAllocation(metric, 1));
    }

    @Test
    void mapForksRequireTheRequestedJmhProtocol() {
        var result = obj("jmhVersion", "1.37", "mode", "thrpt", "threads", 8, "forks", 1,
                "warmupIterations", 3, "warmupTime", "1 s", "warmupBatchSize", 1,
                "measurementIterations", 5, "measurementTime", "1 s", "measurementBatchSize", 1);
        MapStudy.checkExecution(result, 8, 3, 5);
        for (String field : List.of("measurementTime", "warmupTime", "jmhVersion")) {
            var changed = result.deepCopy();
            changed.addProperty(field, field.equals("jmhVersion") ? "1.36" : "100 ms");
            assertThrows(IllegalArgumentException.class, () -> MapStudy.checkExecution(changed, 8, 3, 5), field);
        }
        for (String field : List.of("warmupBatchSize", "measurementBatchSize")) {
            var changed = result.deepCopy();
            changed.addProperty(field, 2);
            assertThrows(IllegalArgumentException.class, () -> MapStudy.checkExecution(changed, 8, 3, 5), field);
        }
        result.addProperty("warmupIterations", 0);
        result.addProperty("measurementIterations", 1);
        assertThrows(IllegalArgumentException.class, () -> MapStudy.checkExecution(result, 8, 0, 1));
        result.addProperty("measurementTime", "100 ms");
        MapStudy.checkExecution(result, 8, 0, 1);
    }

    @Test
    void rejectsDuplicateMetadataFieldsEvenAfterNull() throws IOException {
        Path file = Files.writeString(tmp.resolve("manifest.json"), """
                {"completedRuns":null,"completedRuns":72}
                """);
        assertThrows(IllegalArgumentException.class, () -> read(file));
    }

    @Test
    void rejectsEscapedDuplicateScoresButAllowsSeparateMetrics() throws IOException {
        Path file = tmp.resolve("results.json");
        Files.writeString(file, """
                [{"benchmark":"a","primaryMetric":{"score":1,"sc\\u006fre":2}}]
                """);
        assertThrows(IllegalArgumentException.class, () -> results(tmp));
        Files.writeString(file, """
                [{"benchmark":"a","primaryMetric":{"score":1}},
                 {"benchmark":"b","primaryMetric":{"score":2}}]
                """);
        assertEquals(2, results(tmp).size());
    }

    @Test
    void acceptsNativeListsAndOriginalFlagsWithoutChangingPaths() {
        var args = new QueueTool.Options("run", "-Producers", "8", "32", "--workers", "1,8",
                "--result-directory", "a [literal] & $path", "-Smoke");
        assertEquals("8,32", args.required("producers"));
        assertEquals("1,8", args.required("workers"));
        assertTrue(args.has("smoke"));
        assertEquals("a [literal] & $path", args.output("run").getFileName().toString());
    }

    @Test
    void rejectsMistypedRepeatedOrIncompleteOptions() {
        for (var args : List.of(new String[]{"-Smoek"}, new String[]{"-Smoke", "--smoke"},
                new String[]{"-Workers", "-Smoke"}, new String[]{"-BaselineJar", "x"})) {
            assertThrows(IllegalArgumentException.class, () -> new QueueTool.Options("run", args));
        }
    }

    @Test
    void fullAndSmokeMatricesRemainDistinct() {
        assertEquals(72, Comparison.protocol("Reference", false).count());
        assertEquals(6, Comparison.protocol("Reference", true).count());
        assertEquals(8, Comparison.protocol("control", false).count());
        assertEquals(12, Comparison.protocol("Drain", false).count());
        assertEquals(6, Comparison.protocol("Drain", true).count());
    }

    @Test
    void expiredBudgetCannotCreateOutputOrLaunchProcess() throws Exception {
        var run = new ProcessBudget(0, Map.of()).run(new ProcessBuilder("missing"), tmp.resolve("out"), tmp.resolve("err"));
        assertTrue(run.get("TimedOut").getAsBoolean());
        assertTrue(run.get("ProcessId").isJsonNull());
        assertFalse(Files.exists(tmp.resolve("out")));
    }

    @Test
    void rejectsOutputTraversalAcrossPlatforms() {
        for (String path : List.of("", ".", "../TMP/file", "a/../../file", "a\\..\\file", "/absolute", "C:\\abc", "\\\\host\\abc")) {
            assertThrows(IllegalArgumentException.class, () -> inside(tmp, path), path);
        }
        assertEquals(tmp.resolve("a/b"), inside(tmp, "a\\b"));
    }

    @Test
    void verifiesArchiveBeforeWritingAndNeverReplacesRestoredEvidence() throws IOException {
        Path archive = tmp.resolve("archive.zip"), dest = tmp.resolve("output"), manifest = tmp.resolve("index.json");
        String name = "docs/baselines/demo/input/raw.txt";
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry("docs/baselines/demo/first.txt"));
            zip.write("raw".getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry(name));
            zip.write("raw".getBytes(StandardCharsets.UTF_8));
        }
        Path source = Files.writeString(tmp.resolve("raw.txt"), "raw");
        var index = obj("schemaVersion", 1, "archiveSha256", "0".repeat(64),
                "experiments", List.of(obj("id", "demo", "files", 2)),
                "files", List.of(obj("path", "docs/baselines/demo/first.txt", "bytes", 3, "sha256", hash(source)),
                        obj("path", name, "bytes", 3, "sha256", hash(source))));
        var args = new QueueTool.Options("restore", "--experiment", "demo", "-Archive", archive.toString(),
                "-Destination", dest.toString(), "-Manifest", manifest.toString());
        save(manifest, index);
        assertThrows(IllegalArgumentException.class, () -> restore(args));
        assertFalse(Files.exists(dest));
        index.addProperty("archiveSha256", hash(archive));
        var second = index.getAsJsonArray("files").get(1).getAsJsonObject();
        second.addProperty("sha256", "0".repeat(64));
        Files.writeString(manifest, JSON.toJson(index));
        assertThrows(IllegalArgumentException.class, () -> restore(args));
        assertFalse(Files.exists(dest), "a bad second entry must not leave a partial restore");

        second.addProperty("sha256", hash(source));
        Files.writeString(manifest, JSON.toJson(index));
        restore(args);
        assertEquals(-1, Files.mismatch(source, dest.resolve("first.txt")));
        Path result = dest.resolve("input/raw.txt");
        assertEquals(-1, Files.mismatch(source, result));
        Files.writeString(result, "keep");
        assertThrows(IllegalArgumentException.class, () -> restore(args));
        assertEquals("keep", Files.readString(result));
    }

    @Test
    void jfrStagingSkipsNestedSpacesAndAvoidsTheVolumeRoot() {
        Path volume = tmp.toAbsolutePath().getRoot();
        Path runs = volume.resolve("project/benchmark-runs");
        assertEquals(runs, Benchmarks.jcmdSafeAncestor(runs.resolve("queue tests/jfr/JMH recording")));
        assertEquals(runs, Benchmarks.jcmdSafeAncestor(runs.resolve("JMH recording")));
        assertNull(Benchmarks.jcmdSafeAncestor(volume.resolve("project with spaces/runs/JMH recording")));
    }

    @Test
    void missingOrInvalidRecordingCannotCompleteAProfile() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> Benchmarks.verifyRecordings(tmp, 1));
        Files.writeString(tmp.resolve("profile.jfr"), "invalid");
        assertThrows(IOException.class, () -> Benchmarks.verifyRecordings(tmp, 1));
    }

    @Test
    void rejectsNonNumericNonFiniteAndMismatchedScores() {
        var metric = obj("score", 10, "scoreUnit", "ops/s", "rawData", List.of(List.of(0, 20)));
        assertEquals(10, Comparison.checkSamples(metric, 2));
        for (String value : List.of("\"10\"", "1e999", "true", "null", "[10]", "9")) {
            metric.add("score", JSON.fromJson(value, com.google.gson.JsonElement.class));
            assertThrows(IllegalArgumentException.class, () -> Comparison.checkSamples(metric, 2));
        }
    }
}
