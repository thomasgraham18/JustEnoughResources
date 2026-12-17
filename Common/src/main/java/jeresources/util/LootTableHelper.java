package jeresources.util;

import jeresources.api.drop.LootDrop;
import jeresources.compatibility.CompatBase;
import jeresources.config.Settings;
import jeresources.platform.Services;
import jeresources.sync.ClientSnapshot;
import jeresources.sync.SyncSnapshot;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.DynamicLoot;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.entries.LootPoolEntryContainer;
import net.minecraft.world.level.storage.loot.entries.SingleEntryContainerBase;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;

import java.util.*;
import java.util.function.Supplier;

public class LootTableHelper {
    private static final Map<DyeColor, ResourceKey<LootTable>> sheepColors = new HashMap<>();

    static {
        for (DyeColor color : DyeColor.values()) {
            sheepColors.put(color, BuiltInLootTables.SHEAR_DYED_SHEEP.pick(color));
        }
    }

    public static List<LootPool> getPools(LootTable table) {
        return Services.PLATFORM.getLootTableHelper().getPools(table);
    }

    public static List<LootPoolEntryContainer> getLootEntries(LootPool pool) {
        return Services.PLATFORM.getLootTableHelper().getLootEntries(pool);
    }

    public static List<LootItemCondition> getLootConditions(LootPool pool) {
        return Services.PLATFORM.getLootTableHelper().getLootConditions(pool);
    }

    public static List<LootDrop> toDrops(LootTable table) {
        List<LootDrop> drops = new ArrayList<>();

        final LootTableFetcher lootTableFetcher = getLootTableFetcher();

        getPools(table).forEach(
            pool -> {
                final float totalWeight = getLootEntries(pool).stream()
                    .filter(entry -> entry instanceof SingleEntryContainerBase).map(entry -> (SingleEntryContainerBase) entry)
                    .mapToInt(entry -> entry.weight).sum();
                final List<LootItemCondition> poolConditions = getLootConditions(pool);
                getLootEntries(pool).stream()
                    .filter(entry -> entry instanceof LootItem).map(entry -> (LootItem) entry)
                    .map(entry -> new LootDrop(entry.item.value(), entry.weight / totalWeight, entry.condition, entry.modifier))
                    .map(drop -> drop.addLootConditions(poolConditions))
                    .forEach(drops::add);

                getLootEntries(pool).stream()
                    .filter(entry -> entry instanceof DynamicLoot).map(entry -> (DynamicLoot) entry)
                    .map(entry -> toDrops(lootTableFetcher.getLootTable(ResourceKey.create(Registries.LOOT_TABLE, entry.name)))).forEach(drops::addAll);
            }
        );

        drops.removeIf(Objects::isNull);
        return drops;
    }

    public static List<LootDrop> toDrops(ResourceKey<LootTable> lootTableKey) {
        return toDrops(getLootTableFetcher().getLootTable(lootTableKey));
    }

    /** Every chests/... loot table the game and mods have; the hand-typed vanilla list if none can be listed. */
    public static List<ResourceKey<LootTable>> getAllChestLootTablesResourceKeys() {
        List<ResourceKey<LootTable>> found = getLootTableFetcher().knownKeys().stream()
            .filter(key -> key.identifier().getPath().startsWith("chests/"))
            .sorted(Comparator.comparing((ResourceKey<LootTable> key) -> !key.identifier().getNamespace().equals("minecraft"))
                .thenComparing(key -> key.identifier().toString()))
            .toList();
        return found.isEmpty() ? getVanillaChestLootTablesResourceKeys() : found;
    }

    private static List<ResourceKey<LootTable>> getVanillaChestLootTablesResourceKeys() {
        ArrayList<ResourceKey<LootTable>> chestTables = new ArrayList<>();

        chestTables.add(BuiltInLootTables.END_CITY_TREASURE);
        chestTables.add(BuiltInLootTables.SIMPLE_DUNGEON);
        chestTables.add(BuiltInLootTables.VILLAGE_WEAPONSMITH);
        chestTables.add(BuiltInLootTables.VILLAGE_TOOLSMITH);
        chestTables.add(BuiltInLootTables.VILLAGE_ARMORER);
        chestTables.add(BuiltInLootTables.VILLAGE_CARTOGRAPHER);
        chestTables.add(BuiltInLootTables.VILLAGE_MASON);
        chestTables.add(BuiltInLootTables.VILLAGE_SHEPHERD);
        chestTables.add(BuiltInLootTables.VILLAGE_BUTCHER);
        chestTables.add(BuiltInLootTables.VILLAGE_FLETCHER);
        chestTables.add(BuiltInLootTables.VILLAGE_FISHER);
        chestTables.add(BuiltInLootTables.VILLAGE_TANNERY);
        chestTables.add(BuiltInLootTables.VILLAGE_TEMPLE);
        chestTables.add(BuiltInLootTables.VILLAGE_DESERT_HOUSE);
        chestTables.add(BuiltInLootTables.VILLAGE_PLAINS_HOUSE);
        chestTables.add(BuiltInLootTables.VILLAGE_TAIGA_HOUSE);
        chestTables.add(BuiltInLootTables.VILLAGE_SNOWY_HOUSE);
        chestTables.add(BuiltInLootTables.VILLAGE_SAVANNA_HOUSE);
        chestTables.add(BuiltInLootTables.ABANDONED_MINESHAFT);
        chestTables.add(BuiltInLootTables.NETHER_BRIDGE);
        chestTables.add(BuiltInLootTables.STRONGHOLD_LIBRARY);
        chestTables.add(BuiltInLootTables.STRONGHOLD_CROSSING);
        chestTables.add(BuiltInLootTables.STRONGHOLD_CORRIDOR);
        chestTables.add(BuiltInLootTables.DESERT_PYRAMID);
        chestTables.add(BuiltInLootTables.JUNGLE_TEMPLE);
        chestTables.add(BuiltInLootTables.IGLOO_CHEST);
        chestTables.add(BuiltInLootTables.WOODLAND_MANSION);
        chestTables.add(BuiltInLootTables.UNDERWATER_RUIN_SMALL);
        chestTables.add(BuiltInLootTables.UNDERWATER_RUIN_BIG);
        chestTables.add(BuiltInLootTables.BURIED_TREASURE);
        chestTables.add(BuiltInLootTables.SHIPWRECK_MAP);
        chestTables.add(BuiltInLootTables.SHIPWRECK_SUPPLY);
        chestTables.add(BuiltInLootTables.SHIPWRECK_TREASURE);
        chestTables.add(BuiltInLootTables.PILLAGER_OUTPOST);
        chestTables.add(BuiltInLootTables.BASTION_TREASURE);
        chestTables.add(BuiltInLootTables.BASTION_OTHER);
        chestTables.add(BuiltInLootTables.BASTION_BRIDGE);
        chestTables.add(BuiltInLootTables.BASTION_HOGLIN_STABLE);
        chestTables.add(BuiltInLootTables.RUINED_PORTAL);
        chestTables.add(BuiltInLootTables.ANCIENT_CITY);
        chestTables.add(BuiltInLootTables.ANCIENT_CITY_ICE_BOX);

        return chestTables;
    }

    public static Map<ResourceKey<LootTable>, Supplier<LivingEntity>> getAllMobLootTables() {
        MobTableBuilder mobTableBuilder = new MobTableBuilder();

        for (Map.Entry<DyeColor, ResourceKey<LootTable>> entry : sheepColors.entrySet()) {
            ResourceKey<LootTable> lootTableList = entry.getValue();
            DyeColor dyeColor = entry.getKey();
            mobTableBuilder.addSheep(lootTableList, EntityTypes.SHEEP, dyeColor);
        }

        for (EntityType<?> entityType : BuiltInRegistries.ENTITY_TYPE) {
            if (entityType.getCategory() != MobCategory.MISC && entityType != EntityTypes.SHEEP) {
                mobTableBuilder.add(entityType.getDefaultLootTable().get(), entityType);
            }
        }

        return mobTableBuilder.getMobTables();
    }

    private static LootTableFetcher cachedTables;
    private static Object cachedSource, cachedRegistries;

    /**
     * Where loot tables come from, in order: the integrated server in singleplayer; the bundle a server with JER sent
     * (authoritative: never topped up from the jars); the loot table files in the game and mod jars; none.
     * Decoded tables are kept until the source or the client registries change.
     */
    public static LootTableFetcher getLootTableFetcher() {
        Level level = CompatBase.getServerLevel().orElseGet(CompatBase::getLevel);
        if (level.getServer() != null) {
            return new LootTableFetcher(level.getServer().reloadableRegistries());
        }
        SyncSnapshot snapshot = ClientSnapshot.get();
        if (snapshot == null && Settings.disableLootManagerReloading) {
            return new LootTableFetcher();
        }
        HolderLookup.Provider registries = level.registryAccess();
        Object source = snapshot != null ? snapshot : "jars";
        if (cachedTables == null || cachedSource != source || cachedRegistries != registries) {
            cachedSource = source;
            cachedRegistries = registries;
            cachedTables = snapshot != null ? decodeSnapshot(snapshot, registries) : scanJars(registries);
        }
        return cachedTables;
    }

    private static LootTableFetcher decodeSnapshot(SyncSnapshot snapshot, HolderLookup.Provider registries) {
        try {
            long start = System.nanoTime();
            LootTableScanner.Result result = LootTableScanner.decode(snapshot.lootTables(), snapshot.predicates(), snapshot.itemModifiers(), registries);
            LogHelper.info("Using {} loot tables from the server's JER sync bundle (decoded in {} ms)", result.tables().size(), (System.nanoTime() - start) / 1000000);
            if (result.failed() > 0) {
                LogHelper.info("Skipped {} loot entries from the server that could not be decoded on the client, such as {}", result.failed(), result.failedSample());
            }
            return new LootTableFetcher(result.tables());
        } catch (Exception e) {
            // the bundle stays authoritative: show nothing rather than the jars' possibly different tables
            LogHelper.warn("Could not decode the server's loot tables: {}", e.toString());
            return new LootTableFetcher(java.util.Map.of());
        }
    }

    private static LootTableFetcher scanJars(HolderLookup.Provider registries) {
        try {
            long start = System.nanoTime();
            LootTableScanner.Result result = LootTableScanner.scan(Services.PLATFORM.getDataRoots(), registries);
            LogHelper.info("Read {} loot tables from the game and mod jars in {} ms", result.tables().size(), (System.nanoTime() - start) / 1000000);
            if (result.failed() > 0) {
                LogHelper.info("Skipped {} loot tables that could not be read on the client, such as {}", result.failed(), result.failedSample());
            }
            return new LootTableFetcher(result.tables());
        } catch (Exception e) {
            LogHelper.warn("Could not read loot tables from the jars: {}", e.toString());
            return new LootTableFetcher();
        }
    }

    /** Forgets decoded tables, on disconnect. */
    public static void clearCache() {
        cachedTables = null;
        cachedSource = null;
        cachedRegistries = null;
    }
}
