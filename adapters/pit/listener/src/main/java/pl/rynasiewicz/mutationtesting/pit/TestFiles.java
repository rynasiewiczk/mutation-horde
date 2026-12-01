package pl.rynasiewicz.mutationtesting.pit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
 * file named after it). When several files fit, the test class's own location decides: the file of the module (the
 * path before its `src` segment) that contains the class's location, the deepest such module; with no location, only a
 * single candidate is accepted. An id that does not resolve to exactly one file is left out, never guessed.
 *
 * <p>The workspace is indexed by file name only; a candidate's package is read the first time a class needs it, and
 * each class's bytes are read once, a miss included.
 */
final class TestFiles {
  /** The text of a workspace-relative source, null when it is not valid UTF-8. */
  interface Reader {
    String read(String path) throws IOException;
  }

  /** What one class file tells: its `SourceFile` and where it lives; both null for a class with no bytes. */
  private static final class Info {
    static final Info MISSING = new Info(null, null);
    final String sourceFile;
    final Path location;

    Info(String sourceFile, Path location) {
      this.sourceFile = sourceFile;
      this.location = location;
    }
  }

  private final Path workspaceRoot;
  private final ControllerRun.ClassBytes classBytes;
  private final ClassLocation classLocation;
  private final Reader reader;
  private final Map<String, List<String>> pathsByName = new HashMap<>();
  private final Map<String, Optional<String>> packages = new HashMap<>();
  private final Map<String, Info> infos = new HashMap<>();

  /** An index over [paths] (workspace-relative, `/`), reading a file only when a class names it as a candidate. */
  TestFiles(Path workspaceRoot, Collection<String> paths, Reader reader, ControllerRun.ClassBytes classBytes,
      ClassLocation classLocation) {
    this.workspaceRoot = canonical(workspaceRoot);
    this.reader = reader;
    this.classBytes = classBytes;
    this.classLocation = classLocation == null ? ClassLocation.NONE : classLocation;
    for (String raw : paths) {
      String path = raw.replace('\\', '/');
      if (underSrcMain(path)) continue;
      pathsByName.computeIfAbsent(path.substring(path.lastIndexOf('/') + 1), k -> new ArrayList<>()).add(path);
    }
  }

  /** An index over sources already in memory, as `PackageGraph.read` returns them. */
  TestFiles(Path workspaceRoot, Map<String, String> sources, ControllerRun.ClassBytes classBytes,
      ClassLocation classLocation) {
    this(workspaceRoot, sources.keySet(), memory(sources), classBytes, classLocation);
  }

  private static Reader memory(Map<String, String> sources) {
    Map<String, String> byPath = new HashMap<>();
    sources.forEach((path, text) -> byPath.put(path.replace('\\', '/'), text));
    return byPath::get;
  }

  /** An index over the test sources of [workspaceRoot]: one name-only walk that never enters `src/main`. */
  static TestFiles ofWorkspace(Path workspaceRoot, ControllerRun.ClassBytes classBytes, ClassLocation classLocation)
      throws IOException {
    Path root = workspaceRoot.toAbsolutePath().normalize();
    Reader reader = path -> PackageGraph.decode(Files.readAllBytes(root.resolve(path)));
    return new TestFiles(root, PackageGraph.names(root, true), reader, classBytes, classLocation);
  }

  /** [path] made absolute with symlinks and short names resolved when it exists (PIT canonicalises class path entries). */
  private static Path canonical(Path path) {
    Path absolute = path.toAbsolutePath().normalize();
    try {
      return absolute.toRealPath();
    } catch (IOException | RuntimeException e) {
      return absolute;
    }
  }

  private static boolean underSrcMain(String path) {
    String[] parts = path.split("/");
    for (int i = 0; i + 1 < parts.length; i++) {
      if (parts[i].equals("src") && parts[i + 1].equals("main")) return true;
    }
    return false;
  }

  /** What precedes the first `src` segment of [path] ("" when it has none or starts with it). */
  static String moduleRoot(String path) {
    String[] parts = path.split("/");
    for (int i = 0; i < parts.length - 1; i++) {
      if (parts[i].equals("src")) return String.join("/", java.util.Arrays.copyOfRange(parts, 0, i));
    }
    return "";
  }

  private Info info(String className) {
    return infos.computeIfAbsent(className, name -> {
      byte[] bytes;
      try {
        bytes = classBytes.get(name);
      } catch (IOException | RuntimeException e) {
        return Info.MISSING;
      }
      if (bytes == null) return Info.MISSING;
      Path location;
      try {
        location = classLocation.of(name);
      } catch (RuntimeException e) {
        location = null;
      }
      return new Info(sourceFile(bytes), location);
    });
  }

  /**
   * The class name [id] starts with that has a class file, or null. The method part is cut at its first `(` or `[`
   * before dots are probed, so a parameter type or a decimal in a parameterized name is never probed as a class.
   */
  String fqn(String id) {
    int engine = id.indexOf(".[engine:");
    if (engine >= 0) {
      String name = id.substring(0, engine);
      return info(name) == Info.MISSING ? null : name;
    }
    int cut = id.length();
    for (int i = 0; i < id.length(); i++) {
      char c = id.charAt(i);
      if (c == '(' || c == '[') {
        cut = i;
        break;
      }
    }
    String head = id.substring(0, cut);
    for (int dot = head.lastIndexOf('.'); dot > 0; dot = head.lastIndexOf('.', dot - 1)) {
      String name = head.substring(0, dot);
      if (info(name) != Info.MISSING) return name;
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
    Info info = info(fqn);
    if (info.sourceFile == null) return null;
    String outer = fqn.indexOf('$') < 0 ? fqn : fqn.substring(0, fqn.indexOf('$'));
    String pkg = outer.contains(".") ? outer.substring(0, outer.lastIndexOf('.')) : "";
    List<String> matches = new ArrayList<>();
    for (String path : pathsByName.getOrDefault(info.sourceFile, List.of())) {
      if (packageOf(path).filter(pkg::equals).isPresent()) matches.add(path);
    }
    return choose(matches, info.location);
  }

  private Optional<String> packageOf(String path) {
    return packages.computeIfAbsent(path, p -> {
      try {
        return Optional.ofNullable(PackageGraph.packageOf(p, reader.read(p)));
      } catch (IOException | RuntimeException e) {
        return Optional.empty();
      }
    });
  }

  /** The one of [matches] whose module is the deepest one containing [location]; with no usable location, the only match. */
  private String choose(List<String> matches, Path location) {
    String relative = relative(location);
    if (relative == null) return matches.size() == 1 ? matches.get(0) : null;
    String best = null;
    int bestLength = -1;
    boolean tie = false;
    for (String path : matches) {
      String root = moduleRoot(path);
      if (!(root.isEmpty() || relative.equals(root) || relative.startsWith(root + "/"))) continue;
      if (root.length() > bestLength) {
        best = path;
        bestLength = root.length();
        tie = false;
      } else if (root.length() == bestLength) {
        tie = true;
      }
    }
    return tie ? null : best;
  }

  /** [location] as a workspace-relative `/` path, or null when unknown or outside the workspace. */
  private String relative(Path location) {
    if (location == null) return null;
    Path absolute = canonical(location);
    if (!absolute.startsWith(workspaceRoot)) return null;
    return workspaceRoot.relativize(absolute).toString().replace('\\', '/');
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
      String fqn = fqn(id);
      String path = fqn == null ? null : pathOfClass(fqn);
      if (path == null) continue;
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
