import jeresources.util.VillagersHelper;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.item.trading.VillagerTrade;
import java.nio.file.*;
import java.util.*;

/** Reads villager trades from the data files (as on a dedicated server) and compares them with the game's own registries. */
public class TradeTest {
    public static void main(String[] a) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        List<Path> roots = new ArrayList<>();
        for (String jar : a) roots.add(FileSystems.newFileSystem(Path.of(jar)).getPath("/"));
        HolderLookup.Provider world = VanillaRegistries.createWorldLookup();

        long t0 = System.nanoTime();
        VillagersHelper.TradeSource files = VillagersHelper.fromDataFiles(roots, world);
        System.out.println("scan ms: " + (System.nanoTime() - t0) / 1000000 + ", trade sets: " + files.tradeSetKeys().size());

        int refTrades = -1;
        try {
            refTrades = (int) VanillaRegistries.createReloadableLookup(world).lookupOrThrow(net.minecraft.core.registries.Registries.VILLAGER_TRADE).listElementIds().count();
        } catch (Exception e) {
            System.out.println("no reference registries: " + e);
        }
        Set<VillagerTrade> all = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var key : files.tradeSetKeys()) all.addAll(files.trades(key));
        System.out.println("distinct trades used by trade sets: " + all.size() + ", villager_trade entries in the game's code: " + refTrades);

        for (VillagerProfession p : BuiltInRegistries.VILLAGER_PROFESSION) {
            Map<Integer, List<VillagerTrade>> got = VillagersHelper.getTrades(p, files);
            StringBuilder sb = new StringBuilder(BuiltInRegistries.VILLAGER_PROFESSION.getKey(p) + ":");
            for (int lvl = 1; lvl <= 5; lvl++) sb.append(" L").append(lvl).append("=").append(got.getOrDefault(lvl, List.of()).size());
            System.out.println(sb);
        }
        System.out.println("wandering trader: " + VillagersHelper.getWanderingTrades(files).size());

        // MerchantOffers need bound item components, so building offers only works in game.
    }
}
