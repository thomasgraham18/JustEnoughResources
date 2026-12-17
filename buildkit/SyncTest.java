import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import io.netty.buffer.Unpooled;
import jeresources.compatibility.minecraft.WorldGenScanner;
import jeresources.sync.ClientSnapshot;
import jeresources.sync.ServerSnapshots;
import jeresources.sync.SyncPayload;
import jeresources.sync.SyncSnapshot;
import jeresources.util.DataFiles;
import jeresources.util.LootTableScanner;
import jeresources.util.VillagersHelper;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.trading.VillagerTrade;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunctions;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

/**
 * Checks the server-to-client bundle offline: the server encodes, the client decodes, and the result matches what the
 * jar scan reads. Then feeds the client broken, oversized and out-of-order bundles. Args: the game jar.
 */
public class SyncTest {
    static int failures;

    public static void main(String[] a) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        List<Path> roots = List.of(FileSystems.newFileSystem(Path.of(a[0])).getPath("/"));
        HolderLookup.Provider world = VanillaRegistries.createWorldLookup();

        // ---- round trip: the vanilla data as a server holds it -> bundle -> client decode, compared with the jar scan
        LootTableScanner.Result jars = LootTableScanner.scan(roots, world);
        HolderLookup.Provider reloadable = serverLootRegistries(roots, world);
        // Offline the trade_set registry can't be built with its tags bound ("can't be dereferenced during
        // construction"), so ServerSnapshots can only show here that it survives that: every set is left out and counted.
        long t0 = System.nanoTime();
        SyncSnapshot built = ServerSnapshots.snapshot(reloadable, VanillaRegistries.createReloadableLookup(world), 1);
        long t1 = System.nanoTime();
        check("trade sets that can't be read are left out, not fatal", built.tradeSets().isEmpty() && built.villagerTrades().size() > 0);
        // Tags can't be bound offline either, so the biome tags are left out and counted the same way.
        check("tags that can't be read are left out, not fatal", built.worldGen().biomeTags().isEmpty() && !built.worldGen().placedFeatures().isEmpty());
        // ...and they go in as the server would send them: each trade set's trade ids and each tag's members, resolved
        SyncSnapshot.WorldGen wg = built.worldGen();
        wg = new SyncSnapshot.WorldGen(wg.placedFeatures(), wg.features(), wg.biomes(), resolvedTags(roots, "tags/worldgen/biome",
            List.of("minecraft:is_overworld", "minecraft:is_nether", "minecraft:is_end")), resolvedTags(roots, "tags/block", List.of("c:ores")));
        built = new SyncSnapshot(1, built.lootTables(), built.predicates(), built.itemModifiers(), built.villagerTrades(), resolvedTradeSets(roots), wg);
        byte[] bytes = built.toBytes();
        long t2 = System.nanoTime();
        SyncSnapshot received = SyncSnapshot.fromBytes(1, bytes);
        long t3 = System.nanoTime();
        LootTableScanner.Result decoded = LootTableScanner.decode(received.lootTables(), received.predicates(), received.itemModifiers(), world);
        long t4 = System.nanoTime();
        int jsonBytes = built.toString().length();
        System.out.printf("bundle: %d loot tables, %d predicates, %d item modifiers, %d villager trades, %d trade sets%n",
            built.lootTables().size(), built.predicates().size(), built.itemModifiers().size(), built.villagerTrades().size(), built.tradeSets().size());
        System.out.printf("bundle: %d KiB gzipped; encode %d ms, gzip %d ms, unzip+validate %d ms, decode %d ms%n",
            bytes.length / 1024, ms(t0, t1), ms(t1, t2), ms(t2, t3), ms(t3, t4));
        check("every jar loot table is in the bundle", built.lootTables().size() == jars.tables().size());
        check("predicates and item modifiers go along", !built.predicates().isEmpty());
        check("bundle loot tables decode on the client", decoded.tables().size() == jars.tables().size() && decoded.failed() == 0);
        check("same table ids as the jar scan", decoded.tables().keySet().equals(jars.tables().keySet()));
        check("zombie keeps its pools", decoded.tables().get(lootKey("minecraft:entities/zombie")).pools.size()
            == jars.tables().get(lootKey("minecraft:entities/zombie")).pools.size());

        // a real client has no worldgen/structure registry; exploration-map chests point at structures in it
        HolderLookup.Provider clientLike = HolderLookup.Provider.create(world.listRegistries().filter(r -> !r.key().equals(Registries.STRUCTURE)));
        check("test client really lacks worldgen/structure", clientLike.lookup(Registries.STRUCTURE).isEmpty());
        LootTableScanner.Result onClient = LootTableScanner.decode(received.lootTables(), received.predicates(), received.itemModifiers(), clientLike);
        System.out.println("decoded without the structure registry: " + onClient.tables().size() + ", failed " + onClient.failed() + " " + onClient.failedSample());
        check("every table decodes on a client without the structure registry", onClient.tables().size() == jars.tables().size() && onClient.failed() == 0);
        check("shipwreck_map (exploration map) decodes on that client", onClient.tables().containsKey(lootKey("minecraft:chests/shipwreck_map")));

        VillagersHelper.TradeSource fileTrades = VillagersHelper.fromDataFiles(roots, world);
        VillagersHelper.TradeSource bundleTrades = VillagersHelper.decode(received.villagerTrades(), received.tradeSets(), world);
        System.out.println("trade sets: jar scan " + fileTrades.tradeSetKeys().size() + ", bundle " + bundleTrades.tradeSetKeys().size()
            + "; trades: jar scan " + distinctTrades(fileTrades) + ", bundle " + distinctTrades(bundleTrades));
        check("same trade sets as the jar scan", new HashSet<>(bundleTrades.tradeSetKeys()).equals(new HashSet<>(fileTrades.tradeSetKeys())));
        boolean sameSizes = true;
        for (var key : fileTrades.tradeSetKeys()) sameSizes &= fileTrades.trades(key).size() == bundleTrades.trades(key).size();
        check("each trade set has as many trades as from the jar scan", sameSizes);

        // ---- ores: the server's world-gen registries -> bundle -> scanner, compared with scanning the jar files
        System.out.printf("world-gen: %d placed features, %d features, %d biomes, tags %s%n", received.worldGen().placedFeatures().size(),
            received.worldGen().features().size(), received.worldGen().biomes().size(), received.worldGen().biomeTags().keySet());
        List<String> oresFromJars = describe(WorldGenScanner.collect(roots));
        List<String> oresFromBundle = describe(WorldGenScanner.collect(WorldGenScanner.fromServerData(received.worldGen(), received.lootTables())));
        System.out.println("ores: jar scan " + oresFromJars.size() + ", bundle " + oresFromBundle.size());
        check("bundle has every placed feature and biome of the jars",
            received.worldGen().placedFeatures().size() == WorldGenScanner.readDataRoots(roots).placedFeatures().size()
            && received.worldGen().biomes().size() == WorldGenScanner.readDataRoots(roots).biomes().size());
        check("ores from the bundle match the jar scan (blocks, heights, chances, dimension, biomes)", oresFromBundle.equals(oresFromJars));
        if (!oresFromBundle.equals(oresFromJars)) {
            List<String> onlyJars = new ArrayList<>(oresFromJars); onlyJars.removeAll(oresFromBundle);
            List<String> onlyBundle = new ArrayList<>(oresFromBundle); onlyBundle.removeAll(oresFromJars);
            onlyJars.stream().limit(5).forEach(l -> System.out.println("  only jars:   " + l));
            onlyBundle.stream().limit(5).forEach(l -> System.out.println("  only bundle: " + l));
        }
        check("empty world-gen gives no ores (and the bundle stays authoritative)",
            WorldGenScanner.collect(WorldGenScanner.fromServerData(SyncSnapshot.WorldGen.EMPTY, Map.of())).isEmpty());

        // ---- empty server data: valid, and stays empty (no jar top-up happens in the helpers)
        SyncSnapshot empty = new SyncSnapshot(2, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), SyncSnapshot.WorldGen.EMPTY);
        SyncSnapshot emptyBack = SyncSnapshot.fromBytes(2, empty.toBytes());
        check("empty bundle is valid", emptyBack.entryCount() == 0);
        check("empty bundle decodes to no loot tables",
            LootTableScanner.decode(emptyBack.lootTables(), emptyBack.predicates(), emptyBack.itemModifiers(), world).tables().isEmpty());
        check("empty bundle decodes to no trade sets", VillagersHelper.decode(emptyBack.villagerTrades(), emptyBack.tradeSets(), world).tradeSetKeys().isEmpty());

        // ---- partial failures: the bad entries go, the rest stay
        Map<String, JsonElement> mixed = new LinkedHashMap<>();
        mixed.put("test:good", json("{\"pools\":[{\"rolls\":1,\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"minecraft:diamond\"}]}]}"));
        mixed.put("test:bad_codec", json("{\"pools\":[{\"rolls\":\"lots\"}]}"));
        mixed.put("test:unknown_item", json("{\"pools\":[{\"rolls\":1,\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"othermod:gizmo\"}]}]}"));
        mixed.put("Not A Valid Id", json("{}"));
        Map<String, JsonElement> trades = new LinkedHashMap<>(received.villagerTrades());
        trades.put("test:broken_trade", json("{\"wants\":42}"));
        Map<String, List<String>> sets = new LinkedHashMap<>(received.tradeSets());
        sets.put("test:set", List.of("test:broken_trade", "test:missing_trade", received.villagerTrades().keySet().iterator().next()));
        SyncSnapshot partial = SyncSnapshot.fromBytes(3, new SyncSnapshot(3, mixed, Map.of(), Map.of(), trades, sets, SyncSnapshot.WorldGen.EMPTY).toBytes());
        LootTableScanner.Result partialLoot = LootTableScanner.decode(partial.lootTables(), partial.predicates(), partial.itemModifiers(), world);
        check("partial: good loot table kept", partialLoot.tables().containsKey(lootKey("test:good")));
        check("partial: 3 bad loot tables skipped and counted", partialLoot.tables().size() == 1 && partialLoot.failed() == 3);
        VillagersHelper.TradeSource partialTrades = VillagersHelper.decode(partial.villagerTrades(), partial.tradeSets(), world);
        check("partial: broken and missing trades left out of their set, the good one kept",
            partialTrades.trades(ResourceKey.create(Registries.TRADE_SET, Identifier.parse("test:set"))).size() == 1);
        check("partial: other trade sets unaffected", partialTrades.tradeSetKeys().size() == bundleTrades.tradeSetKeys().size() + 1);

        // ---- malformed bundles are rejected as a whole
        rejects("random bytes", new byte[]{1, 2, 3, 4, 5});
        rejects("truncated gzip", Arrays.copyOf(bytes, bytes.length / 2));
        rejects("gzip of non-JSON", gzip("this is not json {".getBytes(StandardCharsets.UTF_8)));
        rejects("gzip of a JSON array", gzip("[1,2,3]".getBytes(StandardCharsets.UTF_8)));
        rejects("section that is not an object", gzip("{\"loot_table\":[1]}".getBytes(StandardCharsets.UTF_8)));
        rejects("trade set that is not a list", gzip("{\"trade_set\":{\"a:b\":\"c:d\"}}".getBytes(StandardCharsets.UTF_8)));
        rejects("feature that is not an object", gzip("{\"worldgen/placed_feature\":{\"a:b\":\"x\"}}".getBytes(StandardCharsets.UTF_8)));
        rejects("tag with a non-id entry", gzip("{\"tags/block\":{\"c:ores\":[1]}}".getBytes(StandardCharsets.UTF_8)));
        rejects("trade set with a non-id entry", gzip("{\"trade_set\":{\"a:b\":[{\"x\":1}]}}".getBytes(StandardCharsets.UTF_8)));
        rejects("deeply nested JSON", gzip(("{\"loot_table\":{\"a:b\":" + "[".repeat(100_000) + "]".repeat(100_000) + "}}").getBytes(StandardCharsets.UTF_8)));

        // ---- size limits
        rejects("compressed bundle over the limit", new byte[SyncSnapshot.MAX_COMPRESSED_BYTES + 1]);
        long tb = System.nanoTime();
        byte[] bomb = bomb(SyncSnapshot.MAX_JSON_BYTES + 1024 * 1024);
        System.out.println("decompression bomb: " + bomb.length / 1024 + " KiB expanding to over " + SyncSnapshot.MAX_JSON_BYTES / (1024 * 1024) + " MiB");
        rejects("decompression bomb", bomb);
        System.out.println("  (bomb built and rejected in " + ms(tb, System.nanoTime()) + " ms)");
        StringBuilder many = new StringBuilder("{\"loot_table\":{");
        for (int i = 0; i <= SyncSnapshot.MAX_ENTRIES; i++) many.append(i == 0 ? "" : ",").append("\"a:t").append(i).append("\":0");
        rejects("too many entries", gzip(many.append("}}").toString().getBytes(StandardCharsets.UTF_8)));

        // ---- the payload codec
        SyncPayload sent = new SyncPayload(SyncSnapshot.PROTOCOL, 42, bytes);
        SyncPayload back = roundTrip(sent);
        check("payload round trip keeps protocol, generation and bytes", back.protocol() == SyncSnapshot.PROTOCOL && back.generation() == 42 && Arrays.equals(back.data(), bytes));
        SyncPayload future = roundTrip(new SyncPayload(99, 43, new byte[]{9, 9, 9}));
        check("payload of another protocol is read without its data", future.protocol() == 99 && future.data().length == 0);
        FriendlyByteBuf lying = new FriendlyByteBuf(Unpooled.buffer());
        lying.writeVarInt(SyncSnapshot.PROTOCOL);
        lying.writeLong(44);
        lying.writeVarInt(Integer.MAX_VALUE); // claims a 2 GiB array; must be refused before any allocation
        check("payload claiming an oversized array is refused", throwsOn(() -> SyncPayload.CODEC.decode(lying)));

        // ---- what the client keeps
        ClientSnapshot.clear();
        check("nothing accepted before any bundle", ClientSnapshot.get() == null);
        ClientSnapshot.receive(new SyncPayload(SyncSnapshot.PROTOCOL, 5, bytes));
        check("valid bundle accepted", ClientSnapshot.get() != null && ClientSnapshot.get().generation() == 5);
        ClientSnapshot.receive(new SyncPayload(SyncSnapshot.PROTOCOL, 9, new byte[]{1, 2, 3}));
        check("invalid bundle does not replace the accepted one", ClientSnapshot.get().generation() == 5);
        ClientSnapshot.receive(new SyncPayload(99, 10, bytes));
        check("wrong protocol does not replace the accepted one", ClientSnapshot.get().generation() == 5);
        ClientSnapshot.receive(new SyncPayload(SyncSnapshot.PROTOCOL, 3, empty.toBytes()));
        check("older bundle does not replace a newer one", ClientSnapshot.get().generation() == 5);
        ClientSnapshot.receive(new SyncPayload(SyncSnapshot.PROTOCOL, 7, empty.toBytes()));
        check("newer bundle replaces it, even when empty", ClientSnapshot.get().generation() == 7 && ClientSnapshot.get().entryCount() == 0);
        ClientSnapshot.clear();
        check("disconnect forgets it", ClientSnapshot.get() == null);
        ClientSnapshot.receive(new SyncPayload(SyncSnapshot.PROTOCOL, 1, bytes));
        check("next server's bundle is accepted from scratch, whatever its generation", ClientSnapshot.get() != null && ClientSnapshot.get().generation() == 1);

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    /**
     * The loot registries as a server holds them: loaded from the data files into registries that refer to each other,
     * then joined with the world registries the way ReloadableServerRegistries does.
     */
    static HolderLookup.Provider serverLootRegistries(List<Path> roots, HolderLookup.Provider world) throws Exception {
        Map<String, JsonElement> tables = new LinkedHashMap<>(), predicateJson = new LinkedHashMap<>(), modifierJson = new LinkedHashMap<>();
        for (Path root : roots) {
            DataFiles.forEachNamespace(root, (dir, ns) -> {
                DataFiles.loadDir(dir.resolve("loot_table"), ns, tables::put, id -> {});
                DataFiles.loadDir(dir.resolve("predicate"), ns, predicateJson::put, id -> {});
                DataFiles.loadDir(dir.resolve("item_modifier"), ns, modifierJson::put, id -> {});
            });
        }
        MappedRegistry<LootTable> lootRegistry = new MappedRegistry<>(Registries.LOOT_TABLE, Lifecycle.experimental());
        MappedRegistry<LootItemCondition> predicates = new MappedRegistry<>(Registries.PREDICATE, Lifecycle.experimental());
        MappedRegistry<LootItemFunction> modifiers = new MappedRegistry<>(Registries.ITEM_MODIFIER, Lifecycle.experimental());
        Map<ResourceKey<? extends Registry<?>>, HolderGetter<?>> loading = Map.of(
            Registries.LOOT_TABLE, lootRegistry.createRegistrationLookup(),
            Registries.PREDICATE, predicates.createRegistrationLookup(),
            Registries.ITEM_MODIFIER, modifiers.createRegistrationLookup());
        HolderGetter.Provider lookups = new HolderGetter.Provider() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> Optional<? extends HolderGetter<T>> lookup(ResourceKey<? extends Registry<? extends T>> key) {
                HolderGetter<?> getter = loading.get(key);
                return getter != null ? Optional.of((HolderGetter<T>) getter) : world.lookup(key);
            }
        };
        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, lookups);
        register(predicates, LootItemCondition.DIRECT_CODEC, predicateJson, ops);
        register(modifiers, LootItemFunctions.DIRECT_CODEC, modifierJson, ops);
        register(lootRegistry, LootTable.DIRECT_CODEC, tables, ops);
        return HolderLookup.Provider.create(Stream.concat(world.listRegistries(),
            Stream.of(lootRegistry.freeze(), predicates.freeze(), modifiers.freeze())));
    }

    static <T> void register(MappedRegistry<T> registry, Codec<T> codec, Map<String, JsonElement> json, RegistryOps<JsonElement> ops) {
        json.forEach((id, element) -> codec.parse(ops, element).ifSuccess(value ->
            registry.register(ResourceKey.create(registry.key(), Identifier.parse(id)), value, RegistrationInfo.BUILT_IN)));
    }

    /** Each vanilla trade set's trade ids, with #tags expanded, as the server's registry would list them. */
    static Map<String, List<String>> resolvedTradeSets(List<Path> roots) throws Exception {
        Map<String, JsonElement> sets = new LinkedHashMap<>();
        Map<String, List<String>> tags = new HashMap<>();
        for (Path root : roots) {
            DataFiles.forEachNamespace(root, (dir, ns) -> {
                DataFiles.loadDir(dir.resolve("trade_set"), ns, sets::put, id -> {});
                DataFiles.loadDir(dir.resolve("tags/villager_trade"), ns, (id, j) -> DataFiles.mergeTag(tags, id, j), id -> {});
            });
        }
        Map<String, List<String>> out = new LinkedHashMap<>();
        sets.forEach((id, set) -> {
            Set<String> ids = new LinkedHashSet<>();
            JsonElement trades = set.getAsJsonObject().get("trades");
            List<JsonElement> entries = new ArrayList<>();
            if (trades.isJsonArray()) trades.getAsJsonArray().forEach(entries::add); else entries.add(trades);
            entries.forEach(e -> expand(e.getAsString(), tags, ids, new HashSet<>()));
            out.put(id, new ArrayList<>(ids));
        });
        return out;
    }

    /** The members of each named tag, #tags expanded, as the server's registry would list them. */
    static Map<String, List<String>> resolvedTags(List<Path> roots, String dir, List<String> names) throws Exception {
        Map<String, List<String>> tags = new HashMap<>();
        for (Path root : roots) {
            DataFiles.forEachNamespace(root, (d, ns) -> DataFiles.loadDir(d.resolve(dir), ns, (id, j) -> DataFiles.mergeTag(tags, id, j), id -> {}));
        }
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (String name : names) {
            if (!tags.containsKey(name)) continue;
            Set<String> ids = new LinkedHashSet<>();
            expand("#" + name, tags, ids, new HashSet<>());
            out.put(name, new ArrayList<>(ids));
        }
        return out;
    }

    static void expand(String entry, Map<String, List<String>> tags, Set<String> out, Set<String> seen) {
        if (!entry.startsWith("#")) { out.add(Identifier.parse(entry).toString()); return; }
        String tag = Identifier.parse(entry.substring(1)).toString();
        if (seen.add(tag)) tags.getOrDefault(tag, List.of()).forEach(v -> expand(v, tags, out, seen));
    }

    /** One sorted line per ore graph, with its full distribution, so two scans can be compared exactly. */
    static List<String> describe(List<WorldGenScanner.FoundOre> ores) {
        List<String> out = new ArrayList<>();
        for (WorldGenScanner.FoundOre o : ores) {
            out.add(o.sourceFeature() + " " + o.blocks().stream().map(b -> BuiltInRegistries.BLOCK.getKey(b).toString()).toList()
                + " " + Arrays.toString(o.distribution()) + " " + o.restriction());
        }
        Collections.sort(out);
        return out;
    }

    static int distinctTrades(VillagersHelper.TradeSource source) {
        Set<VillagerTrade> all = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var key : source.tradeSetKeys()) all.addAll(source.trades(key));
        return all.size();
    }

    static SyncPayload roundTrip(SyncPayload payload) {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        SyncPayload.CODEC.encode(buf, payload);
        return SyncPayload.CODEC.decode(buf);
    }

    static byte[] bomb(long size) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (OutputStream gz = new GZIPOutputStream(out)) {
            gz.write("{\"loot_table\":{\"a:b\":\"".getBytes(StandardCharsets.UTF_8));
            byte[] chunk = new byte[1024 * 1024];
            Arrays.fill(chunk, (byte) 'x');
            for (long written = 0; written < size; written += chunk.length) gz.write(chunk);
            gz.write("\"}}".getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    static byte[] gzip(byte[] data) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (OutputStream gz = new GZIPOutputStream(out)) { gz.write(data); }
        return out.toByteArray();
    }

    static void rejects(String what, byte[] data) {
        try {
            SyncSnapshot.fromBytes(0, data);
            check("rejects " + what, false);
        } catch (SyncSnapshot.InvalidSnapshotException e) {
            check("rejects " + what + " (" + shorten(e.getMessage()) + ")", true);
        } catch (Throwable t) {
            check("rejects " + what + " cleanly, but threw " + t, false);
        }
    }

    static boolean throwsOn(Runnable r) {
        try { r.run(); return false; } catch (RuntimeException e) { System.out.println("  refused with: " + shorten(e.toString())); return true; }
    }

    static String shorten(String s) {
        return s.length() > 110 ? s.substring(0, 110) + "..." : s;
    }

    static JsonElement json(String s) { return JsonParser.parseString(s); }

    static ResourceKey<LootTable> lootKey(String id) { return ResourceKey.create(Registries.LOOT_TABLE, Identifier.parse(id)); }

    static long ms(long from, long to) { return (to - from) / 1000000; }

    static void check(String what, boolean ok) {
        if (!ok) failures++;
        System.out.println((ok ? "PASS " : "FAIL ") + what);
    }
}
