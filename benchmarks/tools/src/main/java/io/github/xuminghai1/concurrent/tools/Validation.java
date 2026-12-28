package io.github.xuminghai1.concurrent.tools;

import static io.github.xuminghai1.concurrent.tools.Evidence.*;
import static io.github.xuminghai1.concurrent.tools.QueueTool.*;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;

/** Compiles isolated diagnostics without placing fault benchmarks in the JMH JAR. */
final class Validation {
    private static final Path TESTS = BENCH.resolve("tests");
    final Path root;
    final Path classes;
    final String java;
    private final Options options;
    private final Path bin;

    private Validation(Options options, Path directory) throws IOException {
        this.options = options;
        root = newDirectory(directory);
        classes = Files.createDirectory(root.resolve("classes"));
        java = options.java().toString();
        bin = options.java().toRealPath().getParent();
    }

    static void run(Options args) throws Exception {
        var suites = List.of("Comparison", "Run", "Budget", "Failure", "Counts", "Jfr");
        String selected = args.choice("suite", "All", "Comparison", "Run", "Budget", "Failure", "Counts", "Jfr");
        Path output = args.output("validation");
        boolean jmh = List.of("All", "Failure", "Counts").contains(selected);
        if (jmh) processor(args);
        String original = Files.isRegularFile(JAR) ? hash(JAR) : null;
        require(!jmh || original != null, "Run mvn verify first");
        newDirectory(output);
        for (String suite : selected.equals("All") ? suites : List.of(selected)) {
            var v = new Validation(args, output.resolve(suite.toLowerCase(Locale.ROOT)));
            switch (suite) {
                case "Comparison" -> ComparisonChecks.run(v.root);
                case "Run" -> new FaultChecks(v).launcher();
                case "Budget" -> new FaultChecks(v).budget();
                case "Failure" -> v.failure();
                case "Counts" -> v.counts();
                case "Jfr" -> v.jfr();
                default -> throw new AssertionError(suite);
            }
            require(original == null || original.equals(hash(JAR)), "Original benchmark JAR changed");
            System.out.println("PASS " + suite + " in " + v.root);
        }
    }

    private static Path processor(Options args) throws Exception {
        var xml = DocumentBuilderFactory.newInstance();
        xml.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        String version = xml.newDocumentBuilder().parse(REPO.resolve("pom.xml").toFile())
                .getElementsByTagName("jmh.version").item(0).getTextContent().trim();
        Path repo = args.path("mavenrepository", Path.of(System.getProperty("user.home"), ".m2", "repository"));
        Path path = repo.resolve("org/openjdk/jmh/jmh-generator-annprocess/" + version
                + "/jmh-generator-annprocess-" + version + ".jar");
        require(Files.isRegularFile(path), "Missing JMH processor: " + path + ". Supply -MavenRepository");
        return path;
    }

    void command(String name, String... arguments) throws Exception {
        var run = new ProcessBudget(60, Map.of()).run(new ProcessBuilder(arguments),
                root.resolve(name + ".log"), root.resolve(name + ".err"));
        require(ProcessBudget.successful(run), "Command failed: " + name + " in " + root + " " + run);
    }

    void compile(boolean jmh, String... sources) throws Exception {
        var args = new ArrayList<>(List.of(bin.resolve("javac").toString(), "--release", "21", "-d", classes.toString()));
        if (jmh) args.addAll(List.of("-cp", JAR.toString(), "-processorpath", processor(options) + File.pathSeparator + JAR));
        for (String source : sources) args.add(TESTS.resolve(source + ".java").normalize().toString());
        command("compile", args.toArray(String[]::new));
    }

    Path fixture(String main) throws Exception {
        compile(false, main);
        Path jar = root.resolve("fixture.jar");
        command("package", bin.resolve("jar").toString(), "--create", "--file", jar.toString(),
                "--main-class", main, "-C", classes.toString(), ".");
        return jar;
    }

    private void jfr() throws Exception {
        compile(false, "../tools/SummarizeJfr", "SummarizeJfrTest");
        command("workers", java, "-Xmx128m", "-cp", classes.toString(), "SummarizeJfrTest", root.resolve("recording").toString());
        if (Files.isRegularFile(JAR)) {
            Path out = root.resolve("JMH recording");
            new Benchmarks(new Options("run", "-Suite", "QueueTransferBenchmark", "-Smoke", "-FlightRecording",
                    "-JavaExecutable", java, "-MaxDurationSeconds", "60", "-ResultDirectory", out.toString()), "run").execute();
            command("summary", java, "-Xmx128m", "-cp", classes.toString(), "SummarizeJfr", out.resolve("jfr").toString(),
                    root.resolve("jmh-summary.md").toString());
        }
    }

    private void failure() throws Exception {
        compile(true, "FailureQueueTransferBenchmark");
        Path jar = Files.copy(JAR, root.resolve("failure.jar"));
        command("package", bin.resolve("jar").toString(), "--update", "--file", jar.toString(), "-C", classes.toString(), ".");
        Path dir = root.resolve("failure");
        var run = new Benchmarks(new Options("run", "-Suite", "QueueTransferBenchmark", "-Smoke", "-JavaExecutable",
                java, "-MaxDurationSeconds", "30", "-ResultDirectory", dir.toString()), "run", jar, Map.of());
        reject(run::execute);
        var info = read(dir.resolve("manifest.json"));
        var process = info.getAsJsonObject("process");
        String log = Files.readString(dir.resolve("jmh.log"));
        require(text(info, "status").equals("failed") && text(info, "stopReason").equals("jmh-failed")
                && integer(process, "ExitCode") != 0 && !process.get("TimedOut").getAsBoolean()
                && log.contains("intentional-real-jmh-fork-failure") && log.contains("Fork: 1 of 1"), "Wrong JMH failure");
        new FaultChecks(this).rejectBinding(jar, dir);
        save(root.resolve("validation.json"), obj("result", "PASS", "originalJarSha256", hash(JAR),
                "fixtureJarSha256", hash(jar), "exitCode", process.get("ExitCode")));
    }

    private void counts() throws Exception {
        compile(true, "IterationCountsFixture", "IterationCountsForkFixture");
        Path dir = Files.createDirectory(root.resolve("records"));
        String cp = classes + File.pathSeparator + JAR;
        command("arithmetic", java, "-cp", cp, PACKAGE + "IterationCountsFixture", root.toString());
        command("jmh", java, "-cp", cp, "-Dcounts.oracle=" + dir, "org.openjdk.jmh.Main", "IterationCountsForkFixture.batch$",
                "-prof", PACKAGE + "IterationCountsProfiler:" + dir, "-bm", "thrpt", "-t", "2", "-f", "2",
                "-wi", "1", "-i", "2", "-w", "100ms", "-r", "100ms", "-to", "10s", "-foe", "true");
        Counts.verify(dir);
        CountChecks.run(dir, root.resolve("cases"));
    }

    @FunctionalInterface
    interface Action { void run() throws Exception; }

    static void reject(Action action) throws Exception {
        try { action.run(); }
        catch (IllegalArgumentException | IllegalStateException | ArithmeticException | com.google.gson.JsonParseException | IOException expected) {
            return;
        }
        throw new AssertionError("Invalid input was accepted");
    }
}
