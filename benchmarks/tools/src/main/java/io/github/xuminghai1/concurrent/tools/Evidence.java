package io.github.xuminghai1.concurrent.tools;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipFile;

final class Evidence {
    static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT)
            .disableHtmlEscaping().serializeNulls().setPrettyPrinting().create();

    private Evidence() {}

    static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    static String hash(Path file) throws IOException {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var in = new DigestInputStream(Files.newInputStream(file), digest)) {
                in.transferTo(OutputStream.nullOutputStream());
            }
            return HexFormat.of().withUpperCase().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static JsonObject obj(Object... fields) {
        var result = new JsonObject();
        for (int i = 0; i < fields.length; i += 2) {
            Object v = fields[i + 1];
            result.add((String) fields[i], v instanceof JsonElement e ? e : JSON.toJsonTree(v));
        }
        return result;
    }

    static JsonObject read(Path file) throws IOException {
        var result = JSON.fromJson(Files.readString(file), JsonObject.class);
        require(result != null, "Missing JSON object: " + file);
        return result;
    }

    static JsonArray array(JsonObject o, String key) {
        require(o.has(key) && o.get(key).isJsonArray(), "Expected JSON array: " + key);
        return o.getAsJsonArray(key);
    }

    static JsonArray results(Path dir) throws IOException {
        var data = JSON.fromJson(Files.readString(dir.resolve("results.json")), JsonArray.class);
        require(data != null && !data.isEmpty(), "Missing JMH results");
        for (var r : data) text(r.getAsJsonObject(), "benchmark");
        return data;
    }

    static void save(Path path, JsonElement data) throws IOException {
        Files.writeString(path, JSON.toJson(data) + "\n", StandardOpenOption.CREATE_NEW);
    }

    static Path newDirectory(Path path) throws IOException {
        Files.createDirectories(path.getParent());
        return Files.createDirectory(path);
    }

    static String text(JsonObject o, String name) {
        var v = o.get(name);
        require(v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()
                && !v.getAsString().isBlank(), "Missing or invalid string " + name);
        return v.getAsString();
    }

    static double number(JsonElement v) {
        require(v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber()
                && Double.isFinite(v.getAsDouble()), "Expected a finite JSON number");
        return v.getAsDouble();
    }

    static long integer(JsonObject o, String name) {
        var v = o.get(name);
        number(v);
        return v.getAsBigDecimal().longValueExact();
    }

    static JsonObject binding(Path path) throws IOException {
        return obj("Path", path.toString(), "Hash", hash(path));
    }

    static JsonArray inventory(Path dir, Path relativeTo, boolean recursive) throws IOException {
        var files = new JsonArray();
        try (var paths = Files.walk(dir, recursive ? Integer.MAX_VALUE : 1)) {
            for (Path p : paths.filter(Files::isRegularFile).sorted().toList()) {
                String name = p.getFileName().toString();
                if (name.equals("manifest.json") || name.equals("comparison.json")) continue;
                files.add(relativeTo == null ? binding(p)
                        : obj("path", relativeTo.relativize(p).toString(), "sha256", hash(p)));
            }
        }
        return files;
    }

    // Historical manifests may contain absolute Windows paths even after a copy to Unix.
    static String leaf(String path) {
        String normalized = path.replace('\\', '/');
        return normalized.substring(normalized.lastIndexOf('/') + 1);
    }

    static Path inside(Path root, String relative) {
        // Reject parent components even when Windows would consider a sibling with
        // different casing to be the same directory. Evidence can move between OSes.
        String name = relative.replace('\\', '/');
        for (String part : name.split("/", -1)) {
            require(!part.isBlank() && !part.equals(".") && !part.equals("..") && !part.contains(":"),
                    "Invalid evidence path: " + relative);
        }
        return root.resolve(name);
    }

    static void restore(QueueTool.Options args) throws IOException {
        String id = args.required("experiment");
        require(id.matches("[a-zA-Z0-9_-]+"), "Invalid experiment ID");
        Path index = args.path("manifest", QueueTool.REPO.resolve("docs/baselines/archive-manifest.json"));
        var manifest = read(index);
        require(integer(manifest, "schemaVersion") == 1, "Unsupported archive format");
        var topics = manifest.getAsJsonArray("experiments").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(e -> id.equals(text(e, "id"))).toList();
        require(topics.size() == 1, "Unknown experiment: " + id);
        Path archive;
        if (args.has("archive")) archive = args.input("archive");
        else {
            String name = text(manifest, "archiveFile");
            require(name.matches("[a-zA-Z0-9_-]+\\.zip"), "Invalid archive name");
            archive = QueueTool.REPO.resolve("work/archives").resolve(name.substring(0, name.length() - 4)).resolve(name);
        }
        require(Files.isRegularFile(archive), "Archive unavailable. Supply -Archive with the path to the ZIP file.");
        Path dest = args.path("destination", QueueTool.REPO.resolve("work/restored-evidence").resolve(id));
        require(!Files.exists(dest), "Destination must be new");
        require(hash(archive).equalsIgnoreCase(text(manifest, "archiveSha256")), "Archive SHA-256 mismatch");
        String prefix = "docs/baselines/" + id + "/";
        var files = manifest.getAsJsonArray("files").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(e -> text(e, "path").startsWith(prefix)).toList();
        require(files.size() == integer(topics.getFirst(), "files"), "File count mismatch");
        Set<String> targets = new HashSet<>();
        try (var zip = new ZipFile(archive.toFile())) {
            for (var f : files) {
                String path = text(f, "path");
                Path target = inside(dest, path.substring(prefix.length()));
                var entry = zip.getEntry(path);
                require(targets.add(target.toString().toLowerCase(Locale.ROOT)) && entry != null
                        && !entry.isDirectory() && entry.getSize() == integer(f, "bytes"), "Invalid entry: " + path);
            }
            newDirectory(dest);
            for (var f : files) {
                String path = text(f, "path");
                Path target = inside(dest, path.substring(prefix.length()));
                Files.createDirectories(target.getParent());
                try (var input = zip.getInputStream(zip.getEntry(path))) {
                    Files.copy(input, target);
                }
                require(hash(target).equalsIgnoreCase(text(f, "sha256")), "Restored file mismatch: " + path);
            }
        }
        System.out.println("Verified " + files.size() + " files in " + dest);
    }
}
