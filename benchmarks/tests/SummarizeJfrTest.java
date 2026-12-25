import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.Locale;
import java.util.concurrent.locks.LockSupport;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;

/** Standalone Java 21 regression for the source-file JFR tool. See docs/PERFORMANCE.md. */
public final class SummarizeJfrTest {
    private static volatile long sink;

    private static void sampleWork() {
        long start = System.nanoTime();
        long x = 1;
        while (System.nanoTime() - start < 1_500_000_000L) {
            for (int i = 0; i < 400_000; i++) x = 31 * x + (x >>> 22);
            sink = x;
        }
    }

    public static void main(String[] args) throws Exception {
        Path directory = Files.createDirectory(Path.of(args[0]));
        Path file = directory.resolve("workers.jfr");
        String worker = "sample|worker\rA";
        try (var recording = new Recording()) {
            recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(2));
            recording.enable("jdk.ThreadPark").withoutStackTrace().withThreshold(Duration.ZERO);
            recording.start();
            Thread.ofPlatform().name(worker).start(SummarizeJfrTest::sampleWork).join();
            for (int i = 0; i < 1100; i++) {
                Thread.ofPlatform().name("park-" + i).start(() -> LockSupport.parkNanos(100_000)).join();
            }
            recording.stop();
            recording.dump(file);
        }
        // Read the recorded events as the oracle. Sampling counts and park times vary by host.
        long samples = 0, parks = 0, nanos = 0, omitted = 0, omittedNanos = 0;
        var retained = new HashSet<String>();
        try (var input = new RecordingFile(file)) {
            while (input.hasMoreEvents()) {
                var event = input.readEvent();
                switch (event.getEventType().getName()) {
                    case "jdk.ExecutionSample" -> {
                        var thread = event.getThread("sampledThread");
                        if (thread != null && worker.equals(thread.getJavaName())) samples++;
                    }
                    case "jdk.ThreadPark" -> {
                        String name = event.getThread().getJavaName();
                        long duration = event.getDuration().toNanos();
                        parks++;
                        nanos += duration;
                        if (retained.size() < 1024) retained.add(name);
                        if (!retained.contains(name)) {
                            omitted++;
                            omittedNanos += duration;
                        }
                    }
                }
            }
        }
        if (samples == 0 || omitted == 0) throw new AssertionError("Insufficient recorded events");
        Path output = directory.resolve("summary.md");
        SummarizeJfr.main(new String[] {directory.toString(), output.toString()});
        String report = Files.readString(output);
        require(report, "| sample\\|worker A | " + samples + " |");
        require(report, String.format(Locale.ROOT, "| other | %d | %.3f |", parks, nanos / 1e6));
        require(report, String.format(Locale.ROOT, "Parks outside retained groups: %d (%.3f ms)",
                omitted, omittedNanos / 1e6));
        if (report.lines().filter(line -> line.contains("`<no stack>`")).count() != 40) {
            throw new AssertionError("Expected exactly 40 stackless detail rows");
        }
        System.out.printf("Passed: %d worker samples, %d parks, %d outside retained groups%n",
                samples, parks, omitted);
    }

    private static void require(String report, String expected) {
        if (!report.contains(expected)) throw new AssertionError("Missing " + expected);
    }
}
