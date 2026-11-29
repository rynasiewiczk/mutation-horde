package pl.rynasiewicz.mutationtesting.pit;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Maps a PIT test id to the test source file that declares it, for the report's `testFiles`.
 *
 * <p>A JUnit Platform id is `fqn.[engine:...]/...`; any other id starts with the class name, followed by the method
 * (`a.b.FooTest.test[0]`, `a.b.NgTest.m(a.b.NgTest)`). The file is the test source whose declared package is the
 * outer class's package and whose name is the class file's `SourceFile` attribute (a Kotlin class need not sit in a
 * file named after it). An id that does not resolve to exactly one file is left out, never guessed.
 */
final class TestFiles {
  private final Map<String, String> packageByPath = new TreeMap<>();
  private final ControllerRun.ClassBytes classBytes;
  private final List<String> preferredRoots;

  /**
   * @param sources workspace-relative path to text, as `PackageGraph.read` returns it
   * @param preferredRoots workspace-relative directories of the current module(s); a match under one wins over a
   *     match elsewhere, and the empty string prefers nothing
   */
  TestFiles(Map<String, String> sources, ControllerRun.ClassBytes classBytes, List<String> preferredRoots) {
    this.classBytes = classBytes;
    this.preferredRoots = preferredRoots;
    for (Map.Entry<String, String> source : sources.entrySet()) {
      String path = source.getKey().replace('\\', '/');
      if (underSrcMain(path)) continue;
      String pkg = PackageGraph.packageOf(path, source.getValue());
      if (pkg != null) packageByPath.put(path, pkg);
    }
  }

  private static boolean underSrcMain(String path) {
    String[] parts = path.split("/");
    for (int i = 0; i + 1 < parts.length; i++) {
      if (parts[i].equals("src") && parts[i + 1].equals("main")) return true;
    }
    return false;
  }

  /** The module directories above each of [sourceDirs]: what precedes its `src` segment, or "" when it has none. */
  static List<String> moduleRoots(Path workspaceRoot, Collection<Path> sourceDirs) {
    Set<String> roots = new LinkedHashSet<>();
    for (Path dir : sourceDirs) {
      Path absolute = dir.toAbsolutePath().normalize();
      String root = "";
      if (absolute.startsWith(workspaceRoot)) {
        String[] parts = workspaceRoot.relativize(absolute).toString().replace('\\', '/').split("/");
        for (int i = 0; i < parts.length; i++) {
          if (parts[i].equals("src")) {
            root = String.join("/", java.util.Arrays.copyOfRange(parts, 0, i));
            break;
          }
        }
      }
      roots.add(root);
    }
    return new ArrayList<>(roots);
  }

  private byte[] bytes(String className) {
    try {
      return classBytes.get(className);
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  /** The class name [id] starts with that has a class file, or null. */
  String fqn(String id) {
    int engine = id.indexOf(".[engine:");
    if (engine >= 0) {
      String name = id.substring(0, engine);
      return bytes(name) == null ? null : name;
    }
    for (int dot = id.lastIndexOf('.'); dot > 0; dot = id.lastIndexOf('.', dot - 1)) {
      String name = id.substring(0, dot);
      if (bytes(name) != null) return name;
    }
    return null;
  }

  /** The workspace-relative `/` path of the test source declaring [id], or null when it is not exactly one file. */
  String pathOf(String id) {
    String fqn = fqn(id);
    return fqn == null ? null : pathOfClass(fqn);
  }

  /** The same for a class name: its outer class's package and the class's `SourceFile` pick the file. */
  String pathOfClass(String fqn) {
    byte[] bytes = bytes(fqn);
    String sourceFile = bytes == null ? null : sourceFile(bytes);
    if (sourceFile == null) return null;
    String outer = fqn.indexOf('$') < 0 ? fqn : fqn.substring(0, fqn.indexOf('$'));
    String pkg = outer.contains(".") ? outer.substring(0, outer.lastIndexOf('.')) : "";
    List<String> matches = new ArrayList<>();
    for (Map.Entry<String, String> source : packageByPath.entrySet()) {
      String path = source.getKey();
      if (source.getValue().equals(pkg) && (path.equals(sourceFile) || path.endsWith("/" + sourceFile))) matches.add(path);
    }
    List<String> preferred = new ArrayList<>();
    for (String path : matches) {
      for (String root : preferredRoots) {
        if (root.isEmpty() || path.startsWith(root + "/")) {
          preferred.add(path);
          break;
        }
      }
    }
    List<String> pool = preferred.isEmpty() ? matches : preferred;
    return pool.size() == 1 ? pool.get(0) : null;
  }

  private static String sourceFile(byte[] bytes) {
    String[] name = new String[1];
    try {
      new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
        @Override
        public void visitSource(String source, String debug) {
          name[0] = source;
        }
      }, ClassReader.SKIP_CODE | ClassReader.SKIP_FRAMES);
    } catch (RuntimeException e) {
      return null;
    }
    return name[0];
  }

  /**
   * The ids that resolve, by file path, each once with a name unique within its file: the id without its class name
   * prefix, or, when two ids of a file would share that, the id without its package. Every id of a file shares one
   * package, so the second form is unique. A name depends on the other ids of the run, never on another run's.
   */
  Map<String, Map<String, String>> group(Collection<String> ids) {
    Map<String, Map<String, String>> byPath = new TreeMap<>();
    Map<String, String> fqnOf = new TreeMap<>();
    for (String id : new TreeSet<>(ids)) {
      String path = pathOf(id);
      if (path == null) continue;
      String fqn = fqn(id);
      fqnOf.put(id, fqn);
      byPath.computeIfAbsent(path, k -> new TreeMap<>()).put(id, withoutPrefix(id, fqn));
    }
    for (Map<String, String> names : byPath.values()) {
      Map<String, Integer> count = new TreeMap<>();
      names.values().forEach(n -> count.merge(n, 1, Integer::sum));
      for (Map.Entry<String, String> entry : names.entrySet()) {
        if (count.get(entry.getValue()) > 1) entry.setValue(withoutPackage(entry.getKey(), fqnOf.get(entry.getKey())));
      }
    }
    return byPath;
  }

  private static String withoutPrefix(String id, String fqn) {
    return id.length() > fqn.length() + 1 ? id.substring(fqn.length() + 1) : id;
  }

  private static String withoutPackage(String id, String fqn) {
    int dot = fqn.lastIndexOf('.');
    return dot < 0 ? id : id.substring(dot + 1);
  }
}
