import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Synthetic launcher fixture; its JSON is never JMH or performance evidence. */
public final class RunBudgetFixture {
    private RunBudgetFixture() { }

    public static void main(String[] args) throws Exception {
        String mode = args.length == 1 && args[0].equals("sleep")
                ? "sleep" : System.getenv("QUEUE_RUN_FIXTURE_MODE");
        if ("sleep".equals(mode)) {
            Thread.sleep(60_000);
            return;
        }
        Path results = Path.of(option(args, "-rff"));
        Path log = Path.of(option(args, "-o"));
        Files.writeString(log, "synthetic launcher fixture, not performance evidence\n");
        Files.write(results.resolveSibling("received-arguments.txt"), Arrays.asList(args));
        switch (mode) {
            case "success" -> {
                Files.writeString(results, "[{\"benchmark\":\"synthetic.fixture\"}]");
                for (int i = 0; i < 4096; i++) {
                    System.out.println("stdout-" + i);
                    System.err.println("stderr-" + i);
                }
            }
            case "exit" -> System.exit(23);
            case "missing" -> { }
            case "malformed" -> Files.writeString(results, "not-json");
            case "empty" -> Files.writeString(results, "[]");
            case "null" -> Files.writeString(results, "null");
            case "no-benchmark" -> Files.writeString(results, "[{\"fixture\":true}]");
            case "tree", "orphan" -> {
                String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
                ProcessBuilder builder = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                        RunBudgetFixture.class.getName(), "sleep");
                builder.environment().remove("QUEUE_RUN_FIXTURE_MODE");
                Process child = builder.inheritIO().start();
                Files.writeString(Path.of(System.getenv("QUEUE_RUN_FIXTURE_PIDS")),
                        ProcessHandle.current().pid() + "\n" + child.pid());
                System.out.println("owned-tree-started");
                if (mode.equals("tree")) {
                    Thread.sleep(60_000);
                } else {
                    // Give the launcher time to observe the child before it is reparented.
                    Thread.sleep(500);
                }
            }
            default -> throw new IllegalArgumentException(mode);
        }
    }

    private static String option(String[] args, String name) {
        for (int i = 0; i + 1 < args.length; i++) {
            if (args[i].equals(name)) {
                return args[i + 1];
            }
        }
        throw new IllegalArgumentException("Missing " + name);
    }
}
