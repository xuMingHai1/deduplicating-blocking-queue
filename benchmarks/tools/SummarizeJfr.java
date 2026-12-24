import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;

/** Streams JFR events without materializing the much larger `jfr print --json` output. */
public final class SummarizeJfr {
    private SummarizeJfr() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("Usage: java SummarizeJfr.java <recording-directory> <new-output.md>");
        }
        Path output = Path.of(args[1]);
        if (Files.exists(output)) { throw new IllegalArgumentException("Output must be a new path"); }
        List<Path> recordings;
        try (var files = Files.walk(Path.of(args[0]))) {
            recordings = files.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".jfr")).sorted().toList();
        }
        if (recordings.isEmpty()) { throw new IllegalArgumentException("No JFR recordings found"); }
        StringBuilder report = new StringBuilder("# JFR diagnostic summary\n\n")
                .append("Diagnostic only. CPU stacks are sampled; inclusive stack counts are not additive. ")
                .append("Park durations cover recorded events only, overlap across threads, and are not wall-clock percentages.\n");
        for (Path path : recordings) { summarize(path, report); }
        Files.writeString(output, report, StandardOpenOption.CREATE_NEW);
        System.out.println("Summary: " + output);
    }

    private static void summarize(Path path, StringBuilder report) throws Exception {
        Map<String, Long> leaves = new HashMap<>(), queueStacks = new HashMap<>(), parkCounts = new HashMap<>();
        Map<String, Long> parkNanos = new HashMap<>();
        long samples = 0;
        try (RecordingFile recording = new RecordingFile(path)) {
            while (recording.hasMoreEvents()) {
                RecordedEvent event = recording.readEvent();
                String type = event.getEventType().getName();
                if (!type.equals("jdk.ExecutionSample") && !type.equals("jdk.ThreadPark")) { continue; }
                List<RecordedFrame> frames = event.getStackTrace() == null
                        ? List.of() : event.getStackTrace().getFrames();
                if (type.equals("jdk.ExecutionSample")) {
                    samples++;
                    if (!frames.isEmpty()) { leaves.merge(name(frames.getFirst()), 1L, Long::sum); }
                    var seen = new HashSet<String>();
                    for (RecordedFrame frame : frames) {
                        String name = name(frame);
                        if (isQueue(name) && seen.add(name)) { queueStacks.merge(name, 1L, Long::sum); }
                    }
                } else {
                    String site = "other";
                    for (RecordedFrame frame : frames) {
                        String name = name(frame);
                        if ((isQueue(name) || name.contains("FutureTask."))
                                && !name.endsWith(".acquireLock") && !name.endsWith(".acquireInterruptibly")) {
                            site = name;
                            break;
                        }
                    }
                    parkCounts.merge(site, 1L, Long::sum);
                    parkNanos.merge(site, event.getDuration().toNanos(), Long::sum);
                }
            }
        }
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new DigestInputStream(Files.newInputStream(path), digest)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        report.append("\n## ").append(path.getParent().getFileName()).append("\n\n")
                .append("Recording: `").append(path).append("`\n\nSHA-256: `")
                .append(HexFormat.of().formatHex(digest.digest())).append("`\n\nCPU samples: ").append(samples).append("\n");
        table(report, "CPU leaf methods (top 20)", leaves, 20);
        table(report, "Inclusive queue methods", queueStacks, Integer.MAX_VALUE);
        report.append("\n### Recorded parks\n\n| Site | Events | Total milliseconds |\n|---|---:|---:|\n");
        for (var entry : sorted(parkNanos)) {
            report.append("| ").append(entry.getKey()).append(" | ").append(parkCounts.get(entry.getKey()))
                    .append(" | ").append(String.format(Locale.ROOT, "%.3f", entry.getValue() / 1_000_000.0)).append(" |\n");
        }
    }

    private static String name(RecordedFrame frame) {
        if (frame.getMethod() == null) { return "<unknown>"; }
        return frame.getMethod().getType().getName() + "." + frame.getMethod().getName();
    }

    private static boolean isQueue(String method) {
        return method.contains("DeduplicatingBlockingQueue.") || method.contains("LinkedBlockingQueue.");
    }

    private static List<Map.Entry<String, Long>> sorted(Map<String, Long> counts) {
        var entries = new ArrayList<>(counts.entrySet());
        entries.sort(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder()).thenComparing(Map.Entry.comparingByKey()));
        return entries;
    }

    private static void table(StringBuilder report, String title, Map<String, Long> counts, int limit) {
        report.append("\n### ").append(title).append("\n\n| Method | Samples |\n|---|---:|\n");
        sorted(counts).stream().limit(limit).forEach(entry -> report.append("| ").append(entry.getKey())
                .append(" | ").append(entry.getValue()).append(" |\n"));
    }
}
