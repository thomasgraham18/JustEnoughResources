import jeresources.compatibility.minecraft.WorldGenScanner;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.core.registries.BuiltInRegistries;
import java.nio.file.*;
import java.util.*;

public class ScanTest {
    public static void main(String[] a) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        List<Path> roots = new ArrayList<>();
        for (String jar : a) roots.add(FileSystems.newFileSystem(Path.of(jar)).getPath("/"));
        long t0 = System.nanoTime(); List<WorldGenScanner.FoundOre> found = WorldGenScanner.collect(roots); System.out.println("scan ms: " + (System.nanoTime() - t0) / 1000000);
        System.out.println("found: " + found.size());
        Map<String, float[]> merged = new TreeMap<>();
        for (WorldGenScanner.FoundOre o : found) {
            float[] d = o.distribution(); float sum = 0, max = 0; int peak = 0, lo = 999, hi = -999;
            for (int i = 0; i < d.length; i++) { sum += d[i]; if (d[i] > max) { max = d[i]; peak = i - 64; } if (d[i] > 0) { lo = Math.min(lo, i - 64); hi = Math.max(hi, i - 64); } }
            String blocks = o.blocks().stream().map(b -> BuiltInRegistries.BLOCK.getKey(b).getPath()).reduce((x, y) -> x + "," + y).orElse("");
            System.out.printf("%-36s %-48s y[%4d..%4d] peak %4d max %.4f%% %s%n", o.sourceFeature(), blocks, lo, hi, peak, max * 100, o.restriction());
        }
    }
}
