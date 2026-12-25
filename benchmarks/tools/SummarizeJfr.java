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
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

/** Streams JFR events without materializing the much larger `jfr print --json` output. */
public final class SummarizeJfr {
    private static final int MAX_DETAIL_ROWS = 40;
    private static final int MAX_STACK_FRAMES = 12;
    private static final int MAX_GROUPS = 1024;
    private static final int MAX_KEY_CHARS = 4096;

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
                .append("Park durations cover recorded events only, overlap across threads, and are not wall-clock percentages. ")
                .append("Thread names and stack signatures help attribute events, but sampled/thresholded events are not complete lock-wait accounting.\n");
        for (Path path : recordings) { summarize(path, report); }
        Files.writeString(output, report, StandardOpenOption.CREATE_NEW);
        System.out.println("Summary: " + output);
    }

    private static void summarize(Path path, StringBuilder report) throws Exception {
        Map<String, Long> leaves = new HashMap<>(), queueStacks = new HashMap<>(), parkCounts = new HashMap<>();
        Map<String, Long> parkNanos = new HashMap<>(), cpuThreads = new HashMap<>();
        Map<ParkDetail, ParkTotals> details = new HashMap<>();
        ParkTotals omitted = new ParkTotals();
        long samples = 0, omittedSamples = 0;
        try (RecordingFile recording = new RecordingFile(path)) {
            while (recording.hasMoreEvents()) {
                RecordedEvent event = recording.readEvent();
                String type = event.getEventType().getName();
                if (!type.equals("jdk.ExecutionSample") && !type.equals("jdk.ThreadPark")) { continue; }
                List<RecordedFrame> frames = event.getStackTrace() == null
                        ? List.of() : event.getStackTrace().getFrames();
                if (type.equals("jdk.ExecutionSample")) {
                    samples++;
                    String thread = threadName(event.getThread("sampledThread"));
                    if (thread.length() <= MAX_KEY_CHARS &&
                            (cpuThreads.size() < MAX_GROUPS || cpuThreads.containsKey(thread))) {
                        cpuThreads.merge(thread, 1L, Long::sum);
                    } else {
                        omittedSamples++;
                    }
                    if (!frames.isEmpty()) { leaves.merge(name(frames.getFirst()), 1L, Long::sum); }
                    var seen = new HashSet<String>();
                    for (RecordedFrame frame : frames) {
                        String method = name(frame);
                        if (isQueue(method) && seen.add(method)) { queueStacks.merge(method, 1L, Long::sum); }
                    }
                } else {
                    String site = parkSite(frames);
                    long duration = event.getDuration().toNanos();
                    parkCounts.merge(site, 1L, Long::sum);
                    parkNanos.merge(site, duration, Long::sum);
                    ParkDetail detail = new ParkDetail(threadName(event.getThread()), site, stackSignature(frames));
                    ParkTotals totals = details.get(detail);
                    if (totals == null && details.size() < MAX_GROUPS && detail.fits()) {
                        totals = new ParkTotals();
                        details.put(detail, totals);
                    }
                    (totals == null ? omitted : totals).add(duration);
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
        table(report, "CPU samples by thread (top 30 retained)", cpuThreads, 30);
        if (omittedSamples > 0) {
            report.append("\nThread aggregation limit reached. Samples outside retained groups: ")
                    .append(omittedSamples).append(". Ranking covers retained groups only.\n");
        }
        table(report, "Inclusive queue methods", queueStacks, Integer.MAX_VALUE);
        report.append("\n### Recorded parks by site\n\n| Site | Events | Total milliseconds |\n|---|---:|---:|\n");
        for (var entry : sorted(parkNanos)) {
            report.append("| ").append(cell(entry.getKey())).append(" | ").append(parkCounts.get(entry.getKey()))
                    .append(" | ").append(milliseconds(entry.getValue())).append(" |\n");
        }
        report.append("\n### Recorded parks by thread and stack (top ").append(MAX_DETAIL_ROWS)
                .append(" retained)\n\n");
        if (omitted.events > 0) {
            report.append("Detail aggregation limit reached. Parks outside retained groups: ")
                    .append(omitted.events).append(" (").append(milliseconds(omitted.nanos))
                    .append(" ms). Ranking covers retained groups only. Site totals include all parks.\n\n");
        }
        report.append("| Thread | Site | Events | Total milliseconds | Stack signature (top ")
                .append(MAX_STACK_FRAMES).append(" frames) |\n|---|---|---:|---:|---|\n");
        details.entrySet().stream()
                .sorted(Map.Entry.<ParkDetail, ParkTotals>comparingByValue(
                                Comparator.comparingLong((ParkTotals totals) -> totals.nanos).reversed())
                        .thenComparing(entry -> entry.getKey().thread())
                        .thenComparing(entry -> entry.getKey().site())
                        .thenComparing(entry -> entry.getKey().stack()))
                .limit(MAX_DETAIL_ROWS)
                .forEach(entry -> {
                    ParkDetail detail = entry.getKey();
                    report.append("| ").append(cell(detail.thread())).append(" | ").append(cell(detail.site()))
                            .append(" | ").append(entry.getValue().events).append(" | ")
                            .append(milliseconds(entry.getValue().nanos)).append(" | `")
                            .append(cell(detail.stack())).append("` |\n");
                });
    }

    private static String threadName(RecordedThread thread) {
        if (thread == null || thread.getJavaName() == null || thread.getJavaName().isBlank()) {
            return "<unknown>";
        }
        return thread.getJavaName();
    }

    private static String parkSite(List<RecordedFrame> frames) {
        for (RecordedFrame frame : frames) {
            String method = name(frame);
            if ((isQueue(method) || method.contains("FutureTask."))
                    && !method.endsWith(".acquireLock") && !method.endsWith(".acquireInterruptibly")) {
                return method;
            }
        }
        return "other";
    }

    private static String stackSignature(List<RecordedFrame> frames) {
        if (frames.isEmpty()) { return "<no stack>"; }
        return frames.stream().limit(MAX_STACK_FRAMES).map(SummarizeJfr::name)
                .reduce((left, right) -> left + " <- " + right).orElse("<no stack>");
    }

    private static String cell(String value) {
        return value.replace("\\", "\\\\").replace("|", "\\|").replace('\r', ' ').replace('\n', ' ');
    }
    private static String milliseconds(long nanos) { return String.format(Locale.ROOT, "%.3f", nanos / 1_000_000.0); }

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
        report.append("\n### ").append(title).append("\n\n| Method / thread | Samples |\n|---|---:|\n");
        sorted(counts).stream().limit(limit).forEach(entry -> report.append("| ").append(cell(entry.getKey()))
                .append(" | ").append(entry.getValue()).append(" |\n"));
    }

    private record ParkDetail(String thread, String site, String stack) {
        boolean fits() {
            return (long) thread.length() + site.length() + stack.length() <= MAX_KEY_CHARS;
        }
    }

    private static final class ParkTotals {
        long events, nanos;
        void add(long duration) {
            events++;
            nanos += duration;
        }
    }
}
