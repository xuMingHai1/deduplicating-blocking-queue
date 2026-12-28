package io.github.xuminghai1.concurrent.tools;

import static io.github.xuminghai1.concurrent.tools.Evidence.*;
import static io.github.xuminghai1.concurrent.tools.QueueTool.*;
import static io.github.xuminghai1.concurrent.tools.Validation.reject;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** End-to-end failure checks use only throwaway fixtures in the new output directory. */
final class FaultChecks {
    private static final Map<String, String> BAD_VM = Map.of("JAVA_TOOL_OPTIONS", "-XX:QueueInvalidOption");
    private final Validation v;
    private final JsonArray checks = new JsonArray();

    FaultChecks(Validation v) { this.v = v; }

    private void check(boolean passed, String name, JsonObject evidence) throws IOException {
        require(passed, name + " failed: " + evidence);
        checks.add(obj("name", name, "result", "PASS", "evidence", evidence));
        Files.writeString(v.root.resolve("validation.json"), JSON.toJson(checks));
    }

    private Benchmarks compare(Path jar, Path binding, Path output, Map<String, String> env) throws IOException {
        var args = new Options("compare", "-Smoke", "-Study", "Control", "-MaxDurationSeconds", "10",
                "-JavaExecutable", v.java, "-ResultDirectory", output.toString(), "-BaselineJar", jar.toString(),
                "-CandidateJar", jar.toString(), "-BaselineManifest", binding.toString(), "-CandidateManifest", binding.toString());
        return new Benchmarks(args, "compare", jar, env);
    }

    void rejectBinding(Path jar, Path dir) throws Exception {
        Path out = dir.resolveSibling(dir.getFileName() + "-comparison");
        reject(() -> compare(jar, dir.resolve("manifest.json"), out, Map.of()).execute());
        require(!Files.exists(out), "Failed run bound to comparison");
    }

    private JsonObject run(Path jar, Path out, Map<String, String> env, int seconds, boolean succeeds, String... extra)
            throws Exception {
        var args = new ArrayList<>(List.of("-JavaExecutable", v.java, "-ResultDirectory", out.toString(),
                "-Suite", "QueueTransferBenchmark", "-MaxDurationSeconds", "" + seconds));
        args.addAll(List.of(extra));
        var job = new Benchmarks(new Options("run", args.toArray(String[]::new)), "run", jar, env);
        if (succeeds) job.execute();
        else {
            reject(job::execute);
            rejectBinding(jar, out);
        }
        var result = read(out.resolve("manifest.json"));
        require(text(result, "status").equals(succeeds ? "complete" : "failed"), "Unexpected run status");
        return result;
    }

    private static String tail(Path file) throws IOException { return Files.readAllLines(file).getLast(); }

    private static void verifyExited(Path file) throws IOException {
        var pids = Files.readAllLines(file);
        require(pids.size() == 2, "Missing parent and child PIDs");
        for (var pid : pids) {
            require(!ProcessHandle.of(Long.parseLong(pid)).map(ProcessHandle::isAlive).orElse(false), "Live fixture PID " + pid);
        }
    }

    private Process sentinel(String main) throws IOException {
        return new ProcessBuilder(v.java, "-cp", v.classes.toString(), main, "sleep").start();
    }

    private static void stop(Process sentinel) throws InterruptedException {
        sentinel.destroyForcibly();
        require(sentinel.waitFor(5, TimeUnit.SECONDS), "Sentinel did not exit");
    }

    void launcher() throws Exception {
        Path jar = v.fixture("RunBudgetFixture");
        String digest = hash(jar);
        var success = Map.of("QUEUE_RUN_FIXTURE_MODE", "success");
        Path dir = v.root.resolve("path [literal] & $value");
        var run = run(jar, dir, success, 15, true, "-Smoke");
        var args = Files.readAllLines(dir.resolve("received-arguments.txt"));
        for (var item : run.getAsJsonArray("outputs")) {
            var file = item.getAsJsonObject();
            require(hash(Path.of(text(file, "Path"))).equals(text(file, "Hash")), "Changed output");
        }
        check(integer(run, "exitCode") == 0 && text(run, "stopReason").equals("completed")
                && ProcessBudget.successful(run.getAsJsonObject("process")) && ProcessBudget.successful(run.getAsJsonObject("versionProcess"))
                && integer(run, "maxDurationSeconds") == 15 && integer(run, "cleanupReserveSeconds") == 5
                && SMOKE.equals(text(run, "kind")) && run.getAsJsonArray("outputs").size() >= 7
                && args.contains(dir.resolve("results.json").toString()) && tail(dir.resolve("launcher.log")).equals("stdout-4095")
                && tail(dir.resolve("launcher-stderr.log")).equals("stderr-4095"), "arguments, streams and hashes", run);
        String original = hash(dir.resolve("manifest.json"));
        reject(() -> run(jar, dir, success, 15, true, "-Smoke"));
        check(original.equals(hash(dir.resolve("manifest.json"))), "protect previous results", obj());
        for (String format : List.of("csv", "array")) {
            Path matrix = v.root.resolve("matrix-" + format);
            String[] values = format.equals("csv") ? new String[]{"-Producers", "8,32", "-Workers", "1,8"}
                    : new String[]{"-Producers", "8", "32", "-Workers", "1", "8"};
            var selected = run(jar, matrix, success, 15, true, values);
            var actual = Files.readAllLines(matrix.resolve("received-arguments.txt"));
            check(actual.contains("QueueTransferBenchmark.producers(8|32)$") && actual.contains("workers=1,8"),
                    "matrix arguments " + format, selected);
        }
        for (String invalid : List.of("1,2", "1,", "8|32")) {
            Path out = v.root.resolve("invalid");
            reject(() -> run(jar, out, success, 15, true, invalid.equals("1,") ? "-Workers" : "-Producers", invalid));
            check(!Files.exists(out), "reject invalid matrix " + invalid, obj());
        }
        for (String mode : List.of("exit", "missing", "malformed", "empty", "null", "no-benchmark")) {
            var failed = run(jar, v.root.resolve(mode), Map.of("QUEUE_RUN_FIXTURE_MODE", mode), 15, false, "-Smoke");
            boolean exit = mode.equals("exit");
            check(integer(failed.getAsJsonObject("process"), "ExitCode") == (exit ? 23 : 0)
                    && (exit ? integer(failed, "exitCode") == 23 : failed.get("exitCode").isJsonNull())
                    && failed.has("error") && failed.getAsJsonArray("outputs").size() >= 6, mode, failed);
        }
        Process other = sentinel("RunBudgetFixture");
        try {
            for (String mode : List.of("tree", "orphan")) {
                Path ids = v.root.resolve(mode + "-pids.txt");
                var env = Map.of("QUEUE_RUN_FIXTURE_MODE", mode, "QUEUE_RUN_FIXTURE_PIDS", ids.toString());
                var failed = run(jar, v.root.resolve(mode), env, 8, false, "-Smoke");
                var p = failed.getAsJsonObject("process");
                verifyExited(ids);
                check(other.isAlive() && integer(failed, "elapsedMilliseconds") < 9000 &&
                        (mode.equals("tree") ? p.get("TimedOut").getAsBoolean() && p.get("ProcessTreeTerminationRequested").getAsBoolean()
                                && p.get("CleanupSucceeded").getAsBoolean() : integer(p, "ExitCode") == 0
                                && failed.get("exitCode").isJsonNull() && text(p, "StopReason").equals("output-timeout")
                                && !p.get("CleanupSucceeded").getAsBoolean() && !p.get("OutputComplete").getAsBoolean()), mode, failed);
            }
        } finally { stop(other); }
        var failed = run(jar, v.root.resolve("version"), BAD_VM, 15, false, "-Smoke");
        check("java-version-failed".equals(text(failed, "stopReason")) && !failed.has("process")
                && integer(failed.getAsJsonObject("versionProcess"), "ExitCode") != 0
                && !Files.exists(v.root.resolve("version/launcher.log")), "version failure", failed);
        for (int seconds : List.of(5, 1201)) {
            Path out = v.root.resolve("invalid-budget");
            reject(() -> run(jar, out, success, seconds, true, "-Smoke"));
            check(!Files.exists(out), "reject budget " + seconds, obj());
        }
        check(hash(jar).equals(digest), "fixture JAR unchanged", obj());
    }

    private JsonObject fixture(ProcessBudget clock, String name, String... args) throws InterruptedException {
        var cmd = new ArrayList<>(List.of(v.java, "-cp", v.classes.toString(), "BoundedProcessFixture"));
        cmd.addAll(List.of(args));
        return clock.run(new ProcessBuilder(cmd), v.root.resolve(name + ".out"), v.root.resolve(name + ".err"));
    }

    void budget() throws Exception {
        Path jar = v.fixture("BoundedProcessFixture");
        String literal = "a path with spaces & literal $value";
        var echo = fixture(new ProcessBudget(10, Map.of()), "echo", "echo", literal);
        Path out = v.root.resolve("echo.out");
        check(ProcessBudget.successful(echo) && Files.readAllLines(out).getFirst().equals(literal)
                && tail(v.root.resolve("echo.err")).equals("stderr-4095"), "drain output", echo);
        var exit = fixture(new ProcessBudget(5, Map.of()), "exit", "exit");
        check(integer(exit, "ExitCode") == 23 && text(exit, "StopReason").equals("exited"), "native exit", exit);
        String old = hash(out);
        var overwrite = fixture(new ProcessBudget(3, Map.of()), "echo", "exit");
        check(text(overwrite, "StopReason").equals("process-start-error") && overwrite.get("ProcessId").isJsonNull()
                && hash(out).equals(old), "preserve output", overwrite);
        var missing = new ProcessBudget(3, Map.of()).run(new ProcessBuilder(v.root.resolve("missing").toString()),
                v.root.resolve("missing.out"), v.root.resolve("missing.err"));
        check(text(missing, "StopReason").equals("process-start-error") && missing.get("ExitCode").isJsonNull()
                && missing.get("ProcessId").isJsonNull() && missing.has("Error"), "launch failure", missing);
        var expired = fixture(new ProcessBudget(0, Map.of()), "expired", "sleep");
        check(expired.get("TimedOut").getAsBoolean() && expired.get("ProcessId").isJsonNull(), "expired budget", expired);
        Path ids = v.root.resolve("tree.txt");
        Process other = sentinel("BoundedProcessFixture");
        try {
            var tree = fixture(new ProcessBudget(3, Map.of()), "tree", "tree", ids.toString());
            verifyExited(ids);
            check(other.isAlive() && tree.get("TimedOut").getAsBoolean() && tree.get("CleanupSucceeded").getAsBoolean()
                    && tree.get("OutputComplete").getAsBoolean() && integer(tree, "ElapsedMilliseconds") < 8000, "owned tree", tree);
        } finally { stop(other); }
        var shared = new ProcessBudget(3, Map.of());
        var first = fixture(shared, "first", "brief");
        var second = fixture(shared, "second", "sleep");
        check(ProcessBudget.successful(first) && second.get("TimedOut").getAsBoolean() && shared.elapsed() < 8000, "shared deadline", second);
        Path binding = v.root.resolve("binding.json");
        save(binding, obj("exitCode", 0, "jar", binding(jar), "kind", "synthetic-not-performance-evidence"));
        Path cmp = v.root.resolve("comparison");
        Path children = v.root.resolve("comparison-pids.txt");
        var env = Map.of("QUEUE_BUDGET_FIXTURE_MODE", "tree", "QUEUE_BUDGET_FIXTURE_PIDS", children.toString());
        reject(() -> compare(jar, binding, cmp, env).execute());
        verifyExited(children);
        var meta = read(cmp.resolve("comparison.json"));
        var row = read(cmp.resolve("Transfer-8-1-0-baselineA/manifest.json"));
        check(text(row, "status").equals("failed") && text(meta, "status").equals("failed") && integer(meta, "completedRuns") == 0
                && row.getAsJsonObject("process").get("TimedOut").getAsBoolean() && row.getAsJsonObject("process").get("CleanupSucceeded").getAsBoolean()
                && integer(meta, "elapsedMilliseconds") < 10000 && !Files.exists(cmp.resolve("Transfer-8-1-1-candidate")), "stop after timeout", meta);
        Path summary = cmp.resolve("summary.json");
        reject(() -> Comparison.summarize(cmp, summary));
        check(!Files.exists(summary), "reject partial comparison", meta);
        Path bad = v.root.resolve("bad-version");
        reject(() -> compare(jar, binding, bad, BAD_VM).execute());
        var failure = read(bad.resolve("comparison.json"));
        check(text(failure, "status").equals("failed") && text(failure, "stopReason").equals("java-version-failed")
                && integer(failure.getAsJsonObject("versionProcess"), "ExitCode") != 0 && integer(failure, "completedRuns") == 0
                && !Files.exists(bad.resolve("Transfer-8-1-0-baselineA")), "reject bad JVM before fork", failure);
    }
}
