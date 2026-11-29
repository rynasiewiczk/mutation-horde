package pl.rynasiewicz.mutationtesting.pit;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The import graph of a Java and Kotlin source tree at package level, for the controller's `listImports`.
 *
 * <p>References inside one package need no import, a Kotlin file's name need not match its classes, and a wildcard
 * import or a fully-qualified name names no single file, so an edge is coarser than a file: each source file depends
 * on every file of its own package and on every file of each package it imports or names in full. An edge that
 * over-approximates only makes the controller test more. A file this class cannot read gets edges to every file and
 * from every file, and says so on the note sink; the graph never goes quiet about it.
 *
 * <p>A package is matched by the longest known-package prefix, on segment boundaries, so `a.b` never matches `a.bc`.
 * Packages that no scanned file declares (the JDK, libraries) give no edge.
 */
final class PackageGraph {
  private PackageGraph() {}

  /** Directory names that are build output when they sit outside every `src` folder. */
  private static final Set<String> OUTPUT_DIRS = Set.of("build", "target", "out", ".gradle", ".git", ".idea", ".mutation", "node_modules");

  private static final Pattern PACKAGE = Pattern.compile("(?m)^[ \\t]*package[ \\t]+([\\w.`$]+)");
  private static final Pattern IMPORT =
      Pattern.compile("(?m)^[ \\t]*import[ \\t]+(?:static[ \\t]+)?([\\w.`$]+(?:\\.\\*)?)");
  private static final Pattern QUALIFIED = Pattern.compile("(?<![\\w$.])[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)+");

  /** The `.java` and `.kt` files under [root] outside build output, by workspace-relative path; a file that is not valid UTF-8 maps to null. */
  static Map<String, String> read(Path root) throws IOException {
    Map<String, String> sources = new TreeMap<>();
    Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
      @Override
      public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
        if (dir.equals(root)) return FileVisitResult.CONTINUE;
        Path relative = root.relativize(dir);
        boolean underSrc = false;
        for (int i = 0; i < relative.getNameCount() - 1; i++) underSrc |= relative.getName(i).toString().equals("src");
        boolean output = OUTPUT_DIRS.contains(relative.getFileName().toString());
        return output && !underSrc ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
      }

      @Override
      public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
        String name = file.getFileName().toString();
        if (!attrs.isRegularFile() || !(name.endsWith(".java") || name.endsWith(".kt"))) return FileVisitResult.CONTINUE;
        sources.put(root.relativize(file).toString().replace('\\', '/'), decode(Files.readAllBytes(file)));
        return FileVisitResult.CONTINUE;
      }
    });
    return sources;
  }

  /** The package a file declares ("" for none), or null when [text] is null or cannot be parsed. */
  static String packageOf(String path, String text) {
    if (text == null) return null;
    Parsed file = parse(path, text);
    return file.problem == null ? file.pkg : null;
  }

  private static String decode(byte[] bytes) {
    try {
      return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
    } catch (CharacterCodingException e) {
      return null;
    }
  }

  /**
   * The graph for [sources] (workspace path to text; null text is an unreadable file): every path is a key, with its
   * dependencies sorted and without itself. [notes] receives one line per file that fell back to all-to-all.
   */
  static Map<String, List<String>> build(Map<String, String> sources, Consumer<String> notes) {
    Map<String, Parsed> parsed = new TreeMap<>();
    List<String> unparseable = new ArrayList<>();
    for (Map.Entry<String, String> source : sources.entrySet()) {
      String path = source.getKey();
      String why = source.getValue() == null ? "it is not valid UTF-8 text" : null;
      Parsed file = why == null ? parse(path, source.getValue()) : null;
      if (file != null && file.problem != null) why = file.problem;
      if (why != null) {
        unparseable.add(path);
        notes.accept("list imports: " + path + " could not be parsed (" + why + "); it depends on every file and every file on it");
      } else {
        parsed.put(path, file);
      }
    }
    Map<String, List<String>> filesOf = new HashMap<>();
    for (Map.Entry<String, Parsed> entry : parsed.entrySet()) {
      filesOf.computeIfAbsent(entry.getValue().pkg, k -> new ArrayList<>()).add(entry.getKey());
    }
    Set<String> known = new HashSet<>(filesOf.keySet());
    known.remove("");

    Map<String, Set<String>> edges = new TreeMap<>();
    for (String path : sources.keySet()) edges.put(path, new TreeSet<>());
    for (Map.Entry<String, Parsed> entry : parsed.entrySet()) {
      String path = entry.getKey();
      Set<String> mine = edges.get(path);
      Set<String> packages = new HashSet<>();
      packages.add(entry.getValue().pkg);
      for (String imported : entry.getValue().imports) addPrefix(known, imported, packages);
      Matcher qualified = QUALIFIED.matcher(entry.getValue().body);
      while (qualified.find()) addPrefix(known, qualified.group(), packages);
      for (String pkg : packages) {
        List<String> files = filesOf.get(pkg);
        if (files != null) mine.addAll(files);
      }
      mine.remove(path);
    }
    for (String bad : unparseable) {
      for (String other : sources.keySet()) {
        if (other.equals(bad)) continue;
        edges.get(bad).add(other);
        edges.get(other).add(bad);
      }
    }
    Map<String, List<String>> graph = new TreeMap<>();
    for (Map.Entry<String, Set<String>> entry : edges.entrySet()) graph.put(entry.getKey(), new ArrayList<>(entry.getValue()));
    return graph;
  }

  /** Adds the longest known package that [name] starts with, on a segment boundary, to [into]. */
  private static void addPrefix(Set<String> known, String name, Set<String> into) {
    String candidate = name.endsWith(".*") ? name.substring(0, name.length() - 2) : name;
    while (true) {
      if (known.contains(candidate)) {
        into.add(candidate);
        return;
      }
      int dot = candidate.lastIndexOf('.');
      if (dot < 0) return;
      candidate = candidate.substring(0, dot);
    }
  }

  private static final class Parsed {
    String pkg = "";
    final List<String> imports = new ArrayList<>();
    String body = "";
    String problem;
  }

  private static Parsed parse(String path, String text) {
    Parsed file = new Parsed();
    String code = stripComments(text, path.endsWith(".kt"));
    if (code == null) {
      file.problem = "an unterminated comment or string";
      return file;
    }
    Matcher pkg = PACKAGE.matcher(code);
    StringBuilder body = new StringBuilder(code);
    if (pkg.find()) {
      file.pkg = pkg.group(1).replace("`", "");
      blank(body, pkg.start(), pkg.end());
    }
    Matcher imports = IMPORT.matcher(code);
    while (imports.find()) {
      file.imports.add(imports.group(1).replace("`", ""));
      blank(body, imports.start(), imports.end());
    }
    file.body = body.toString().replace("`", "");
    return file;
  }

  private static void blank(StringBuilder text, int from, int to) {
    for (int i = from; i < to; i++) if (text.charAt(i) != '\n') text.setCharAt(i, ' ');
  }

  /**
   * [text] without comments, keeping line breaks and string contents (a class name in a string is a reference). Kotlin
   * block comments nest, Java's do not. Null when a block comment or a block string never closes.
   */
  static String stripComments(String text, boolean nesting) {
    StringBuilder out = new StringBuilder(text.length());
    int i = 0;
    int n = text.length();
    while (i < n) {
      char c = text.charAt(i);
      char next = i + 1 < n ? text.charAt(i + 1) : '\0';
      if (c == '/' && next == '/') {
        while (i < n && text.charAt(i) != '\n') i++;
      } else if (c == '/' && next == '*') {
        int depth = 1;
        i += 2;
        while (i < n && depth > 0) {
          if (text.startsWith("*/", i)) {
            depth--;
            i += 2;
          } else if (nesting && text.startsWith("/*", i)) {
            depth++;
            i += 2;
          } else {
            if (text.charAt(i) == '\n') out.append('\n');
            i++;
          }
        }
        if (depth > 0) return null;
        out.append(' ');
      } else if (c == '"' && text.startsWith("\"\"\"", i)) {
        int end = text.indexOf("\"\"\"", i + 3);
        if (end < 0) return null;
        out.append(text, i, end + 3);
        i = end + 3;
      } else if (c == '"' || c == '\'' || c == '`') {
        int start = i++;
        while (i < n && text.charAt(i) != c && text.charAt(i) != '\n') i += text.charAt(i) == '\\' ? 2 : 1;
        if (i < n && text.charAt(i) == c) i++;
        out.append(text, start, Math.min(i, n));
      } else {
        out.append(c);
        i++;
      }
    }
    return out.toString();
  }

  /** The graph as a JSON object with its keys and edges in sorted order, so the output is stable. */
  static String json(Map<String, List<String>> graph) {
    StringBuilder out = new StringBuilder("{");
    boolean first = true;
    for (Map.Entry<String, List<String>> entry : new TreeMap<>(graph).entrySet()) {
      if (!first) out.append(',');
      first = false;
      List<String> edges = new ArrayList<>(entry.getValue());
      Collections.sort(edges);
      out.append(Json.str(entry.getKey())).append(':').append(Json.strs(edges));
    }
    return out.append('}').toString();
  }
}
