package jeresources.sync;

import com.google.gson.JsonElement;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import jeresources.util.LogHelper;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.trading.TradeSet;
import net.minecraft.world.item.trading.VillagerTrade;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.functions.LootItemFunctions;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;

import java.io.IOException;
import java.util.*;

/**
 * Builds the bundle the server sends to JER clients. It is built, serialized and gzipped once per data generation
 * and the same bytes go to every player; a datapack reload (/reload) makes a new generation.
 * Server side only: nothing here touches client or JEI classes.
 */
public final class ServerSnapshots {
    private static final int LOGGED_FAILURES = 5;

    public record Bundle(long generation, byte[] data) {}

    private static Object builtFor;
    private static Bundle bundle;
    private static long nextGeneration = new Random().nextLong() & 0x7fffffffffffL; // differs between server runs

    private ServerSnapshots() {}

    /** The current bundle, built on first use after a start or reload. Null if it could not be built. */
    public static synchronized Bundle get(MinecraftServer server) {
        // reloadableRegistries() is replaced on every datapack reload, so it marks the data generation
        Object generationMarker = server.reloadableRegistries();
        if (bundle == null || builtFor != generationMarker) {
            builtFor = generationMarker;
            bundle = build(server, ++nextGeneration);
        }
        return bundle;
    }

    /** Drops the cached bundle, e.g. when the server stops. */
    public static synchronized void clear() {
        builtFor = null;
        bundle = null;
    }

    private static Bundle build(MinecraftServer server, long generation) {
        long start = System.nanoTime();
        try {
            SyncSnapshot snapshot = snapshot(server.reloadableRegistries().lookup(), server.registryAccess(), generation);
            byte[] data = snapshot.toBytes();
            LogHelper.info("Built JER sync bundle {}: {} loot tables, {} villager trades, {} trade sets, {} KiB gzipped, in {} ms",
                generation, snapshot.lootTables().size(), snapshot.villagerTrades().size(), snapshot.tradeSets().size(),
                data.length / 1024, (System.nanoTime() - start) / 1000000);
            if (data.length > SyncSnapshot.MAX_COMPRESSED_BYTES) {
                LogHelper.warn("JER sync bundle is {} bytes, over the {} byte limit; clients will read the jars instead", data.length, SyncSnapshot.MAX_COMPRESSED_BYTES);
                return null;
            }
            return new Bundle(generation, data);
        } catch (IOException | RuntimeException e) {
            LogHelper.warn("Could not build the JER sync bundle; clients will read the jars instead: {}", e.toString());
            return null;
        }
    }

    /** Encodes the server's loot tables, predicates, item modifiers, villager trades and trade sets. */
    public static SyncSnapshot snapshot(HolderLookup.Provider reloadable, HolderLookup.Provider worldRegistries, long generation) {
        RegistryOps<JsonElement> lootOps = RegistryOps.create(JsonOps.INSTANCE, reloadable);
        RegistryOps<JsonElement> worldOps = RegistryOps.create(JsonOps.INSTANCE, worldRegistries);
        Failures failures = new Failures();
        Map<String, JsonElement> lootTables = encodeAll(reloadable, Registries.LOOT_TABLE, LootTable.DIRECT_CODEC, lootOps, failures);
        Map<String, JsonElement> predicates = encodeAll(reloadable, Registries.PREDICATE, LootItemCondition.DIRECT_CODEC, lootOps, failures);
        Map<String, JsonElement> itemModifiers = encodeAll(reloadable, Registries.ITEM_MODIFIER, LootItemFunctions.DIRECT_CODEC, lootOps, failures);
        Map<String, JsonElement> villagerTrades = encodeAll(worldRegistries, Registries.VILLAGER_TRADE, VillagerTrade.CODEC, worldOps, failures);

        // trade sets go with their trades already resolved, so the client needs no villager_trade tags
        Map<String, List<String>> tradeSets = new LinkedHashMap<>();
        worldRegistries.lookup(Registries.TRADE_SET).ifPresent(lookup -> lookup.listElements().forEach(set -> {
            List<String> ids = new ArrayList<>();
            try {
                for (Holder<VillagerTrade> trade : set.value().trades()) {
                    trade.unwrapKey().ifPresentOrElse(key -> ids.add(key.identifier().toString()),
                        () -> failures.add(set.key().identifier() + " (unnamed trade)"));
                }
                tradeSets.put(set.key().identifier().toString(), ids);
            } catch (RuntimeException e) {
                failures.add(set.key().identifier().toString());
            }
        }));
        if (failures.count > 0) {
            LogHelper.warn("Left {} entries out of the JER sync bundle because they could not be encoded, such as {}", failures.count, failures.sample);
        }
        return new SyncSnapshot(generation, lootTables, predicates, itemModifiers, villagerTrades, tradeSets);
    }

    private static <T> Map<String, JsonElement> encodeAll(HolderLookup.Provider registries, ResourceKey<? extends Registry<? extends T>> registry,
                                                          Codec<T> codec, RegistryOps<JsonElement> ops, Failures failures) {
        Map<String, JsonElement> out = new LinkedHashMap<>();
        Optional<? extends HolderLookup.RegistryLookup<T>> lookup = registries.lookup(registry);
        if (lookup.isEmpty()) return out;
        lookup.get().listElements().forEach(holder -> {
            String id = holder.key().identifier().toString();
            try {
                var result = codec.encodeStart(ops, holder.value());
                if (result.isSuccess()) {
                    out.put(id, result.getOrThrow());
                    return;
                }
            } catch (RuntimeException ignored) {
                // one entry that can't be encoded must not stop the rest
            }
            failures.add(id);
        });
        return out;
    }

    private static final class Failures {
        int count;
        final List<String> sample = new ArrayList<>();

        void add(String id) {
            count++;
            if (sample.size() < LOGGED_FAILURES) sample.add(id);
        }
    }
}
