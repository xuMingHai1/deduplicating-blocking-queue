package io.github.xuminghai1.concurrent.tools;

import static io.github.xuminghai1.concurrent.tools.Evidence.*;
import static org.junit.jupiter.api.Assertions.*;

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
            zip.putNextEntry(new ZipEntry(name));
            zip.write("raw".getBytes(StandardCharsets.UTF_8));
        }
        Path source = Files.writeString(tmp.resolve("raw.txt"), "raw");
        var index = obj("schemaVersion", 1, "archiveSha256", "0".repeat(64),
                "experiments", List.of(obj("id", "demo", "files", 1)),
                "files", List.of(obj("path", name, "bytes", 3, "sha256", hash(source))));
        var args = new QueueTool.Options("restore", "--experiment", "demo", "-Archive", archive.toString(),
                "-Destination", dest.toString(), "-Manifest", manifest.toString());
        save(manifest, index);
        assertThrows(IllegalArgumentException.class, () -> restore(args));
        assertFalse(Files.exists(dest));
        index.addProperty("archiveSha256", hash(archive));
        Files.writeString(manifest, JSON.toJson(index));
        restore(args);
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
