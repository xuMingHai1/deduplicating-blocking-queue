package io.github.xuminghai1.concurrent.tools;

import static io.github.xuminghai1.concurrent.tools.Evidence.*;
import static io.github.xuminghai1.concurrent.tools.QueueTool.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import jdk.jfr.consumer.RecordingFile;

final class Benchmarks {
    final Options options;
    final Path root;
    final boolean smoke;
    final JsonObject meta;
    final ProcessBudget budget;
    private final String command;
    private final Path java;
    private final Path jar;
    private final Path manifest;

    Benchmarks(Options options, String command) throws IOException {
        this(options, command, JAR, Map.of());
    }

    Benchmarks(Options options, String command, Path jar, Map<String, String> environment) throws IOException {
        int seconds = Integer.parseInt(options.get("maxdurationseconds", "1200"));
        require(seconds >= (command.equals("map-run") ? 10 : 6) && seconds <= 1200, "Invalid time budget");
        this.budget = new ProcessBudget(seconds - 5, environment);
        this.options = options;
        this.command = command;
        this.jar = jar;
        this.java = options.java();
        smoke = options.has("smoke");
        root = options.output(command);
        manifest = root.resolve(command.equals("run") ? "manifest.json" : "comparison.json");
        String digest = hash(LOCATION);
        meta = obj("status", "running", "startedUtc", Instant.now().toString(),
                "java", java.toString(), "os", System.getProperty("os.name") + " " + System.getProperty("os.version"),
                "processors", Runtime.getRuntime().availableProcessors(), "processorIdentifier", System.getenv("PROCESSOR_IDENTIFIER"),
                "maxDurationSeconds", seconds, "cleanupReserveSeconds", 5,
                "runnerSha256", digest, "processRunnerSha256", digest, "protocolSha256", digest);
    }

    void execute() throws Exception {
        // Check options and input bindings before reserving a new result directory.
        List<String> args = List.of();
        Comparison comparison = null;
        MapStudy map = null;
        switch (command) {
            case "run" -> args = arguments();
            case "compare" -> comparison = new Comparison(this);
            case "map-run" -> map = new MapStudy(this);
            default -> throw new IllegalArgumentException(command);
        }
        newDirectory(root);
        try {
            if (comparison != null) comparison.freeze();
            else if (map != null) map.freeze();
            else recordSources();
            checkpoint();
            var version = budget.run(new ProcessBuilder(java.toString(), "-version"),
                    root.resolve("java-version.log"), root.resolve("java-version-stderr.log"));
            meta.add("versionProcess", version);
            if (!ProcessBudget.successful(version)) {
                String reason = text(version, "StopReason");
                meta.addProperty("stopReason", reason.equals("exited") ? "java-version-failed" : reason);
                throw new IOException("Java version probe failed: " + reason);
            }
            meta.addProperty("javaVersion", (Files.readString(root.resolve("java-version.log"))
                    + Files.readString(root.resolve("java-version-stderr.log"))).strip());
            if (comparison != null) comparison.run();
            else if (map != null) map.run();
            else {
                String expected = text(meta.getAsJsonObject("jar"), "Hash");
                require(hash(jar).equals(expected), "JAR changed before execution");
                if (options.has("flightrecording")) record(args);
                else {
                    launch(root, args, meta);
                    results(root);
                }
                require(hash(jar).equals(expected), "JAR changed during execution");
            }
            if (budget.expired()) {
                meta.addProperty("stopReason", "budget-exhausted-after-run");
                throw new IOException("Budget exhausted before completion");
            }
            if (command.equals("run")) meta.addProperty("exitCode", 0);
            meta.addProperty("status", "complete");
            meta.addProperty("stopReason", "completed");
        } catch (Exception failure) {
            meta.addProperty("status", "failed");
            if (!meta.has("stopReason")) meta.addProperty("stopReason", "error");
            meta.addProperty("error", failure.toString());
            throw failure;
        } finally {
            meta.addProperty("completedUtc", Instant.now().toString());
            meta.addProperty("elapsedMilliseconds", budget.elapsed());
            meta.addProperty("elapsedSeconds", budget.elapsed() / 1000.0);
            meta.add("outputs", inventory(root, null, command.equals("run")));
            checkpoint();
        }
        System.out.println("Results: " + root);
    }

    void checkpoint() throws IOException {
        Files.writeString(manifest, JSON.toJson(meta) + "\n");
    }

    private void recordSources() throws Exception {
        var files = new JsonArray();
        files.add(binding(REPO.resolve("pom.xml")));
        for (String module : List.of("queue", "examples", "benchmarks")) {
            try (var paths = Files.walk(REPO.resolve(module))) {
                for (var p : paths.filter(Files::isRegularFile).sorted().toList()) {
                    String name = REPO.relativize(p).toString().replace('\\', '/');
                    if (!name.contains("/target/") && name.matches(".*\\.(java|xml|json)$")) files.add(binding(p));
                }
            }
        }
        meta.add("sources", files);
        // A standalone copy inside another checkout must never inherit its parent's commit.
        if (!Files.exists(REPO.resolve(".git"))) {
            meta.add("gitStatus", JSON.toJsonTree(List.of("not a Git checkout")));
            return;
        }
        var head = budget.run(new ProcessBuilder("git", "-C", REPO.toString(), "rev-parse", "HEAD"),
                root.resolve("commit.txt"), root.resolve("git-head.err"));
        if (ProcessBudget.successful(head)) {
            meta.addProperty("gitHead", Files.readString(root.resolve("commit.txt")).strip());
            var status = budget.run(new ProcessBuilder("git", "-C", REPO.toString(), "status", "--porcelain"),
                    root.resolve("git-status.txt"), root.resolve("git-status.err"));
            require(ProcessBudget.successful(status), "Cannot record Git status");
            meta.add("gitStatus", JSON.toJsonTree(Files.readAllLines(root.resolve("git-status.txt"))));
        } else {
            meta.add("gitStatus", JSON.toJsonTree(List.of("Git HEAD unavailable for this source directory")));
        }
    }

    private List<String> arguments() throws IOException {
        String suite = options.choice("suite", "Queue(Pool|Transfer)Benchmark", "QueuePoolBenchmark",
                "QueueTransferBenchmark", "QueueCollisionDrainBenchmark");
        String producers = options.get("producers", "1,8,32");
        String workers = options.get("workers", "1,8");
        require(producers.matches("(1|8|32)(,(1|8|32))*") && workers.matches("(1|8)(,(1|8))*"), "Invalid matrix");
        boolean drain = suite.equals("QueueCollisionDrainBenchmark");
        boolean diagnostic = options.has("diagnostic");
        boolean jfr = options.has("flightrecording");
        String filter = drain ? ".drain$" : smoke ? ".producers1$" : ".producers(" + producers.replace(',', '|') + ")$";
        var args = new ArrayList<>(List.of("-Djava.io.tmpdir=" + root.resolve("tmp"), "-jar", jar.toString(), suite + filter));
        if (!drain) args.addAll(List.of("-p", "tokens=0", "-p", "workers=" + (smoke ? "1" : workers), "-prof", "gc"));
        outputs(args, root);
        if (diagnostic && !smoke) args.addAll(List.of("-wi", "2", "-i", "3", "-f", "1"));
        if (jfr && !diagnostic && !smoke) args.addAll(List.of("-f", "1"));
        if (smoke) args.addAll(List.of("-wi", "0", "-i", "1", "-r", "200ms", "-f", "1"));
        meta.addProperty("kind", smoke ? SMOKE : diagnostic || jfr || drain ? "diagnostic-not-acceptance-evidence" : "measurement");
        meta.add("arguments", JSON.toJsonTree(args));
        meta.add("jar", binding(jar));
        meta.add("exitCode", null);
        return args;
    }

    private void record(List<String> args) throws Exception {
        // JMH 1.37 passes an unquoted absolute filename to jcmd. A space can
        // silently discard a recording even when JMH reports a successful fork.
        Path destination = root.resolve("jfr");
        Path recordings = destination;
        if (!safeForJcmd(destination)) {
            recordings = Files.createTempDirectory(jfrStagingParent(root), "queue-jfr-");
            meta.addProperty("jfrStagingDirectory", recordings.toString());
        }
        try {
            String config = options.get("recordingconfiguration", "profile");
            if (Files.isRegularFile(Path.of(config))) {
                Files.createDirectories(recordings);
                config = Files.copy(Path.of(config), recordings.resolve("settings.jfc")).toString();
            }
            require(safeForJcmd(Path.of(config)), "Invalid JFR configuration path");
            args.addAll(List.of("-prof", "jfr:dir=" + recordings + ";stackDepth=128;configName=" + config));
            meta.add("arguments", JSON.toJsonTree(args));
            checkpoint();
            launch(root, args, meta);
        } finally {
            if (!recordings.equals(destination)) Files.move(recordings, destination);
        }
        verifyRecordings(destination, results(root).size());
    }

    private static Path jfrStagingParent(Path result) throws IOException {
        // The system temp directory can be on another drive. Keep the final
        // directory move on the result volume even with nested paths containing spaces.
        var volume = Files.getFileStore(result);
        Path parent = jcmdSafeAncestor(result);
        if (parent != null && Files.isWritable(parent) && volume.equals(Files.getFileStore(parent))) {
            return parent;
        }
        Path temp = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath();
        require(safeForJcmd(temp) && Files.isWritable(temp) && volume.equals(Files.getFileStore(temp)),
                "Use a writable java.io.tmpdir without spaces on the same volume as the JFR result");
        return temp;
    }

    static Path jcmdSafeAncestor(Path result) {
        for (Path p = result.getParent(); p != null && p.getParent() != null; p = p.getParent()) {
            if (safeForJcmd(p)) return p;
        }
        return null;
    }

    private static boolean safeForJcmd(Path path) {
        return path.toString().chars().noneMatch(c -> Character.isWhitespace(c) || c == ';' || c == '"');
    }

    static void verifyRecordings(Path directory, int expected) throws IOException {
        try (var paths = Files.walk(directory)) {
            var files = paths.filter(p -> p.getFileName().toString().equals("profile.jfr")).toList();
            require(files.size() == expected, "Missing JFR recording: expected " + expected + ", got " + files.size());
            for (var file : files) {
                // Reject malformed headers before opening the JDK reader, which can
                // retain a Windows file handle if its constructor fails.
                try (var input = new DataInputStream(Files.newInputStream(file))) {
                    if (input.readInt() != 0x464C5200) throw new IOException("Invalid JFR header: " + file);
                }
                try (var recording = new RecordingFile(file)) {
                    require(recording.hasMoreEvents(), "Empty JFR recording: " + file);
                }
            }
        }
    }

    static void outputs(List<String> args, Path dir) {
        args.addAll(List.of("-foe", "true", "-rf", "json", "-rff", dir.resolve("results.json").toString(),
                "-o", dir.resolve("jmh.log").toString()));
    }

    void launch(Path dir, List<String> args, JsonObject run) throws Exception {
        Files.createDirectory(dir.resolve("tmp"));
        var cmd = new ArrayList<>(List.of(java.toString()));
        cmd.addAll(args);
        var execution = budget.run(new ProcessBuilder(cmd), dir.resolve("launcher.log"), dir.resolve("launcher-stderr.log"));
        run.add("process", execution);
        if (run != meta || (!execution.get("ExitCode").isJsonNull() && integer(execution, "ExitCode") != 0)) {
            run.add("exitCode", execution.get("ExitCode"));
        }
        if (!ProcessBudget.successful(execution)) {
            String reason = text(execution, "StopReason");
            meta.addProperty("stopReason", reason.equals("exited") ? "jmh-failed" : reason);
            throw new IOException("JMH failed in " + dir + " (" + reason + ")");
        }
    }
}
