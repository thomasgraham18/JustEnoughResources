package jeresources.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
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
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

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
        Map<Identifier, JsonElement> tableJson = new LinkedHashMap<>();
        Map<Identifier, JsonElement> predicateJson = new LinkedHashMap<>();
        Map<Identifier, JsonElement> modifierJson = new LinkedHashMap<>();
        Failures failures = new Failures();
        for (Path root : roots) {
            try {
                Path data = root.resolve("data");
                if (!Files.isDirectory(data)) continue;
                try (Stream<Path> namespaces = Files.list(data)) {
                    for (Path nsDir : namespaces.toList()) {
                        String ns = fileName(nsDir);
                        loadDir(nsDir.resolve("loot_table"), ns, tableJson, failures);
                        loadDir(nsDir.resolve("predicate"), ns, predicateJson, failures);
                        loadDir(nsDir.resolve("item_modifier"), ns, modifierJson, failures);
                    }
                }
            } catch (Exception e) {
                LogHelper.debug("Could not read loot tables from {}: {}", root, e.getMessage());
            }
        }

        // Loot tables, predicates and item modifiers can refer to each other by id, so all three are decoded against
        // registries that hand out a reference for any id and are filled in afterwards, as the game's own loader does.
        MappedRegistry<LootTable> tableRegistry = new MappedRegistry<>(Registries.LOOT_TABLE, Lifecycle.experimental());
        MappedRegistry<LootItemCondition> predicateRegistry = new MappedRegistry<>(Registries.PREDICATE, Lifecycle.experimental());
        MappedRegistry<LootItemFunction> modifierRegistry = new MappedRegistry<>(Registries.ITEM_MODIFIER, Lifecycle.experimental());
        Map<ResourceKey<? extends Registry<?>>, HolderGetter<?>> loading = Map.of(
            Registries.LOOT_TABLE, tableRegistry.createRegistrationLookup(),
            Registries.PREDICATE, predicateRegistry.createRegistrationLookup(),
            Registries.ITEM_MODIFIER, modifierRegistry.createRegistrationLookup());
        HolderGetter.Provider lookups = new HolderGetter.Provider() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> Optional<? extends HolderGetter<T>> lookup(ResourceKey<? extends Registry<? extends T>> key) {
                HolderGetter<?> getter = loading.get(key);
                return getter != null ? Optional.of((HolderGetter<T>) getter) : registries.lookup(key);
            }
        };
        RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, lookups);

        decodeInto(predicateRegistry, LootItemCondition.DIRECT_CODEC, predicateJson, ops, failures);
        decodeInto(modifierRegistry, LootItemFunctions.DIRECT_CODEC, modifierJson, ops, failures);
        Map<ResourceKey<LootTable>, LootTable> tables = decodeInto(tableRegistry, LootTable.DIRECT_CODEC, tableJson, ops, failures);
        return new Result(Collections.unmodifiableMap(tables), failures.count, failures.sample);
    }

    private static <T> Map<ResourceKey<T>, T> decodeInto(MappedRegistry<T> registry, Codec<T> codec, Map<Identifier, JsonElement> json,
                                                         RegistryOps<JsonElement> ops, Failures failures) {
        Map<ResourceKey<T>, T> decoded = new LinkedHashMap<>();
        for (var e : json.entrySet()) {
            try {
                var result = codec.parse(ops, e.getValue());
                if (result.isSuccess()) {
                    ResourceKey<T> key = ResourceKey.create(registry.key(), e.getKey());
                    T value = result.getOrThrow();
                    registry.register(key, value, RegistrationInfo.BUILT_IN);
                    decoded.put(key, value);
                    continue;
                }
            } catch (RuntimeException ignored) {
                // a broken file must not stop the rest
            }
            failures.add(e.getKey().toString());
        }
        return decoded;
    }

    private static void loadDir(Path dir, String ns, Map<Identifier, JsonElement> out, Failures failures) throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".json")).sorted().toList()) {
                String rel = dir.relativize(file).toString().replace('\\', '/');
                Identifier id = Identifier.tryBuild(ns, rel.substring(0, rel.length() - ".json".length()));
                if (id == null) continue;
                try (Reader reader = Files.newBufferedReader(file)) {
                    out.put(id, JsonParser.parseReader(reader));
                } catch (Exception e) {
                    out.remove(id); // the game would reject this file too, so it does not fall back to an earlier one
                    failures.add(id.toString());
                }
            }
        }
    }

    private static final class Failures {
        int count;
        final List<String> sample = new ArrayList<>();

        void add(String id) {
            count++;
            if (sample.size() < LOGGED_FAILURES) sample.add(id);
        }
    }

    private static String fileName(Path p) {
        String name = p.getFileName().toString();
        return name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
    }
}
