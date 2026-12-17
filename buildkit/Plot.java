import jeresources.compatibility.minecraft.WorldGenScanner;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import java.nio.file.*;
import java.util.*;
public class Plot {
    public static void main(String[] a) throws Exception {
        SharedConstants.tryDetectVersion(); Bootstrap.bootStrap();
        List<Path> roots = new ArrayList<>();
        for (int i = 1; i < a.length; i++) roots.add(FileSystems.newFileSystem(Path.of(a[i])).getPath("/"));
        StringBuilder sb = new StringBuilder();
        for (WorldGenScanner.FoundOre o : WorldGenScanner.collect(roots)) {
            if (!o.sourceFeature().equals(a[0])) continue;
            for (float f : o.distribution()) sb.append(f).append(',');
        }
        Files.writeString(Path.of("/tmp/plot.csv"), sb.toString());
    }
}
