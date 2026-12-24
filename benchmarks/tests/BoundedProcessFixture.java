import java.nio.file.Files;
import java.nio.file.Path;

/** Fault fixture for the process runner; never a throughput benchmark. */
public final class BoundedProcessFixture {
    public static void main(String[] args) throws Exception {
        String injectedMode = System.getenv("QUEUE_BUDGET_FIXTURE_MODE");
        String mode = injectedMode != null ? injectedMode : args[0];
        switch (mode) {
            case "echo" -> {
                System.out.println(args[1]);
                // More than a pipe buffer on both streams detects sequential draining.
                for (int i = 0; i < 4096; i++) {
                    System.out.println("stdout-" + i);
                    System.err.println("stderr-" + i);
                }
            }
            case "exit" -> System.exit(23);
            case "brief" -> Thread.sleep(1000);
            case "tree" -> {
                String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
                ProcessBuilder builder = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                        BoundedProcessFixture.class.getName(), "sleep");
                builder.environment().remove("QUEUE_BUDGET_FIXTURE_MODE");
                Process child = builder.inheritIO().start();
                String path = injectedMode != null ? System.getenv("QUEUE_BUDGET_FIXTURE_PIDS") : args[1];
                Files.writeString(Path.of(path), ProcessHandle.current().pid() + "\n" + child.pid());
                System.out.println("tree-started");
                Thread.sleep(60_000);
            }
            case "sleep" -> Thread.sleep(60_000);
            default -> throw new IllegalArgumentException(mode);
        }
    }
}
