package jeresources.sync;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The server's loot and trade data, as sent to clients that have JER. Entries are kept as the JSON the game's own
 * codecs read, so the client decodes them exactly like the files it scans from the jars.
 * <p>
 * Wire form: gzipped JSON. Received data is untrusted: {@link #fromBytes} enforces size and entry limits and
 * rejects anything malformed as a whole.
 */
public record SyncSnapshot(
    long generation,
    Map<String, JsonElement> lootTables,
    Map<String, JsonElement> predicates,
    Map<String, JsonElement> itemModifiers,
    Map<String, JsonElement> villagerTrades,
    Map<String, List<String>> tradeSets) {

    /** Wire format version. Independent of the mod version: change it only when the format changes. */
    public static final int PROTOCOL = 1;
    public static final int MAX_COMPRESSED_BYTES = 32 * 1024 * 1024;
    public static final int MAX_JSON_BYTES = 256 * 1024 * 1024;
    public static final int MAX_ENTRIES = 500_000;

    private static final String LOOT_TABLE = "loot_table", PREDICATE = "predicate", ITEM_MODIFIER = "item_modifier",
        VILLAGER_TRADE = "villager_trade", TRADE_SET = "trade_set";

    public SyncSnapshot {
        lootTables = Collections.unmodifiableMap(new LinkedHashMap<>(lootTables));
        predicates = Collections.unmodifiableMap(new LinkedHashMap<>(predicates));
        itemModifiers = Collections.unmodifiableMap(new LinkedHashMap<>(itemModifiers));
        villagerTrades = Collections.unmodifiableMap(new LinkedHashMap<>(villagerTrades));
        Map<String, List<String>> sets = new LinkedHashMap<>();
        tradeSets.forEach((k, v) -> sets.put(k, List.copyOf(v)));
        tradeSets = Collections.unmodifiableMap(sets);
    }

    public int entryCount() {
        return lootTables.size() + predicates.size() + itemModifiers.size() + villagerTrades.size() + tradeSets.size();
    }

    public byte[] toBytes() throws IOException {
        JsonObject root = new JsonObject();
        root.add(LOOT_TABLE, toObject(lootTables));
        root.add(PREDICATE, toObject(predicates));
        root.add(ITEM_MODIFIER, toObject(itemModifiers));
        root.add(VILLAGER_TRADE, toObject(villagerTrades));
        JsonObject sets = new JsonObject();
        tradeSets.forEach((id, trades) -> {
            JsonArray array = new JsonArray();
            trades.forEach(array::add);
            sets.add(id, array);
        });
        root.add(TRADE_SET, sets);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (Writer writer = new OutputStreamWriter(new GZIPOutputStream(out), StandardCharsets.UTF_8)) {
            writer.write(root.toString());
        }
        return out.toByteArray();
    }

    /** Reads a received bundle. Throws {@link InvalidSnapshotException} for anything oversized or malformed. */
    public static SyncSnapshot fromBytes(long generation, byte[] gzipped) throws InvalidSnapshotException {
        if (gzipped.length > MAX_COMPRESSED_BYTES) {
            throw new InvalidSnapshotException("compressed bundle is " + gzipped.length + " bytes, over the limit of " + MAX_COMPRESSED_BYTES);
        }
        JsonElement parsed;
        try (JsonReader reader = new JsonReader(new InputStreamReader(
                new LimitedInputStream(new GZIPInputStream(new ByteArrayInputStream(gzipped)), MAX_JSON_BYTES), StandardCharsets.UTF_8))) {
            parsed = JsonParser.parseReader(reader);
        } catch (InvalidSnapshotException e) {
            throw e;
        } catch (Exception e) {
            throw new InvalidSnapshotException("unreadable bundle: " + e);
        }
        if (!parsed.isJsonObject()) throw new InvalidSnapshotException("bundle is not a JSON object");
        JsonObject root = parsed.getAsJsonObject();
        int[] entries = {0};
        Map<String, JsonElement> lootTables = readEntries(root, LOOT_TABLE, entries);
        Map<String, JsonElement> predicates = readEntries(root, PREDICATE, entries);
        Map<String, JsonElement> itemModifiers = readEntries(root, ITEM_MODIFIER, entries);
        Map<String, JsonElement> villagerTrades = readEntries(root, VILLAGER_TRADE, entries);
        Map<String, List<String>> tradeSets = new LinkedHashMap<>();
        for (var e : readEntries(root, TRADE_SET, entries).entrySet()) {
            if (!e.getValue().isJsonArray()) throw new InvalidSnapshotException("trade set " + e.getKey() + " is not a list");
            List<String> trades = new ArrayList<>();
            for (JsonElement v : e.getValue().getAsJsonArray()) {
                if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()) throw new InvalidSnapshotException("trade set " + e.getKey() + " has a non-id entry");
                if (++entries[0] > MAX_ENTRIES) throw new InvalidSnapshotException("more than " + MAX_ENTRIES + " entries");
                trades.add(v.getAsString());
            }
            tradeSets.put(e.getKey(), trades);
        }
        return new SyncSnapshot(generation, lootTables, predicates, itemModifiers, villagerTrades, tradeSets);
    }

    private static Map<String, JsonElement> readEntries(JsonObject root, String section, int[] entries) throws InvalidSnapshotException {
        JsonElement element = root.get(section);
        if (element == null) return Map.of();
        if (!element.isJsonObject()) throw new InvalidSnapshotException(section + " is not a JSON object");
        Map<String, JsonElement> out = new LinkedHashMap<>();
        for (var e : element.getAsJsonObject().entrySet()) {
            if (++entries[0] > MAX_ENTRIES) throw new InvalidSnapshotException("more than " + MAX_ENTRIES + " entries");
            out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    private static JsonObject toObject(Map<String, JsonElement> entries) {
        JsonObject object = new JsonObject();
        entries.forEach(object::add);
        return object;
    }

    public static class InvalidSnapshotException extends IOException {
        public InvalidSnapshotException(String message) {
            super(message);
        }
    }

    /** Stops reading once more than the limit has come out of the decompressor, so a small bundle can't expand without bound. */
    private static class LimitedInputStream extends FilterInputStream {
        private final long limit;
        private long read;

        LimitedInputStream(InputStream in, long limit) {
            super(in);
            this.limit = limit;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) count(1);
            return b;
        }

        @Override
        public int read(byte[] buffer, int off, int len) throws IOException {
            int n = super.read(buffer, off, len);
            if (n > 0) count(n);
            return n;
        }

        private void count(int n) throws InvalidSnapshotException {
            read += n;
            if (read > limit) throw new InvalidSnapshotException("bundle expands to more than " + limit + " bytes");
        }
    }
}
