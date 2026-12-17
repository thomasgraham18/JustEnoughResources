package jeresources.compatibility.minecraft;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import jeresources.api.distributions.DistributionCustom;
import jeresources.api.drop.LootDrop;
import jeresources.api.restrictions.BiomeRestriction;
import jeresources.api.restrictions.DimensionRestriction;
import jeresources.api.restrictions.Restriction;
import jeresources.entry.WorldGenEntry;
import jeresources.sync.SyncSnapshot;
import jeresources.util.DataFiles;
import jeresources.util.LogHelper;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.util.valueproviders.IntProviders;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.heightproviders.HeightProvider;
import net.minecraft.core.HolderLookup;
import net.minecraft.data.registries.VanillaRegistries;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Builds ore distributions from the world-gen data shipped in the game jar and in every mod jar,
 * instead of hand-typed numbers.
 * <p>
 * For every placed feature that places ore blocks it reads the vein count, rarity, vein size and
 * height range, samples the game's own height provider to get the chance at each Y level, and works
 * out the dimension and biomes from the biome files and the is_overworld / is_nether / is_end tags.
 * <p>
 * Limits: this reads data files only, so ores that a mod adds purely in code, biome changes made in
 * code, and server-side datapacks are not seen.
 */
public class WorldGenScanner {
    private static final int SAMPLES = 1000000; // only for height shapes we can't compute exactly
    private static final int MIN_Y = -64;
    private static final int ARRAY_SIZE = 256 + 64; // JER's distribution arrays cover Y -64..255

    private record DimensionInfo(DimensionRestriction restriction, VerticalAnchor.Context context) {}

    private static final Map<String, DimensionInfo> DIMENSIONS = new LinkedHashMap<>();
    static {
        DIMENSIONS.put("overworld", new DimensionInfo(DimensionRestriction.OVERWORLD, new VerticalAnchor.Context(-64, 384, 63)));
        DIMENSIONS.put("nether", new DimensionInfo(DimensionRestriction.NETHER, new VerticalAnchor.Context(0, 256, 32)));
        DIMENSIONS.put("end", new DimensionInfo(DimensionRestriction.END, new VerticalAnchor.Context(0, 256, 0)));
    }

    /** One ore graph found in the data, before it is turned into a JEI entry. */
    public record FoundOre(String sourceFeature, List<Block> blocks, float[] distribution, Restriction restriction) {}

    /** One "ore" or "scattered_ore" configured feature. */
    private record OreSpec(List<String> blocks, int size, List<String> targetTags) {}

    /**
     * What the scanner reads, as JSON by id: from the data files in the jars, or from the server's registries
     * (see {@code ServerSnapshots}). Both give the same shapes, so the scanner doesn't know where they came from.
     * Tags hold their raw entries; {@code #tag} entries are resolved here.
     */
    public record Inputs(Map<String, JsonObject> placedFeatures, Map<String, JsonObject> features, Map<String, JsonObject> biomes,
                         Map<String, JsonObject> blockLootTables, Map<String, List<String>> biomeTags,
                         Map<String, List<String>> placedFeatureTags, Map<String, List<String>> blockTags) {}

    // id -> json, later data roots override earlier ones (same as datapack order)
    private final Map<String, JsonObject> placedFeatures;
    private final Map<String, JsonObject> features;
    private final Map<String, JsonObject> biomes;
    private final Map<String, JsonObject> blockLootTables;
    // tag id -> raw entries, merged across roots
    private final Map<String, List<String>> biomeTags;
    private final Map<String, List<String>> placedFeatureTags;
    private final Map<String, List<String>> blockTags;

    private final Function<Block, LootDrop[]> knownDrops;

    private WorldGenScanner(Inputs inputs, Function<Block, LootDrop[]> knownDrops) {
        this.placedFeatures = inputs.placedFeatures();
        this.features = inputs.features();
        this.biomes = inputs.biomes();
        this.blockLootTables = inputs.blockLootTables();
        this.biomeTags = inputs.biomeTags();
        this.placedFeatureTags = inputs.placedFeatureTags();
        this.blockTags = inputs.blockTags();
        this.knownDrops = knownDrops;
    }

    /**
     * @param inputs     the world-gen data, from {@link #readDataRoots} or from the server
     * @param register   receives each generated entry
     * @param knownDrops drops to show for a block, or null to read them from its loot table
     * @return the number of entries registered
     */
    public static int scan(Inputs inputs, Consumer<WorldGenEntry> register, Function<Block, LootDrop[]> knownDrops) {
        WorldGenScanner scanner = new WorldGenScanner(inputs, knownDrops);
        int count = 0;
        for (FoundOre ore : scanner.collect()) {
            try {
                count += scanner.register(ore, register);
            } catch (Exception e) {
                LogHelper.debug("Skipping ore from {}: {}", ore.sourceFeature(), e.toString());
            }
        }
        return count;
    }

    /** Reads the data and works out the ore graphs, without creating any items (usable outside the game). */
    public static List<FoundOre> collect(List<Path> dataRoots) {
        return collect(readDataRoots(dataRoots));
    }

    public static List<FoundOre> collect(Inputs inputs) {
        return new WorldGenScanner(inputs, b -> null).collect();
    }

    // ---------------------------------------------------------------- loading

    /** Reads the world-gen files from each root (game jar first, then mods); later roots override earlier ones. */
    public static Inputs readDataRoots(List<Path> dataRoots) {
        Inputs inputs = new Inputs(new LinkedHashMap<>(), new HashMap<>(), new LinkedHashMap<>(), new HashMap<>(),
            new HashMap<>(), new HashMap<>(), new HashMap<>());
        for (Path root : dataRoots) {
            try {
                load(root, inputs);
            } catch (Exception e) {
                LogHelper.warn("Could not read world-gen data from " + root, e);
            }
        }
        return inputs;
    }

    /**
     * Inputs from a server's registries, as {@code ServerSnapshots} writes them: biomes already list their placed
     * features and tags are already resolved. Block drops come from the server's loot tables (ids "ns:blocks/x").
     */
    public static Inputs fromServerData(SyncSnapshot.WorldGen worldGen, Map<String, JsonElement> lootTables) {
        Map<String, JsonObject> blockTables = new HashMap<>();
        lootTables.forEach((id, json) -> {
            int colon = id.indexOf(':');
            if (colon > 0 && id.startsWith("blocks/", colon + 1) && json.isJsonObject()) {
                blockTables.put(id.substring(0, colon + 1) + id.substring(colon + 1 + "blocks/".length()), json.getAsJsonObject());
            }
        });
        return new Inputs(objects(worldGen.placedFeatures()), objects(worldGen.features()), objects(worldGen.biomes()),
            blockTables, worldGen.biomeTags(), Map.of(), worldGen.blockTags());
    }

    private static Map<String, JsonObject> objects(Map<String, JsonElement> json) {
        Map<String, JsonObject> out = new LinkedHashMap<>();
        json.forEach((id, element) -> { if (element.isJsonObject()) out.put(id, element.getAsJsonObject()); });
        return out;
    }

    private static void load(Path root, Inputs in) throws IOException {
        DataFiles.forEachNamespace(root, (nsDir, ns) -> {
            loadDir(nsDir.resolve("worldgen/placed_feature"), ns, (id, json) -> in.placedFeatures().put(id, json.getAsJsonObject()));
            loadDir(nsDir.resolve("worldgen/configured_feature"), ns, (id, json) -> in.features().put(id, json.getAsJsonObject()));
            loadDir(nsDir.resolve("worldgen/feature"), ns, (id, json) -> in.features().put(id, json.getAsJsonObject()));
            loadDir(nsDir.resolve("worldgen/biome"), ns, (id, json) -> in.biomes().put(id, json.getAsJsonObject()));
            loadDir(nsDir.resolve("loot_table/blocks"), ns, (id, json) -> in.blockLootTables().put(id, json.getAsJsonObject()));
            loadDir(nsDir.resolve("tags/worldgen/biome"), ns, (id, json) -> DataFiles.mergeTag(in.biomeTags(), id, json));
            loadDir(nsDir.resolve("tags/worldgen/placed_feature"), ns, (id, json) -> DataFiles.mergeTag(in.placedFeatureTags(), id, json));
            loadDir(nsDir.resolve("tags/block"), ns, (id, json) -> DataFiles.mergeTag(in.blockTags(), id, json));
        });
    }

    private static void loadDir(Path dir, String ns, DataFiles.JsonSink sink) throws IOException {
        DataFiles.loadDir(dir, ns, sink, id -> LogHelper.debug("Skipping unreadable world-gen file {}", id));
    }

    private static Set<String> resolveTag(Map<String, List<String>> tags, String tagId) {
        Set<String> out = new LinkedHashSet<>();
        resolveTag(tags, tagId, out, new HashSet<>());
        return out;
    }

    private static void resolveTag(Map<String, List<String>> tags, String tagId, Set<String> out, Set<String> seen) {
        if (!seen.add(tagId)) return;
        for (String v : tags.getOrDefault(tagId, List.of())) {
            if (v.startsWith("#")) resolveTag(tags, normalize(v.substring(1)), out, seen);
            else out.add(normalize(v));
        }
    }

    // ---------------------------------------------------------------- building

    private List<FoundOre> collect() {
        List<FoundOre> found = new ArrayList<>();
        // biome -> dimension, from the vanilla is_* tags (mods add their biomes to these too)
        Map<String, String> biomeDimension = new HashMap<>();
        Map<String, Set<String>> dimensionBiomes = new HashMap<>();
        for (String dim : DIMENSIONS.keySet()) {
            Set<String> set = resolveTag(biomeTags, "minecraft:is_" + dim);
            dimensionBiomes.put(dim, set);
            for (String b : set) biomeDimension.putIfAbsent(b, dim);
        }

        // placed feature -> biomes that list it
        Map<String, Set<String>> featureBiomes = new HashMap<>();
        for (Map.Entry<String, JsonObject> biome : biomes.entrySet()) {
            JsonElement steps = biome.getValue().get("features");
            if (steps == null || !steps.isJsonArray()) continue;
            for (JsonElement step : steps.getAsJsonArray()) {
                for (String ref : stringsOf(step)) {
                    Collection<String> ids = ref.startsWith("#") ? resolveTag(placedFeatureTags, normalize(ref.substring(1))) : List.of(normalize(ref));
                    for (String id : ids) featureBiomes.computeIfAbsent(id, k -> new HashSet<>()).add(biome.getKey());
                }
            }
        }

        Set<String> oreTag = new HashSet<>();
        oreTag.addAll(resolveTag(blockTags, "c:ores"));

        int count = 0;
        for (Map.Entry<String, JsonObject> placed : placedFeatures.entrySet()) {
            try {
                buildPlaced(placed.getKey(), placed.getValue(), featureBiomes, biomeDimension, dimensionBiomes, oreTag, found);
            } catch (Exception e) {
                LogHelper.debug("Skipping placed feature {}: {}", placed.getKey(), e.toString());
            }
        }
        return found;
    }

    private void buildPlaced(String id, JsonObject placed, Map<String, Set<String>> featureBiomes, Map<String, String> biomeDimension,
                            Map<String, Set<String>> dimensionBiomes, Set<String> oreTag, List<FoundOre> found) {
        List<OreSpec> ores = new ArrayList<>();
        collectOres(placed.get("feature"), ores, 0);
        ores.removeIf(spec -> spec.blocks().stream().noneMatch(b -> isOre(b, oreTag)));
        if (ores.isEmpty()) return;

        // placement modifiers
        RandomSource random = RandomSource.create(id.hashCode());
        double veinsPerChunk = 1;
        JsonElement heightJson = null;
        JsonArray placement = placed.has("placement") ? placed.getAsJsonArray("placement") : new JsonArray();
        for (JsonElement modifier : placement) {
            JsonObject m = modifier.getAsJsonObject();
            String type = normalize(m.get("type").getAsString());
            switch (type) {
                case "minecraft:count" -> veinsPerChunk *= meanInt(m.get("count"), random);
                case "minecraft:rarity_filter" -> veinsPerChunk /= Math.max(1, m.get("chance").getAsInt());
                case "minecraft:height_range" -> heightJson = m.get("height");
                default -> { }
            }
        }
        if (heightJson == null || veinsPerChunk <= 0) return;
        HeightProvider height = HeightProvider.CODEC.parse(JsonOps.INSTANCE, heightJson).result().orElse(null);
        if (height == null) return;

        // where it generates
        Set<String> inBiomes = featureBiomes.getOrDefault(id, Set.of());
        Map<String, Set<String>> byDimension = new LinkedHashMap<>();
        for (String biome : inBiomes) {
            String dim = biomeDimension.get(biome);
            if (dim != null) byDimension.computeIfAbsent(dim, k -> new TreeSet<>()).add(biome);
        }
        if (byDimension.isEmpty()) {
            // not listed in any biome file: a mod probably adds it in code, so guess from what it replaces
            byDimension.put(guessDimension(ores), Set.of());
        }

        for (Map.Entry<String, Set<String>> dim : byDimension.entrySet()) {
            DimensionInfo info = DIMENSIONS.get(dim.getKey());
            float[] shape = exactShape(heightJson.getAsJsonObject(), info.context());
            if (shape == null) shape = sampleShape(height, info.context(), random);
            Restriction restriction = restrictionFor(info, dim.getValue(), dimensionBiomes.getOrDefault(dim.getKey(), Set.of()));
            for (OreSpec spec : ores) {
                foundFor(id, spec, shape, veinsPerChunk, restriction, oreTag, found);
            }
        }
    }

    private void collectOres(JsonElement featureRef, List<OreSpec> out, int depth) {
        if (featureRef == null || depth > 8) return;
        JsonObject feature;
        if (featureRef.isJsonPrimitive()) {
            feature = features.get(normalize(featureRef.getAsString()));
        } else {
            feature = featureRef.getAsJsonObject();
        }
        if (feature == null || !feature.has("type")) return;
        String type = normalize(feature.get("type").getAsString());
        JsonObject config = feature.has("config") ? feature.getAsJsonObject("config") : feature;
        switch (type) {
            case "minecraft:ore", "minecraft:scattered_ore" -> {
                List<String> blocks = new ArrayList<>();
                List<String> targetTags = new ArrayList<>();
                for (JsonElement t : config.getAsJsonArray("targets")) {
                    JsonObject target = t.getAsJsonObject();
                    JsonElement state = target.get("state");
                    String block = normalize(state.isJsonObject() ? state.getAsJsonObject().get("Name").getAsString() : state.getAsString());
                    if (!blocks.contains(block)) blocks.add(block);
                    collectTags(target.get("target"), targetTags);
                }
                out.add(new OreSpec(blocks, config.has("size") ? config.get("size").getAsInt() : 1, targetTags));
            }
            case "minecraft:sequence" -> {
                for (JsonElement step : config.getAsJsonArray("features")) {
                    JsonElement inner = step.isJsonObject() && step.getAsJsonObject().has("feature") ? step.getAsJsonObject().get("feature") : step;
                    // a step can itself be a placed feature id or object
                    if (inner.isJsonPrimitive() && placedFeatures.containsKey(normalize(inner.getAsString()))) {
                        collectOres(placedFeatures.get(normalize(inner.getAsString())).get("feature"), out, depth + 1);
                    } else {
                        collectOres(inner, out, depth + 1);
                    }
                }
            }
            default -> { }
        }
    }

    private static void collectTags(JsonElement rule, List<String> out) {
        if (rule == null || !rule.isJsonObject()) return;
        JsonObject r = rule.getAsJsonObject();
        if (r.has("tag")) out.add(normalize(r.get("tag").getAsString()));
        if (r.has("block")) out.add(normalize(r.get("block").getAsString()));
        if (r.has("rule")) collectTags(r.get("rule"), out);
        if (r.has("rules")) for (JsonElement e : r.getAsJsonArray("rules")) collectTags(e, out);
    }

    private static String guessDimension(List<OreSpec> ores) {
        for (OreSpec spec : ores) {
            for (String tag : spec.targetTags()) {
                if (tag.contains("nether") || tag.contains("netherrack") || tag.contains("basalt") || tag.contains("blackstone")) return "nether";
                if (tag.contains("end_stone")) return "end";
            }
        }
        return "overworld";
    }

    private static boolean isOre(String blockId, Set<String> oreTag) {
        if (oreTag.contains(blockId)) return true;
        String path = blockId.substring(blockId.indexOf(':') + 1);
        return path.endsWith("_ore") || path.contains("_ore_") || path.equals("ancient_debris");
    }

    private static double meanInt(JsonElement json, RandomSource random) {
        if (json.isJsonPrimitive()) return json.getAsDouble();
        IntProvider provider = IntProviders.CODEC.parse(JsonOps.INSTANCE, json).result().orElse(null);
        if (provider == null) return 1;
        long sum = 0;
        for (int i = 0; i < 2000; i++) sum += provider.sample(random);
        return sum / 2000.0;
    }

    /**
     * Exact fraction of veins at each Y for vanilla's uniform and trapezoid height types,
     * matching UniformHeight / TrapezoidHeight.sample (no randomness, so no noise). Null for other types.
     */
    private static float[] exactShape(JsonObject height, VerticalAnchor.Context context) {
        if (!height.has("type")) return null;
        String type = normalize(height.get("type").getAsString());
        if (!type.equals("minecraft:uniform") && !type.equals("minecraft:trapezoid")) return null;
        Integer min = anchor(height.get("min_inclusive"), context);
        Integer max = anchor(height.get("max_inclusive"), context);
        if (min == null || max == null || min > max) return null;
        int plateau = height.has("plateau") ? height.get("plateau").getAsInt() : 0;
        int range = max - min;
        double[] p = new double[range + 1];
        if (type.equals("minecraft:uniform") || plateau >= range) {
            Arrays.fill(p, 1.0 / (range + 1));
        } else {
            // y = min + U[0, l] + U[0, k]
            int k = (range - plateau) / 2;
            int l = range - k;
            double w = 1.0 / ((double) (l + 1) * (k + 1));
            for (int a = 0; a <= l; a++)
                for (int b = 0; b <= k; b++)
                    p[a + b] += w;
        }
        float[] shape = new float[ARRAY_SIZE];
        for (int i = 0; i <= range; i++) {
            int idx = min + i - MIN_Y;
            if (idx >= 0 && idx < ARRAY_SIZE) shape[idx] = (float) p[i];
        }
        return shape;
    }

    private static Integer anchor(JsonElement json, VerticalAnchor.Context context) {
        if (json == null) return null;
        return VerticalAnchor.CODEC.parse(JsonOps.INSTANCE, json).result().map(a -> a.resolveY(context)).orElse(null);
    }

    /** Fraction of veins centred at each Y (index 0 = Y -64). */
    private static float[] sampleShape(HeightProvider height, VerticalAnchor.Context context, RandomSource random) {
        float[] shape = new float[ARRAY_SIZE];
        for (int i = 0; i < SAMPLES; i++) {
            int y = height.sample(random, context);
            int idx = y - MIN_Y;
            if (idx >= 0 && idx < ARRAY_SIZE) shape[idx] += 1f / SAMPLES;
        }
        return shape;
    }

    private static Restriction restrictionFor(DimensionInfo info, Set<String> inBiomes, Set<String> allBiomes) {
        // listed in (nearly) every biome of the dimension, or unknown: treat as dimension-wide
        if (inBiomes.isEmpty() || allBiomes.isEmpty() || inBiomes.size() >= allBiomes.size() * 0.75) {
            return new Restriction(info.restriction());
        }
        List<ResourceKey<Biome>> keys = inBiomes.stream()
            .map(b -> ResourceKey.create(Registries.BIOME, Identifier.parse(b)))
            .toList();
        return new Restriction(new BiomeRestriction(keys), info.restriction());
    }

    private static void foundFor(String id, OreSpec spec, float[] shape, double veinsPerChunk, Restriction restriction, Set<String> oreTag, List<FoundOre> found) {
        // same scale as DistributionHelpers.calculateChance: veins * size spread over the array
        float scale = (float) (veinsPerChunk * spec.size() / ARRAY_SIZE);
        float[] distribution = new float[ARRAY_SIZE];
        for (int i = 0; i < ARRAY_SIZE; i++) distribution[i] = shape[i] * scale;

        List<Block> oreBlocks = spec.blocks().stream()
            .filter(b -> isOre(b, oreTag))
            .map(b -> BuiltInRegistries.BLOCK.getValue(Identifier.parse(b)))
            .filter(b -> b != null && b != Blocks.AIR)
            .toList();
        if (!oreBlocks.isEmpty()) found.add(new FoundOre(id, oreBlocks, distribution, restriction));
    }

    private int register(FoundOre ore, Consumer<WorldGenEntry> register) {
        List<Block> oreBlocks = ore.blocks().stream().filter(b -> b.asItem() != Items.AIR).toList();
        if (oreBlocks.isEmpty()) return 0;
        float[] distribution = ore.distribution();
        Restriction restriction = ore.restriction();

        // pair a normal ore with its deepslate twin, everything else gets its own entry
        Block deepslate = oreBlocks.stream().filter(b -> BuiltInRegistries.BLOCK.getKey(b).getPath().startsWith("deepslate_")).findFirst().orElse(null);
        Block normal = oreBlocks.stream().filter(b -> b != deepslate).findFirst().orElse(null);
        int count = 0;
        if (normal != null) {
            register.accept(entry(normal, deepslate, distribution.clone(), restriction));
            count++;
        } else if (deepslate != null) {
            register.accept(entry(deepslate, null, distribution.clone(), restriction));
            count++;
        }
        for (Block other : oreBlocks) {
            if (other == normal || other == deepslate) continue;
            register.accept(entry(other, null, distribution.clone(), restriction));
            count++;
        }
        return count;
    }

    private WorldGenEntry entry(Block block, Block deepslate, float[] distribution, Restriction restriction) {
        LootDrop[] drops = knownDrops.apply(block);
        if (drops == null) drops = dropsFromLootTable(block);
        boolean silkTouch = drops.length > 0;
        return new WorldGenEntry(
            new ItemStack(block),
            deepslate == null ? null : new ItemStack(deepslate),
            new DistributionCustom(distribution),
            restriction,
            silkTouch,
            drops);
    }

    /** Items named in the block's loot table other than the block itself (e.g. raw ore, gems). */
    private LootDrop[] dropsFromLootTable(Block block) {
        Identifier id = BuiltInRegistries.BLOCK.getKey(block);
        JsonObject table = blockLootTables.get(id.toString());
        if (table == null) return new LootDrop[0];
        Set<String> items = new LinkedHashSet<>();
        collectItemNames(table, items);
        items.remove(id.toString());
        List<LootDrop> drops = new ArrayList<>();
        for (String itemId : items) {
            Item item = BuiltInRegistries.ITEM.getValue(Identifier.parse(itemId));
            if (item != null && item != Items.AIR) drops.add(new LootDrop(new ItemStack(item)));
        }
        return drops.toArray(new LootDrop[0]);
    }

    private static void collectItemNames(JsonElement json, Set<String> out) {
        if (json.isJsonArray()) {
            for (JsonElement e : json.getAsJsonArray()) collectItemNames(e, out);
        } else if (json.isJsonObject()) {
            JsonObject o = json.getAsJsonObject();
            if (o.has("type") && normalize(o.get("type").getAsString()).equals("minecraft:item") && o.has("name")) {
                out.add(normalize(o.get("name").getAsString()));
            }
            for (Map.Entry<String, JsonElement> e : o.entrySet()) {
                if (e.getKey().equals("pools") || e.getKey().equals("entries") || e.getKey().equals("children")) collectItemNames(e.getValue(), out);
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private static List<String> stringsOf(JsonElement e) {
        List<String> out = new ArrayList<>();
        if (e.isJsonArray()) for (JsonElement x : e.getAsJsonArray()) { if (x.isJsonPrimitive()) out.add(x.getAsString()); }
        else if (e.isJsonPrimitive()) out.add(e.getAsString());
        return out;
    }

    private static String normalize(String id) {
        return id.contains(":") ? id : "minecraft:" + id;
    }
}
