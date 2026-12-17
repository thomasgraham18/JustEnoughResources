import jeresources.util.LootTableScanner;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.storage.loot.LootTable;
import java.nio.file.*;
import java.util.*;

/**
 * Reads loot tables from the data files, as JER does on a dedicated server, and checks that broken files are skipped
 * one by one. Args: jars to scan (game jar first). A temporary "mod" with broken files is added after them.
 */
public class LootTest {
    public static void main(String[] a) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        List<Path> roots = new ArrayList<>();
        int jsonFiles = 0;
        for (String jar : a) {
            Path root = FileSystems.newFileSystem(Path.of(jar)).getPath("/");
            roots.add(root);
            Path vanillaTables = root.resolve("data/minecraft/loot_table");
            if (!Files.isDirectory(vanillaTables)) continue;
            try (var s = Files.walk(vanillaTables)) { jsonFiles += (int) s.filter(p -> p.toString().endsWith(".json")).count(); }
        }
        HolderLookup.Provider registries = VanillaRegistries.createWorldLookup();

        long t0 = System.nanoTime();
        LootTableScanner.Result vanilla = LootTableScanner.scan(roots, registries);
        System.out.println("vanilla: " + vanilla.tables().size() + " of " + jsonFiles + " files decoded, failed " + vanilla.failed() + " " + vanilla.failedSample()
                + ", " + (System.nanoTime() - t0) / 1000000 + " ms");
        Map<String, Integer> byFolder = new TreeMap<>();
        for (var key : vanilla.tables().keySet()) byFolder.merge(key.identifier().getPath().split("/")[0], 1, Integer::sum);
        System.out.println("by folder: " + byFolder);
        long chests = vanilla.tables().keySet().stream().filter(k -> k.identifier().getPath().startsWith("chests/")).count();
        System.out.println("chest tables: " + chests);
        LootTable zombie = vanilla.tables().get(key("minecraft:entities/zombie"));
        System.out.println("zombie pools: " + (zombie == null ? "missing" : zombie.pools.size()));

        // a fake mod: one good table, one broken JSON, one valid JSON the codec rejects, one override of a vanilla table
        Path mod = Files.createTempDirectory("jer-loot-test");
        Path dir = Files.createDirectories(mod.resolve("data/testmod/loot_table/chests"));
        Files.writeString(dir.resolve("good.json"), "{\"type\":\"minecraft:chest\",\"pools\":[{\"rolls\":1,\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"minecraft:diamond\"}]}]}");
        Files.writeString(dir.resolve("broken_json.json"), "{\"pools\": [ {");
        Files.writeString(dir.resolve("bad_codec.json"), "{\"pools\":[{\"rolls\":\"lots\",\"entries\":[{\"type\":\"minecraft:no_such_entry\"}]}]}");
        Files.writeString(dir.resolve("unknown_item.json"), "{\"pools\":[{\"rolls\":1,\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"othermod:gizmo\"}]}]}");
        Path override = Files.createDirectories(mod.resolve("data/minecraft/loot_table/entities"));
        Files.writeString(override.resolve("zombie.json"), "{\"type\":\"minecraft:entity\",\"pools\":[]}");
        List<Path> withMod = new ArrayList<>(roots);
        withMod.add(mod);

        LootTableScanner.Result modded = LootTableScanner.scan(withMod, registries);
        System.out.println("with test mod: " + modded.tables().size() + " decoded, failed " + modded.failed() + " " + modded.failedSample());
        check("good modded table kept", modded.tables().containsKey(key("testmod:chests/good")));
        check("broken JSON skipped", !modded.tables().containsKey(key("testmod:chests/broken_json")));
        check("codec failure skipped", !modded.tables().containsKey(key("testmod:chests/bad_codec")));
        check("unknown item skipped", !modded.tables().containsKey(key("testmod:chests/unknown_item")));
        check("other tables unaffected", modded.tables().size() == vanilla.tables().size() + 1);
        check("override wins", modded.tables().get(key("minecraft:entities/zombie")).pools.isEmpty());
        check("3 failures counted", modded.failed() == vanilla.failed() + 3);
    }

    static ResourceKey<LootTable> key(String id) {
        return ResourceKey.create(Registries.LOOT_TABLE, Identifier.parse(id));
    }

    static void check(String what, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + what);
    }
}
