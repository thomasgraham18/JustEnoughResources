package jeresources.util;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.ReloadableServerRegistries;
import net.minecraft.world.level.storage.loot.LootTable;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Looks up loot tables by key, from the integrated server's registries or from a map of scanned tables.
 * Callers don't need to know which.
 */
public class LootTableFetcher {
    private final ReloadableServerRegistries.Holder reloadableServerRegistries;
    private final Map<ResourceKey<LootTable>, LootTable> tables;

    /** No loot tables available: every lookup returns {@link LootTable#EMPTY}. */
    public LootTableFetcher() {
        this(null, null);
    }

    public LootTableFetcher(ReloadableServerRegistries.Holder reloadableServerRegistries) {
        this(reloadableServerRegistries, null);
    }

    public LootTableFetcher(Map<ResourceKey<LootTable>, LootTable> tables) {
        this(null, tables);
    }

    private LootTableFetcher(ReloadableServerRegistries.Holder reloadableServerRegistries, Map<ResourceKey<LootTable>, LootTable> tables) {
        this.reloadableServerRegistries = reloadableServerRegistries;
        this.tables = tables;
    }

    public LootTable getLootTable(ResourceKey<LootTable> lootTableKey) {
        if (reloadableServerRegistries != null) {
            return reloadableServerRegistries.getLootTable(lootTableKey);
        }
        if (tables != null) {
            return tables.getOrDefault(lootTableKey, LootTable.EMPTY);
        }
        return LootTable.EMPTY;
    }

    /** Every loot table this fetcher knows, or an empty list if it can't tell. */
    public Collection<ResourceKey<LootTable>> knownKeys() {
        if (reloadableServerRegistries != null) {
            return reloadableServerRegistries.lookup().lookup(Registries.LOOT_TABLE)
                .map(lookup -> lookup.listElementIds().toList())
                .orElse(List.of());
        }
        if (tables != null) {
            return tables.keySet();
        }
        return List.of();
    }
}
