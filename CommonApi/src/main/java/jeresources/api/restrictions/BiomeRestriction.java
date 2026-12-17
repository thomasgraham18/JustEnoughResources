package jeresources.api.restrictions;

import jeresources.api.util.BiomeHelper;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;


public class BiomeRestriction {
    public static final BiomeRestriction NO_RESTRICTION = new BiomeRestriction();
    
   // public static final BiomeRestriction NONE = new BiomeRestriction(Biomes.NONE);
   public static final BiomeRestriction TAIGA = new BiomeRestriction(Biomes.TAIGA);
   // public static final BiomeRestriction EXTREME_HILLS = new BiomeRestriction(Biomes.EXTREME_HILLS);
   public static final BiomeRestriction JUNGLE = new BiomeRestriction(Biomes.JUNGLE);
   // public static final BiomeRestriction MESA = new BiomeRestriction(Biomes.MESA);
   public static final BiomeRestriction PLAINS = new BiomeRestriction(Biomes.PLAINS);
   public static final BiomeRestriction SAVANNA = new BiomeRestriction(Biomes.SAVANNA);
   public static final BiomeRestriction ICE_SPIKES = new BiomeRestriction(Biomes.ICE_SPIKES);
   public static final BiomeRestriction THE_END = new BiomeRestriction(Biomes.THE_END);
   public static final BiomeRestriction BEACH = new BiomeRestriction(Biomes.BEACH);
   public static final BiomeRestriction FOREST = new BiomeRestriction(Biomes.FOREST);
   public static final BiomeRestriction OCEAN = new BiomeRestriction(Biomes.OCEAN);
   public static final BiomeRestriction DESERT = new BiomeRestriction(Biomes.DESERT);
   public static final BiomeRestriction RIVER = new BiomeRestriction(Biomes.RIVER);
   public static final BiomeRestriction SWAMP = new BiomeRestriction(Biomes.SWAMP);
   public static final BiomeRestriction MUSHROOM_FIELDS = new BiomeRestriction(Biomes.MUSHROOM_FIELDS);
   public static final BiomeRestriction NETHER_WASTES = new BiomeRestriction(Biomes.NETHER_WASTES);
   public static final BiomeRestriction DRIPSTONE_CAVES = new BiomeRestriction(Biomes.DRIPSTONE_CAVES);
   public static final BiomeRestriction BADLANDS = new BiomeRestriction(Biomes.BADLANDS);

    private List<Biome> biomes = new ArrayList<>();
    // biome IDs, used for names and comparisons (also covers modded biomes that aren't in the vanilla lookup)
    private List<Identifier> biomeIds = null;
    private Restriction.Type restrictionType;

    public BiomeRestriction() {
        this.restrictionType = Restriction.Type.NONE;
    }

    public BiomeRestriction(ResourceKey<Biome> biome) {
        this(BiomeHelper.getBiome(biome));
    }

    public BiomeRestriction(Biome biome) {
        this(Restriction.Type.WHITELIST, biome);
    }

    public BiomeRestriction(Restriction.Type restrictionType, Biome biome) {
        this(restrictionType, biome, new Biome[0]);
    }

    public BiomeRestriction(Biome biome, Biome... moreBiomes) {
        this(Restriction.Type.WHITELIST, biome, moreBiomes);
    }

    public BiomeRestriction(Restriction.Type restrictionType, Biome biome, Biome... moreBiomes) {
        this.restrictionType = restrictionType;
        switch (restrictionType) {
            case NONE:
                break;
            case WHITELIST:
                this.biomes.add(biome);
                this.biomes.addAll(Arrays.asList(moreBiomes));
                break;
            default:
                biomes = BiomeHelper.getAllBiomes();
                biomes.remove(biome);
                biomes.removeAll(Arrays.asList(moreBiomes));
        }
    }

    public BiomeRestriction(ResourceKey<Biome> biomeCategory, ResourceKey<Biome>... biomeCategories) {
        this(Restriction.Type.WHITELIST, biomeCategory, biomeCategories);
    }

    public BiomeRestriction(Restriction.Type restrictionType, ResourceKey<Biome> biomeCategory, ResourceKey<Biome>... biomeCategories) {
        this.restrictionType = restrictionType;
        switch (restrictionType) {
            case NONE:
                break;
            case WHITELIST:
                biomes = getBiomes(biomeCategory, biomeCategories);
                break;
            default:
                biomes = BiomeHelper.getAllBiomes();
                biomes.removeAll(getBiomes(biomeCategory, biomeCategories));
        }
    }

    private ArrayList<Biome> getBiomes(ResourceKey<Biome> biomeCategory, ResourceKey<Biome>... biomeCategories) {
        ArrayList<Biome> biomes = new ArrayList<>();
        biomes.addAll(BiomeHelper.getBiomes(biomeCategory));
        for (int i = 1; i < biomeCategories.length; i++) {
            ArrayList<Biome> newBiomes = new ArrayList<>();
            for (Biome biome : BiomeHelper.getBiomes(biomeCategories[i])) {
                if (biomes.remove(biome)) newBiomes.add(biome); // intersection of all selected categories
            }
            biomes = newBiomes;
        }
        return biomes;
    }

    /**
     * Whitelist of exactly these biomes (a plain list, unlike the ResourceKey varargs constructor,
     * which intersects biome categories).
     */
    public BiomeRestriction(java.util.Collection<ResourceKey<Biome>> biomeKeys) {
        this.restrictionType = Restriction.Type.WHITELIST;
        this.biomeIds = new ArrayList<>();
        for (ResourceKey<Biome> key : biomeKeys) {
            this.biomeIds.add(key.identifier());
            BiomeHelper.findBiome(key).ifPresent(this.biomes::add);
        }
    }

    private List<Identifier> ids() {
        if (biomeIds == null) {
            biomeIds = new ArrayList<>();
            for (Biome biome : biomes) BiomeHelper.getKey(biome).ifPresent(k -> biomeIds.add(k.identifier()));
        }
        return biomeIds;
    }

    public List<String> toStringList() {
        return ids().stream()
            .map(id -> "  " + I18n.get("biome." + id.getNamespace() + "." + id.getPath()))
            .collect(Collectors.toList());
    }

    @Override
    public boolean equals(Object obj) {
        if (obj instanceof BiomeRestriction) {
            BiomeRestriction other = (BiomeRestriction) obj;
            return other.restrictionType == restrictionType && other.ids().size() == ids().size() && other.ids().containsAll(ids());
        }
        return false;
    }

    public boolean isMergeAble(BiomeRestriction other) {
        return other.restrictionType == Restriction.Type.NONE || (this.restrictionType != Restriction.Type.NONE && !ids().isEmpty() && other.ids().containsAll(ids()));
    }

    @Override
    public String toString() {
        return "Biomes: " + restrictionType + (restrictionType != Restriction.Type.NONE ? " - " + ids() : "");
    }

    @Override
    public int hashCode() {
        return restrictionType.hashCode() ^ new java.util.HashSet<>(ids()).hashCode();
    }
}
