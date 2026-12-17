package jeresources.util;

import com.google.gson.JsonElement;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.functions.LootItemFunction;
import net.minecraft.world.level.storage.loot.functions.LootItemFunctions;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

/**
 * Reads the loot tables from the game jar and every mod jar (data/&lt;ns&gt;/loot_table, plus the predicate and
 * item_modifier files they refer to) and decodes them with the game's own codecs.
 * Used on a dedicated server, where these registries live only on the server and never reach the client.
 * Later roots override earlier ones, like datapacks do. A file that can't be read or decoded is skipped on its own.
 * <p>
 * Limits: loot tables changed only on the server (datapacks, KubeJS) are not seen.
 */
public class LootTableScanner {
    private static final int LOGGED_FAILURES = 5;

    public record Result(Map<ResourceKey<LootTable>, LootTable> tables, int failed, List<String> failedSample) {}

    public static Result scan(List<Path> roots, HolderLookup.Provider registries) {
        Map<String, JsonElement> tableJson = new LinkedHashMap<>();
        Map<String, JsonElement> predicateJson = new LinkedHashMap<>();
        Map<String, JsonElement> modifierJson = new LinkedHashMap<>();
        Failures failures = new Failures();
        for (Path root : roots) {
            try {
                DataFiles.forEachNamespace(root, (nsDir, ns) -> {
                    loadDir(nsDir.resolve("loot_table"), ns, tableJson, failures);
                    loadDir(nsDir.resolve("predicate"), ns, predicateJson, failures);
                    loadDir(nsDir.resolve("item_modifier"), ns, modifierJson, failures);
                });
            } catch (Exception e) {
                LogHelper.debug("Could not read loot tables from {}: {}", root, e.getMessage());
            }
        }

        return decode(tableJson, predicateJson, modifierJson, registries, failures);
    }

    /**
     * Decodes loot tables, predicates and item modifiers given as JSON by id, whether they came from the jars or from
     * the server. An entry that fails to decode is skipped and counted; the rest are kept.
     */
    public static Result decode(Map<String, JsonElement> tableJson, Map<String, JsonElement> predicateJson,
                                Map<String, JsonElement> modifierJson, HolderLookup.Provider registries) {
        return decode(tableJson, predicateJson, modifierJson, registries, new Failures());
    }

    private static Result decode(Map<String, JsonElement> tableJson, Map<String, JsonElement> predicateJson,
                                 Map<String, JsonElement> modifierJson, HolderLookup.Provider registries, Failures failures) {
        // Loot tables, predicates and item modifiers can refer to each other by id, so all three are decoded against
        // registries that hand out a reference for any id and are filled in afterwards, as the game's own loader does.
        MappedRegistry<LootTable> tableRegistry = new MappedRegistry<>(Registries.LOOT_TABLE, Lifecycle.experimental());
        MappedRegistry<LootItemCondition> predicateRegistry = new MappedRegistry<>(Registries.PREDICATE, Lifecycle.experimental());
        MappedRegistry<LootItemFunction> modifierRegistry = new MappedRegistry<>(Registries.ITEM_MODIFIER, Lifecycle.experimental());
        Map<ResourceKey<? extends Registry<?>>, HolderGetter<?>> loading = Map.of(
            Registries.LOOT_TABLE, tableRegistry.createRegistrationLookup(),
            Registries.PREDICATE, predicateRegistry.createRegistrationLookup(),
            Registries.ITEM_MODIFIER, modifierRegistry.createRegistrationLookup());
        // Some registries live only on the server and never reach the client, such as worldgen/structure, which
        // exploration maps point at (shipwreck_map, underwater_ruin_*). Ids and tags in those are accepted as
        // unbound references: JER shows the map item, never the structure, so nothing reads them.
        Map<ResourceKey<? extends Registry<?>>, HolderGetter<?>> serverOnly = new HashMap<>();
        HolderGetter.Provider lookups = new HolderGetter.Provider() {
            @Override
            @SuppressWarnings({"unchecked", "rawtypes"})
            public <T> Optional<? extends HolderGetter<T>> lookup(ResourceKey<? extends Registry<? extends T>> key) {
                HolderGetter<?> getter = loading.get(key);
                if (getter != null) return Optional.of((HolderGetter<T>) getter);
                Optional<? extends HolderGetter<T>> known = registries.lookup(key);
                if (known.isPresent()) return known;
                return Optional.of((HolderGetter<T>) serverOnly.computeIfAbsent(key,
                    k -> new MappedRegistry(k, Lifecycle.experimental()).createRegistrationLookup()));
            }
        };
        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, lookups);

        decodeInto(predicateRegistry, LootItemCondition.DIRECT_CODEC, predicateJson, ops, failures);
        decodeInto(modifierRegistry, LootItemFunctions.DIRECT_CODEC, modifierJson, ops, failures);
        Map<ResourceKey<LootTable>, LootTable> tables = decodeInto(tableRegistry, LootTable.DIRECT_CODEC, tableJson, ops, failures);
        return new Result(Collections.unmodifiableMap(tables), failures.count, failures.sample);
    }

    private static <T> Map<ResourceKey<T>, T> decodeInto(MappedRegistry<T> registry, Codec<T> codec, Map<String, JsonElement> json,
                                                         RegistryOps<JsonElement> ops, Failures failures) {
        Map<ResourceKey<T>, T> decoded = new LinkedHashMap<>();
        for (var e : json.entrySet()) {
            Identifier id = Identifier.tryParse(e.getKey());
            try {
                var result = id == null ? null : codec.parse(ops, e.getValue());
                if (result != null && result.isSuccess()) {
                    ResourceKey<T> key = ResourceKey.create(registry.key(), id);
                    T value = result.getOrThrow();
                    registry.register(key, value, RegistrationInfo.BUILT_IN);
                    decoded.put(key, value);
                    continue;
                }
            } catch (RuntimeException ignored) {
                // a broken file must not stop the rest
            }
            failures.add(e.getKey());
        }
        return decoded;
    }

    private static void loadDir(Path dir, String ns, Map<String, JsonElement> out, Failures failures) throws IOException {
        DataFiles.loadDir(dir, ns, out::put, id -> {
            out.remove(id); // the game would reject this file too, so it does not fall back to an earlier one
            failures.add(id);
        });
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
