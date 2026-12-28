package io.github.xuminghai1.concurrent.tools;

import static io.github.xuminghai1.concurrent.tools.Evidence.*;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Pattern;

/** Checks exact iteration counters independently of rounded throughput scores. */
record Counts(long all, long measured) {
    private static final Pattern NAME = Pattern.compile("(counts|oracle)-([1-9][0-9]*)-"
            + "[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\\.tsv");
    private static final String HEADER = "iteration\ttype\tbenchmarkIdBase64\tthreads\topsPerInvocation\tmeasuredOps\tallOps";

    private static long value(String field) {
        require(field.matches("0|[1-9][0-9]*"), "Invalid integer: " + field);
        return Long.parseLong(field);
    }

    private static List<String> rows(Path file, int size) throws IOException {
        var lines = Files.readAllLines(file);
        require(lines.size() == size, "Wrong TSV row count");
        for (int i = 0; i < size; i++) {
            // Earlier TSV fixtures written by Export-Csv quote every column.
            var values = fields(lines.get(i), 7);
            for (int j = 0; j < values.length; j++) {
                String field = values[j];
                if (field.length() >= 2 && field.startsWith("\"") && field.endsWith("\"")) {
                    values[j] = field.substring(1, field.length() - 1);
                }
            }
            lines.set(i, String.join("\t", values));
        }
        require(HEADER.equals(lines.getFirst()), "Wrong TSV header");
        return lines.subList(1, size);
    }

    private static String[] fields(String line, int n) {
        String[] fields = line.split("\t", -1);
        require(fields.length == n, "Wrong TSV field count");
        return fields;
    }

    private static String benchmarkId(String[] row) {
        return new String(Base64.getDecoder().decode(row[2]), StandardCharsets.UTF_8);
    }

    static Counts readSingle(Path dir, long pid, String id, int producers, int warmups, int iterations) throws IOException {
        Path file;
        try (var paths = Files.list(dir)) {
            var entries = paths.toList();
            require(entries.size() == 1, "Expected one counts file");
            file = entries.getFirst();
        }
        String name = file.getFileName().toString();
        require(NAME.matcher(name).matches() && name.startsWith("counts-" + pid + "-"), "Wrong fork ID");
        long all = 0, measured = 0;
        int i = 0;
        for (String line : rows(file, 1 + warmups + iterations)) {
            String[] row = fields(line, 7);
            boolean warmup = i < warmups;
            long m = value(row[5]), a = value(row[6]);
            require(benchmarkId(row).equals(id) && value(row[0]) == ++i && row[1].equals(warmup ? "WARMUP" : "MEASUREMENT")
                    && value(row[3]) == producers && value(row[4]) == 64 && a >= m && m > 0
                    && a % 64 == 0 && m % 64 == 0, "Invalid completion counts");
            all = Math.addExact(all, a);
            if (!warmup) measured = Math.addExact(measured, m);
        }
        return new Counts(all, measured);
    }

    static void verify(Path dir) throws IOException {
        var forks = new HashMap<String, Path>();
        var calls = new HashMap<String, Long>();
        try (var paths = Files.list(dir)) {
            for (Path path : paths.toList()) {
                var match = NAME.matcher(path.getFileName().toString());
                require(Files.isRegularFile(path) && match.matches(), "Unexpected entry: " + path);
                String pid = match.group(2);
                if (match.group(1).equals("counts")) {
                    require(forks.put(pid, path) == null, "Duplicate PID");
                } else {
                    var lines = Files.readAllLines(path);
                    require(lines.size() == 1, "Wrong oracle row count");
                    var row = fields(lines.getFirst(), 4);
                    long i = value(row[0]), t = value(row[2]), count = value(row[3]);
                    require(i >= 1 && i <= 3 && t < 2 && count > 0 && row[1].equals(i == 1 ? "WARMUP" : "MEASUREMENT"),
                            "Invalid oracle");
                    require(calls.put(pid + "/" + i + "/" + t, count) == null, "Duplicate oracle");
                }
            }
        }
        require(forks.size() == 2 && calls.size() == 12, "Wrong fork or oracle count");
        for (var fork : forks.entrySet()) {
            int i = 0;
            for (String line : rows(fork.getValue(), 4)) {
                var row = fields(line, 7);
                require(benchmarkId(row).equals(QueueTool.PACKAGE + "IterationCountsForkFixture.batch-Throughput"), "Wrong benchmark ID");
                require(value(row[0]) == ++i && row[1].equals(i == 1 ? "WARMUP" : "MEASUREMENT")
                        && value(row[3]) == 2 && value(row[4]) == 64, "Wrong callback metadata");
                String key = fork.getKey() + "/" + i + "/";
                require(calls.containsKey(key + 0) && calls.containsKey(key + 1), "Missing thread or orphan PID");
                var sum = BigInteger.valueOf(calls.get(key + 0)).add(BigInteger.valueOf(calls.get(key + 1)));
                long all = value(row[6]), measured = value(row[5]);
                require(sum.shiftLeft(6).equals(BigInteger.valueOf(all)), "Independent total mismatch");
                require(measured > 0 && measured <= all && measured % 64 == 0, "Measured count mismatch");
            }
        }
    }
}
