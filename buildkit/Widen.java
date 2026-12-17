import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import java.io.*;

/** Applies Fabric access wideners / class tweakers to a jar so plain javac sees what Fabric exposes at runtime. */
public class Widen {
    static Set<String> pubClass = new HashSet<>(), extClass = new HashSet<>();
    static Map<String, Set<String>> pubField = new HashMap<>(), mutField = new HashMap<>(), pubMethod = new HashMap<>(), extMethod = new HashMap<>();
    static Map<String, List<String>> inject = new HashMap<>();

    public static void main(String[] a) throws Exception {
        Path in = Path.of(a[0]), out = Path.of(a[1]);
        for (int i = 2; i < a.length; i++) {
            boolean own = a[i].startsWith("own:");
            String p = own ? a[i].substring(4) : a[i];
            for (String line : Files.readAllLines(Path.of(p))) {
                line = line.replaceAll("#.*", "").trim();
                if (line.isEmpty() || line.startsWith("accessWidener") || line.startsWith("classTweaker")) continue;
                String[] t = line.split("\\s+");
                String kind = t[0];
                boolean trans = kind.startsWith("transitive-");
                if (!own && !trans) continue;
                kind = kind.replace("transitive-", "");
                String owner = t[2];
                switch (kind + " " + t[1]) {
                    case "accessible class" -> pubClass.add(t[2]);
                    case "extendable class" -> { pubClass.add(t[2]); extClass.add(t[2]); }
                    case "accessible field" -> { pubClass.add(owner); pubField.computeIfAbsent(owner, k -> new HashSet<>()).add(t[3]); }
                    case "mutable field" -> mutField.computeIfAbsent(owner, k -> new HashSet<>()).add(t[3]);
                    case "accessible method" -> { pubClass.add(owner); pubMethod.computeIfAbsent(owner, k -> new HashSet<>()).add(t[3] + t[4]); }
                    case "extendable method" -> { pubClass.add(owner); extMethod.computeIfAbsent(owner, k -> new HashSet<>()).add(t[3] + t[4]); }
                    default -> {
                        if (kind.equals("inject-interface")) inject.computeIfAbsent(t[1], k -> new ArrayList<>()).add(t[2].replaceAll("<.*", ""));
                    }
                }
            }
        }
        try (ZipInputStream zin = new ZipInputStream(Files.newInputStream(in));
             ZipOutputStream zout = new ZipOutputStream(Files.newOutputStream(out))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                // drop signatures: the classes change, so they would no longer verify
                if (e.getName().matches("META-INF/[^/]+\\.(SF|RSA|EC|DSA)")) continue;
                byte[] b = zin.readAllBytes();
                if (e.getName().endsWith(".class")) b = transform(b);
                zout.putNextEntry(new ZipEntry(e.getName()));
                zout.write(b);
            }
        }
    }

    static int pub(int acc) { return (acc & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED)) | Opcodes.ACC_PUBLIC; }

    static byte[] transform(byte[] b) {
        ClassNode cn = new ClassNode();
        new ClassReader(b).accept(cn, 0);
        String n = cn.name;
        if (pubClass.contains(n)) cn.access = pub(cn.access);
        if (extClass.contains(n)) cn.access &= ~Opcodes.ACC_FINAL;
        for (InnerClassNode ic : cn.innerClasses) {
            if (pubClass.contains(ic.name)) ic.access = pub(ic.access);
            if (extClass.contains(ic.name)) ic.access &= ~Opcodes.ACC_FINAL;
        }
        for (FieldNode f : cn.fields) {
            if (pubField.getOrDefault(n, Set.of()).contains(f.name)) f.access = pub(f.access);
            if (mutField.getOrDefault(n, Set.of()).contains(f.name)) f.access &= ~Opcodes.ACC_FINAL;
        }
        for (MethodNode m : cn.methods) {
            String k = m.name + m.desc;
            if (pubMethod.getOrDefault(n, Set.of()).contains(k)) m.access = pub(m.access);
            if (extMethod.getOrDefault(n, Set.of()).contains(k)) { m.access = pub(m.access); m.access &= ~Opcodes.ACC_FINAL; }
        }
        for (String itf : inject.getOrDefault(n, List.of())) {
            if (!cn.interfaces.contains(itf)) {
                cn.interfaces.add(itf);
                if (cn.signature != null) cn.signature = cn.signature + "L" + itf + ";";
            }
        }
        ClassWriter cw = new ClassWriter(0);
        cn.accept(cw);
        return cw.toByteArray();
    }
}
