package jeresources.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import jeresources.entry.VillagerEntry;
import jeresources.entry.WanderingTraderEntry;
import jeresources.platform.Services;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.trading.TradeSet;
import net.minecraft.world.item.trading.VillagerTrade;
import net.minecraft.world.level.block.state.BlockState;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Stream;

public class VillagersHelper {
    private static final String WANDERING_TRADER_PREFIX = "wandering_trader";

    /**
     * Where trade sets come from. In singleplayer the integrated server has the real registries. On a dedicated
     * server the trade_set and villager_trade registries are not synced to the client, so the trades are read from
     * the data files in the game jar and every mod jar instead.
     */
    public interface TradeSource {
        /** The trades of a trade set, or null if the set does not exist. */
        List<VillagerTrade> trades(ResourceKey<TradeSet> tradeSet);

        Collection<ResourceKey<TradeSet>> tradeSetKeys();
    }

    public static void initRegistry(jeresources.registry.VillagerRegistry reg) {
        TradeSource source = findTradeSource();
        if (source == null) return;

        int professions = 0;
        for (VillagerProfession profession : BuiltInRegistries.VILLAGER_PROFESSION) {
            try {
                Map<Integer, List<VillagerTrade>> tradesByLevel = getTrades(profession, source);
                if (tradesByLevel.isEmpty()) continue;
                reg.addVillagerEntry(new VillagerEntry(profession, tradesByLevel));
                professions++;
            } catch (Exception e) {
                LogHelper.warn("Failed loading villager trades for {}: {}", profession.name().getString(), e.toString());
            }
        }
        try {
            List<VillagerTrade> wanderingTrades = getWanderingTrades(source);
            if (!wanderingTrades.isEmpty()) reg.addVillagerEntry(new WanderingTraderEntry(wanderingTrades));
        } catch (Exception e) {
            LogHelper.warn("Failed loading wandering trader trades: {}", e.toString());
        }
        LogHelper.info("Loaded villager trades for {} professions", professions);
    }

    private static TradeSource findTradeSource() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getSingleplayerServer() != null) {
            TradeSource source = fromProvider(mc.getSingleplayerServer().registryAccess());
            if (source != null) return source;
        }
        if (mc.level == null) {
            LogHelper.warn("No level loaded, skipping villager trades");
            return null;
        }
        HolderLookup.Provider clientRegistries = mc.level.registryAccess();
        TradeSource source = fromProvider(clientRegistries);
        if (source != null) return source;
        try {
            source = fromDataFiles(Services.PLATFORM.getDataRoots(), clientRegistries);
        } catch (Exception e) {
            LogHelper.warn("Could not read villager trades from data files, skipping the villager tab: {}", e.toString());
            return null;
        }
        if (source.tradeSetKeys().isEmpty()) {
            LogHelper.warn("No villager trade data found, skipping the villager tab");
            return null;
        }
        return source;
    }

    /** Uses real trade_set/villager_trade registries, if the provider has them. */
    public static TradeSource fromProvider(HolderLookup.Provider provider) {
        Optional<? extends HolderLookup.RegistryLookup<TradeSet>> lookup = provider.lookup(Registries.TRADE_SET);
        if (lookup.isEmpty()) return null;
        HolderLookup.RegistryLookup<TradeSet> tradeSets = lookup.get();
        List<ResourceKey<TradeSet>> keys = tradeSets.listElementIds().toList();
        if (keys.isEmpty()) return null;
        return new TradeSource() {
            @Override
            public List<VillagerTrade> trades(ResourceKey<TradeSet> key) {
                return tradeSets.get(key).map(h -> h.value().trades().stream().map(Holder::value).toList()).orElse(null);
            }

            @Override
            public Collection<ResourceKey<TradeSet>> tradeSetKeys() {
                return keys;
            }
        };
    }

    // ------------------------------------------------------------------ reading the data files

    /**
     * Reads data/&lt;ns&gt;/villager_trade, data/&lt;ns&gt;/trade_set and data/&lt;ns&gt;/tags/villager_trade from each root.
     * Later roots override earlier ones, like datapacks. Trades are decoded with the game's own codec; the
     * trade_set "trades" field (a tag, an id or a list of ids) is resolved here so no villager_trade registry is needed.
     */
    public static TradeSource fromDataFiles(List<Path> roots, HolderLookup.Provider registries) {
        Map<Identifier, JsonElement> tradeJson = new LinkedHashMap<>();
        Map<Identifier, JsonElement> tradeSetJson = new LinkedHashMap<>();
        Map<Identifier, List<String>> tags = new HashMap<>();
        for (Path root : roots) {
            try {
                Path data = root.resolve("data");
                if (!Files.isDirectory(data)) continue;
                try (Stream<Path> namespaces = Files.list(data)) {
                    for (Path nsDir : namespaces.toList()) {
                        String ns = fileName(nsDir);
                        loadDir(nsDir.resolve("villager_trade"), ns, tradeJson::put);
                        loadDir(nsDir.resolve("trade_set"), ns, tradeSetJson::put);
                        loadDir(nsDir.resolve("tags/villager_trade"), ns, (id, json) -> mergeTag(tags, id, json));
                    }
                }
            } catch (Exception e) {
                LogHelper.debug("Could not read villager trades from {}: {}", root, e.getMessage());
            }
        }

        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, registries);
        Map<Identifier, VillagerTrade> trades = new HashMap<>();
        int failed = 0;
        for (var e : tradeJson.entrySet()) {
            var result = VillagerTrade.CODEC.parse(ops, e.getValue());
            if (result.isSuccess()) {
                trades.put(e.getKey(), result.getOrThrow());
            } else {
                failed++;
                LogHelper.debug("Skipping villager trade {}: {}", e.getKey(), result.error().map(err -> err.message()).orElse("?"));
            }
        }
        if (failed > 0) LogHelper.info("Skipped {} villager trades that could not be decoded on the client", failed);

        Map<ResourceKey<TradeSet>, List<VillagerTrade>> sets = new LinkedHashMap<>();
        for (var e : tradeSetJson.entrySet()) {
            List<VillagerTrade> list = new ArrayList<>();
            for (Identifier id : tradeIds(e.getValue(), tags)) {
                VillagerTrade trade = trades.get(id);
                if (trade != null) list.add(trade);
            }
            sets.put(ResourceKey.create(Registries.TRADE_SET, e.getKey()), list);
        }
        return new TradeSource() {
            @Override
            public List<VillagerTrade> trades(ResourceKey<TradeSet> key) {
                return sets.get(key);
            }

            @Override
            public Collection<ResourceKey<TradeSet>> tradeSetKeys() {
                return sets.keySet();
            }
        };
    }

    /** The trade ids a trade_set's "trades" field names, in order and without duplicates. */
    private static Set<Identifier> tradeIds(JsonElement tradeSet, Map<Identifier, List<String>> tags) {
        Set<Identifier> out = new LinkedHashSet<>();
        if (!tradeSet.isJsonObject()) return out;
        JsonElement trades = tradeSet.getAsJsonObject().get("trades");
        if (trades == null) return out;
        if (trades.isJsonArray()) {
            for (JsonElement v : trades.getAsJsonArray()) addEntry(v.getAsString(), tags, out, new HashSet<>());
        } else {
            addEntry(trades.getAsString(), tags, out, new HashSet<>());
        }
        return out;
    }

    private static void addEntry(String entry, Map<Identifier, List<String>> tags, Set<Identifier> out, Set<Identifier> seenTags) {
        if (entry.startsWith("#")) {
            Identifier tag = Identifier.tryParse(entry.substring(1));
            if (tag == null || !seenTags.add(tag)) return;
            for (String v : tags.getOrDefault(tag, List.of())) addEntry(v, tags, out, seenTags);
        } else {
            Identifier id = Identifier.tryParse(entry);
            if (id != null) out.add(id);
        }
    }

    private interface JsonSink {
        void accept(Identifier id, JsonElement json);
    }

    private static void loadDir(Path dir, String ns, JsonSink sink) throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".json")).sorted().toList()) {
                String rel = dir.relativize(file).toString().replace('\\', '/');
                Identifier id = Identifier.tryBuild(ns, rel.substring(0, rel.length() - ".json".length()));
                if (id == null) continue;
                try (Reader reader = Files.newBufferedReader(file)) {
                    sink.accept(id, JsonParser.parseReader(reader));
                } catch (Exception e) {
                    LogHelper.debug("Skipping unreadable villager trade file {}: {}", file, e.getMessage());
                }
            }
        }
    }

    private static void mergeTag(Map<Identifier, List<String>> tags, Identifier id, JsonElement json) {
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

    // ------------------------------------------------------------------ professions

    public static Map<Integer, List<VillagerTrade>> getTrades(VillagerProfession profession, TradeSource source) {
        Map<Integer, List<VillagerTrade>> result = new HashMap<>();
        for (var entry : profession.tradeSetsByLevel().int2ObjectEntrySet()) {
            List<VillagerTrade> trades = source.trades(entry.getValue());
            if (trades != null && !trades.isEmpty()) {
                result.put(entry.getIntKey(), trades);
            }
        }
        return result;
    }

    /** Every trade in the trade sets named wandering_trader/..., such as minecraft:wandering_trader/common. */
    public static List<VillagerTrade> getWanderingTrades(TradeSource source) {
        Set<VillagerTrade> trades = new LinkedHashSet<>();
        source.tradeSetKeys().stream()
                .filter(key -> key.identifier().getPath().startsWith(WANDERING_TRADER_PREFIX))
                .sorted(Comparator.comparing(key -> key.identifier().toString()))
                .forEach(key -> {
                    List<VillagerTrade> list = source.trades(key);
                    if (list != null) trades.addAll(list);
                });
        return new ArrayList<>(trades);
    }

    public static Set<BlockState> getPoiBlocks(PoiType poiType) {
        return poiType.matchingStates();
    }

    public static Set<BlockState> getPoiBlocks(Predicate<Holder<PoiType>> heldJobSite) {
        return getPoiBlocks(BuiltInRegistries.POINT_OF_INTEREST_TYPE.listElements().filter(heldJobSite).findFirst().get().value());
    }
}
