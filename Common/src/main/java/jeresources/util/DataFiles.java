package jeresources.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Reads the JSON data files (data/&lt;namespace&gt;/...) in the game jar and mod jars, for the scanners that build
 * JER's data from them: ores, villager trades and loot tables. Ids are "namespace:path/without/extension".
 */
public final class DataFiles {
    private DataFiles() {}

    public interface JsonSink {
        void accept(String id, JsonElement json);
    }

    public interface NamespaceVisitor {
        void visit(Path namespaceDir, String namespace) throws IOException;
    }

    /** Calls the visitor for every data/&lt;namespace&gt; folder in the root. Does nothing if the root has no data folder. */
    public static void forEachNamespace(Path root, NamespaceVisitor visitor) throws IOException {
        Path data = root.resolve("data");
        if (!Files.isDirectory(data)) return;
        try (Stream<Path> namespaces = Files.list(data)) {
            for (Path nsDir : namespaces.toList()) {
                visitor.visit(nsDir, fileName(nsDir));
            }
        }
    }

    /**
     * Reads every .json file under dir, in path order, and hands it to the sink with its id.
     * A file that can't be read, parsed or taken by the sink goes to onUnreadable instead; the rest carry on.
     */
    public static void loadDir(Path dir, String namespace, JsonSink sink, Consumer<String> onUnreadable) throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".json")).sorted().toList()) {
                String rel = dir.relativize(file).toString().replace('\\', '/');
                String id = namespace + ":" + rel.substring(0, rel.length() - ".json".length());
                try (Reader reader = Files.newBufferedReader(file)) {
                    sink.accept(id, JsonParser.parseReader(reader));
                } catch (Exception e) {
                    onUnreadable.accept(id);
                }
            }
        }
    }

    /** Adds a tag file's values to the tag, clearing it first if the file says "replace": true, as the game does. */
    public static void mergeTag(Map<String, List<String>> tags, String id, JsonElement json) {
        if (!json.isJsonObject()) return;
        JsonObject obj = json.getAsJsonObject();
        List<String> values = tags.computeIfAbsent(id, k -> new ArrayList<>());
        if (obj.has("replace") && obj.get("replace").getAsBoolean()) values.clear();
        if (obj.has("values")) {
            for (JsonElement v : obj.getAsJsonArray("values")) {
                values.add(v.isJsonObject() ? v.getAsJsonObject().get("id").getAsString() : v.getAsString());
            }
        }
    }

    private static String fileName(Path p) {
        String name = p.getFileName().toString();
        return name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
    }
}
