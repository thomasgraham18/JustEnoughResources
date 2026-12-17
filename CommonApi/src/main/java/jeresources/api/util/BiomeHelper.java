package jeresources.api.util;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;

import java.util.ArrayList;
import java.util.List;

public class BiomeHelper {
    // Built once: createWorldLookup() makes new Biome objects every call, which broke comparing and naming biomes.
    private static net.minecraft.core.HolderLookup.RegistryLookup<Biome> lookup;

    private static net.minecraft.core.HolderLookup.RegistryLookup<Biome> lookup() {
        if (lookup == null) lookup = VanillaRegistries.createWorldLookup().lookupOrThrow(Registries.BIOME);
        return lookup;
    }

    public static java.util.Optional<ResourceKey<Biome>> getKey(Biome biome) {
        return lookup().listElements().filter(h -> h.value() == biome).map(Holder.Reference::key).findFirst();
    }

    public static java.util.Optional<Biome> findBiome(ResourceKey<Biome> key) {
        return lookup().get(key).map(Holder.Reference::value);
    }

    public static List<Biome> getAllBiomes() {
        List<Biome> biomes = new ArrayList<>();
        lookup().listElements().map(Holder.Reference::value).forEach(biomes::add);
        return biomes;
    }

    public static Biome getBiome(ResourceKey<Biome> key) {
        return lookup().getOrThrow(key).value();
    }

    public static List<Biome> getBiomes(ResourceKey<Biome> category) {
        List<Biome> biomes = new ArrayList<>();
        lookup().listElements().forEach(
            biome_entry -> {
                if (biome_entry.key().equals(category)) {
                    biomes.add(biome_entry.value());
                }
            }
        );
        return biomes;
    }
}
