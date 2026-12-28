package io.github.xuminghai1.concurrent.tools;

import static io.github.xuminghai1.concurrent.tools.Evidence.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

final class CountChecks {
    private CountChecks() {}

    private static Path copy(Path src, Path parent, String id) throws IOException {
        Path dest = Files.createDirectory(parent.resolve(id));
        try (var paths = Files.list(src)) {
            for (var p : paths.toList()) Files.copy(p, dest.resolve(p.getFileName()));
        }
        return dest;
    }

    static void run(Path source, Path cases) throws Exception {
        Files.createDirectory(cases);
        record Case(String name, String calls, String total, boolean valid) {}
        for (var test : List.of(
                new Case("above-double-precision", "70368744177665", "9007199254741120", true),
                new Case("near-long-limit", "72057594037927935", "9223372036854775680", true),
                new Case("off-by-one", "72057594037927935", "9223372036854775681", false),
                new Case("product-overflow", "72057594037927936", "9223372036854775807", false),
                new Case("sum-overflow", "9223372036854775807", "9223372036854775807", false))) {
            Path dir = copy(source, cases, test.name);
            try (var files = Files.list(dir)) {
                for (Path path : files.toList()) {
                    var lines = Files.readAllLines(path);
                    boolean oracle = path.getFileName().toString().startsWith("oracle-");
                    for (int i = oracle ? 0 : 1; i < lines.size(); i++) {
                        String[] fields = lines.get(i).split("\t");
                        if (oracle) fields[3] = test.calls;
                        else { fields[5] = "64"; fields[6] = test.total; }
                        lines.set(i, String.join("\t", fields));
                    }
                    Files.write(path, lines);
                }
            }
            if (test.valid) Counts.verify(dir);
            else {
                try { Counts.verify(dir); throw new AssertionError(test.name); }
                catch (IllegalArgumentException e) {
                    require("Independent total mismatch".equals(e.getMessage()), "Unexpected arithmetic failure");
                }
            }
        }
        for (String name : List.of("orphan", "extra-counts", "extra-oracle", "unknown", "nested", "wrong-id",
                "extra-column", "header", "oracle-extra-row", "oracle-extra-column", "blank-row", "missing-field", "fractional", "overflow")) {
            Path dir = copy(source, cases, name);
            boolean oracle = name.startsWith("oracle") || name.equals("orphan") || name.equals("extra-oracle");
            Path path;
            try (var files = Files.list(dir)) {
                path = files.filter(f -> f.getFileName().toString().startsWith(oracle ? "oracle-" : "counts-")).findFirst().orElseThrow();
            }
            var lines = Files.readAllLines(path);
            String suffix = "-" + UUID.randomUUID() + ".tsv";
            switch (name) {
                case "orphan" -> Files.copy(path, dir.resolve("oracle-999999999" + suffix));
                case "extra-counts" -> Files.copy(path, dir.resolve("counts-999999999" + suffix));
                case "extra-oracle" -> Files.copy(path, dir.resolve("oracle-" + path.getFileName().toString().split("-")[1] + suffix));
                case "unknown" -> Files.createFile(dir.resolve("foreign.tsv"));
                case "nested" -> Files.createDirectory(dir.resolve("nested"));
                case "wrong-id" -> lines.set(1, lines.get(1).replace(lines.get(1).split("\t")[2], "Zm9yZWlnbg=="));
                case "extra-column" -> lines.set(1, lines.get(1) + "\textra");
                case "oracle-extra-column" -> lines.set(0, lines.getFirst() + "\textra");
                case "header" -> lines.set(0, lines.getFirst().replace("allOps", "foreign"));
                case "oracle-extra-row" -> lines.add("99\tMEASUREMENT\t0\t1");
                case "blank-row" -> lines.add("");
                case "missing-field" -> lines.set(1, lines.get(1).substring(0, lines.get(1).lastIndexOf('\t')));
                case "fractional" -> lines.set(1, "1.0" + lines.get(1).substring(1));
                case "overflow" -> lines.set(1, "9223372036854775808" + lines.get(1).substring(1));
                default -> throw new AssertionError(name);
            }
            Files.write(path, lines);
            String expected = switch (name) {
                case "orphan", "extra-counts" -> "Wrong fork or oracle count";
                case "extra-oracle" -> "Duplicate oracle";
                case "unknown", "nested" -> "Unexpected entry";
                case "wrong-id" -> "Wrong benchmark ID";
                case "extra-column", "oracle-extra-column", "missing-field" -> "Wrong TSV field count";
                case "header" -> "Wrong TSV header";
                case "oracle-extra-row" -> "Wrong oracle row count";
                case "blank-row" -> "Wrong TSV row count";
                case "fractional" -> "Invalid integer";
                case "overflow" -> "For input string";
                default -> throw new AssertionError(name);
            };
            try { Counts.verify(dir); throw new AssertionError(name); }
            catch (IllegalArgumentException e) {
                require(e.getMessage().startsWith(expected), "Unexpected " + name + " failure: " + e);
            }
        }
    }
}
