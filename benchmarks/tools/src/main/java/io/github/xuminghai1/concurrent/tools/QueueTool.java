package io.github.xuminghai1.concurrent.tools;

import static io.github.xuminghai1.concurrent.tools.Evidence.*;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class QueueTool {
    static final Path LOCATION = location();
    static final Path REPO = LOCATION.getParent().resolve("../../..").normalize();
    static final Path BENCH = REPO.resolve("benchmarks");
    static final Path JAR = BENCH.resolve("target/benchmarks.jar");
    static final String PACKAGE = "io.github.xuminghai1.concurrent.benchmarks.";
    static final String SMOKE = "smoke-not-performance-evidence";
    private static final String COMMON = "javaexecutable resultdirectory maxdurationseconds smoke ";
    private static final Map<String, String> OPTIONS = Map.of(
            "run", COMMON + "suite producers workers diagnostic flightrecording recordingconfiguration",
            "compare", COMMON + "study baselinejar baselinemanifest candidatejar candidatemanifest",
            "summarize", "resultdirectory outputfile",
            "map-run", COMMON + "benchmarkjar runtimejar",
            "map-summarize", "resultdirectory",
            "restore", "experiment archive destination manifest",
            "validate", "suite resultdirectory javaexecutable mavenrepository");

    private QueueTool() {}

    private static Path location() {
        try {
            return Path.of(QueueTool.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    static final class Options {
        private final Map<String, String> values = new HashMap<>();

        Options(String command, String... args) {
            var known = Arrays.asList(OPTIONS.get(command).split(" "));
            for (int i = 0; i < args.length; i++) {
                String token = args[i];
                String key = token.replaceFirst("^--?", "").replace("-", "").toLowerCase(Locale.ROOT);
                require(token.matches("--?[a-zA-Z]+(-[a-zA-Z]+)*") && known.contains(key) && !has(key),
                        "Unknown or repeated option: " + token);
                if (Set.of("smoke", "diagnostic", "flightrecording").contains(key)) {
                    values.put(key, "true");
                } else {
                    require(++i < args.length && !args[i].isBlank() && !args[i].startsWith("-"), "Missing value for " + token);
                    String value = args[i];
                    if (key.equals("producers") || key.equals("workers")) {
                        while (i + 1 < args.length && !args[i + 1].startsWith("-")) value += "," + args[++i];
                    }
                    values.put(key, value);
                }
            }
        }

        boolean has(String key) { return values.containsKey(key); }
        String get(String key, String fallback) { return values.getOrDefault(key, fallback); }
        String required(String key) {
            require(has(key), "Required option: -" + key);
            return values.get(key);
        }
        Path path(String key, Path fallback) {
            return (has(key) ? Path.of(required(key)) : fallback).toAbsolutePath().normalize();
        }
        Path input(String key) { return Path.of(required(key)).toAbsolutePath().normalize(); }
        Path output(String command) {
            return path("resultdirectory", REPO.resolve("benchmark-runs")
                    .resolve(command + "-" + Instant.now().toString().replace(":", "")));
        }
        String choice(String key, String... choices) {
            String value = get(key, choices[0]);
            return Arrays.stream(choices).filter(value::equalsIgnoreCase).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Invalid " + key + ": " + value));
        }
        Path java() throws IOException {
            String path = get("javaexecutable", Path.of(System.getProperty("java.home"), "bin", "java").toString());
            List<String> search = Path.of(path).getParent() == null && !Path.of(path).isAbsolute()
                    ? Arrays.asList(System.getenv("PATH").split(File.pathSeparator)) : List.of("");
            for (var dir : search) {
                Path p = Path.of(dir).resolve(path).toAbsolutePath().normalize();
                if (File.separatorChar == '\\' && !Files.exists(p)) p = Path.of(p + ".exe");
                if (Files.isRegularFile(p) && Files.isExecutable(p)) return p.toRealPath();
            }
            throw new IllegalArgumentException("Cannot find java executable: " + path);
        }
    }

    public static void main(String[] args) throws Exception {
        try {
            execute(args);
        } catch (IllegalArgumentException | IOException | com.google.gson.JsonParseException problem) {
            System.err.println("queue: " + problem.getMessage());
            System.exit(1);
        }
    }

    private static void execute(String[] args) throws Exception {
        if (args.length == 0 || args[0].equals("--help") || args[0].equals("help")) {
            System.out.println("Commands: validate, run, compare, summarize, map-run, map-summarize, restore");
            System.out.println("Options and examples: docs/PERFORMANCE.md");
            return;
        }
        String command = args[0];
        require(OPTIONS.containsKey(command), "Unknown command: " + command);
        var options = new Options(command, Arrays.copyOfRange(args, 1, args.length));
        switch (command) {
            case "run", "compare", "map-run" -> new Benchmarks(options, command).execute();
            case "summarize" -> {
                Path root = options.input("resultdirectory");
                Comparison.summarize(root, options.path("outputfile", root.resolve("summary.json")));
            }
            case "map-summarize" -> MapStudy.summarize(options.input("resultdirectory"));
            case "validate" -> Validation.run(options);
            case "restore" -> restore(options);
            default -> throw new AssertionError(command);
        }
    }
}
