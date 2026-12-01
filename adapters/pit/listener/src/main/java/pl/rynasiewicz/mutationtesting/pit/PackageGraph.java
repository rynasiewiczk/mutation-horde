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
 * import or a fully-qualified name names no single file, so a dependency is coarser than a file: each source file
 * depends on every file of its own package and on every file of each package it imports or names in full. A
 * dependency that over-approximates only makes the controller test more. A file this class cannot read depends on
 * every file and every file on it, and says so on the note sink; the graph never goes quiet about it.
 *
 * <p>The output keeps those closures but not their size: the files of a package form a ring (each file has one edge
 * to the next, the last to the first), and a file that depends on another package has one edge to that package's
 * first file. Every file then reaches exactly what the dense package-level graph reaches, with O(files + imports)
 * edges instead of O(files squared) for a large package. The unreadable files form one more ring whose first file
 * links both ways with every package's first file. A hop count over this graph (`staleness.transitiveDepth`) counts
 * ring hops, not package steps.
 *
 * <p>A package is matched by the longest known-package prefix, on segment boundaries, so `a.b` never matches `a.bc`.
 * Packages that no scanned file declares (the JDK, libraries) give no edge.
 */
final class PackageGraph {
  private PackageGraph() {}

  /** Directory names that are build output when they sit outside every `src` folder. */
  private static final Set<String> OUTPUT_DIRS = Set.of("build", "target", "out", ".gradle", ".git", ".idea", ".mutation", "node_modules");

  /** A package declaration, after any annotations on its line (`@NonNullApi package a.b;`). */
  private static final Pattern PACKAGE =
      Pattern.compile("(?m)^[ \\t]*(?:@[\\w.:]+(?:\\([^)\\n]*\\))?[ \\t]+)*package[ \\t]+([\\w.`$]+)");
  /** The `package` keyword, looked for outside comments and strings when [PACKAGE] finds no declaration. */
  private static final Pattern PACKAGE_TOKEN = Pattern.compile("(?<![\\w$.])package(?![\\w$])");
  private static final Pattern STRING =
      Pattern.compile("\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'");
  private static final Pattern IMPORT =
      Pattern.compile("(?m)^[ \\t]*import[ \\t]+(?:static[ \\t]+)?([\\w.`$]+(?:\\.\\*)?)");
  private static final Pattern QUALIFIED = Pattern.compile("(?<![\\w$.])[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)+");

  /**
   * The `.java` and `.kt` files under [root] outside build output and resource folders (`src/<set>/resources`, often
   * deliberately invalid test data), by workspace-relative path; a file that is not valid UTF-8 maps to null.
   */
  static Map<String, String> read(Path root) throws IOException {
    Map<String, String> sources = new TreeMap<>();
    for (String path : names(root, false)) {
      sources.put(path, decode(Files.readAllBytes(root.resolve(path))));
    }
    return sources;
  }

  /**
   * The workspace-relative `/` paths of the files [read] would return, without reading any. With [skipMain] a
   * `src/main` subtree is not entered at all.
   */
  static List<String> names(Path root, boolean skipMain) throws IOException {
    List<String> names = new ArrayList<>();
    Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
      @Override
      public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
        if (dir.equals(root)) return FileVisitResult.CONTINUE;
        Path relative = root.relativize(dir);
        boolean underSrc = false;
        for (int i = 0; i < relative.getNameCount() - 1; i++) underSrc |= relative.getName(i).toString().equals("src");
        boolean output = OUTPUT_DIRS.contains(relative.getFileName().toString());
        int n = relative.getNameCount();
        boolean resources = n >= 3 && relative.getName(n - 1).toString().equals("resources")
            && relative.getName(n - 3).toString().equals("src");
        boolean main = skipMain && n >= 2 && relative.getName(n - 1).toString().equals("main")
            && relative.getName(n - 2).toString().equals("src");
        return (output && !underSrc) || resources || main ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
      }

      @Override
      public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
        String name = file.getFileName().toString();
        if (attrs.isRegularFile() && (name.endsWith(".java") || name.endsWith(".kt"))) {
          names.add(root.relativize(file).toString().replace('\\', '/'));
        }
        return FileVisitResult.CONTINUE;
      }
    });
    return names;
  }

  /** The package a file declares ("" for none), or null when [text] is null or cannot be parsed. */
  static String packageOf(String path, String text) {
    if (text == null) return null;
    Parsed file = parse(path, text);
    return file.problem == null ? file.pkg : null;
  }

  /** [bytes] as UTF-8 without a leading byte order mark (Java's decoder keeps it), or null when not valid UTF-8. */
  static String decode(byte[] bytes) {
    try {
      String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
      return text.startsWith("﻿") ? text.substring(1) : text;
    } catch (CharacterCodingException e) {
      return null;
    }
  }

  /** Each file's package-level dependencies, before they are written as edges. */
  static final class Resolved {
    /** Every scanned path, sorted. */
    final Set<String> all = new TreeSet<>();
    /** Parsed files by declared package, each list sorted. */
    final Map<String, List<String>> filesOf = new TreeMap<>();
    /** For each parsed file, the scanned packages it depends on other than its own. */
    final Map<String, Set<String>> packagesOf = new TreeMap<>();
    /** Files that could not be read or parsed, sorted. */
    final List<String> unparseable = new ArrayList<>();
  }

  /** Resolves [sources] (workspace path to text; null text is an unreadable file); [notes] gets one line per fallback file. */
  static Resolved resolve(Map<String, String> sources, Consumer<String> notes) {
    Resolved r = new Resolved();
    Map<String, Parsed> parsed = new TreeMap<>();
    for (Map.Entry<String, String> source : new TreeMap<>(sources).entrySet()) {
      String path = source.getKey();
      r.all.add(path);
      String why = source.getValue() == null ? "it is not valid UTF-8 text" : null;
      Parsed file = why == null ? parse(path, source.getValue()) : null;
      if (file != null && file.problem != null) why = file.problem;
      if (why != null) {
        r.unparseable.add(path);
        notes.accept("list imports: " + path + " could not be parsed (" + why + "); it depends on every file and every file on it");
      } else {
        parsed.put(path, file);
      }
    }
    for (Map.Entry<String, Parsed> entry : parsed.entrySet()) {
      r.filesOf.computeIfAbsent(entry.getValue().pkg, k -> new ArrayList<>()).add(entry.getKey());
    }
    Set<String> known = new HashSet<>(r.filesOf.keySet());
    known.remove("");
    for (Map.Entry<String, Parsed> entry : parsed.entrySet()) {
      Set<String> packages = new TreeSet<>();
      for (String imported : entry.getValue().imports) addPrefix(known, imported, packages);
      Matcher qualified = QUALIFIED.matcher(entry.getValue().body);
      while (qualified.find()) addPrefix(known, qualified.group(), packages);
      packages.remove(entry.getValue().pkg);
      r.packagesOf.put(entry.getKey(), packages);
    }
    return r;
  }

  /**
   * The graph for [sources] (workspace path to text; null text is an unreadable file), written as rings (see the class
   * comment): every path is a key, with its edges sorted and without itself. [notes] receives one line per file that
   * fell back to all-to-all.
   */
  static Map<String, List<String>> build(Map<String, String> sources, Consumer<String> notes) {
    Resolved r = resolve(sources, notes);
    Map<String, Set<String>> edges = new TreeMap<>();
    for (String path : r.all) edges.put(path, new TreeSet<>());
    for (List<String> files : r.filesOf.values()) ring(files, edges);
    for (Map.Entry<String, Set<String>> entry : r.packagesOf.entrySet()) {
      for (String pkg : entry.getValue()) edges.get(entry.getKey()).add(r.filesOf.get(pkg).get(0));
    }
    if (!r.unparseable.isEmpty()) {
      ring(r.unparseable, edges);
      String bad = r.unparseable.get(0);
      for (List<String> files : r.filesOf.values()) {
        edges.get(bad).add(files.get(0));
        edges.get(files.get(0)).add(bad);
      }
    }
    Map<String, List<String>> graph = new TreeMap<>();
    for (Map.Entry<String, Set<String>> entry : edges.entrySet()) {
      entry.getValue().remove(entry.getKey());
      graph.put(entry.getKey(), new ArrayList<>(entry.getValue()));
    }
    return graph;
  }

  /** Links each of [files] to the next one and the last to the first. */
  private static void ring(List<String> files, Map<String, Set<String>> edges) {
    if (files.size() < 2) return;
    for (int i = 0; i < files.size(); i++) edges.get(files.get(i)).add(files.get((i + 1) % files.size()));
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
    } else if (PACKAGE_TOKEN.matcher(STRING.matcher(code).replaceAll("\"\"")).find()) {
      file.problem = "a package declaration this scan cannot read";
      return file;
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
