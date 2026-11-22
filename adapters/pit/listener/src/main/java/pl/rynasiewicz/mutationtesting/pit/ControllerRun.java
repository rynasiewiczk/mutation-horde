package pl.rynasiewicz.mutationtesting.pit;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.pitest.classpath.ClassPath;
import org.pitest.coverage.TestInfo;
import org.pitest.mutationtest.MutationResult;
import org.pitest.mutationtest.config.ReportOptions;
import org.pitest.mutationtest.engine.MutationDetails;

/**
 * The run's settings and shared state in PIT's main process, from PIT's free-form plugin
 * properties: `eventsFile`, `reportPath`, `workspaceRoot`, `target` (comma-separated
 * workspace-relative files or directories; empty means everything), `tests` (comma-separated
 * workspace-relative test files; empty means every test) and `excludeDescriptions` (a regex over
 * mutant descriptions).
 */
final class ControllerRun {
  private static ControllerRun current;

  final Path eventsFile;
  final Path reportPath;
  final Path workspaceRoot;
  private final ChangedLines changedLines;
  private final MutatorSelection mutators;
  private final IgnoreRules ignores;
  private final Map<String, List<String>> ignoredByFile = new TreeMap<>();
  private final List<String> targets;
  private final List<String> tests;
  private final String excludeDescriptions;
  private final Collection<Path> sourceDirs;
  private final ClassBytes classBytes;
  private final Map<String, List<String>> sources = new HashMap<>();
  private final Map<String, Smap> smaps = new HashMap<>();
  private final CallSlices calls;
  private final Map<String, InlineMarkers> markers = new HashMap<>();
  private final Set<String> unreadableClasses = new HashSet<>();
  private final List<String> markerWarnings = new ArrayList<>();
  private final Set<String> reportedCallFailures = new HashSet<>();
  private int unmapped;
  private int reportedUnmapped;

  ControllerRun(Properties props, Collection<Path> sourceDirs, ClassPath classPath) {
    this(props, sourceDirs, classPath, System.getenv());
  }

  ControllerRun(Properties props, Collection<Path> sourceDirs, ClassPath classPath,
      Map<String, String> env) {
    this(props, sourceDirs, classPath == null ? name -> null : classPath::getClassData, env);
  }

  /** The bytes of a class by Java name, null when unknown. */
  interface ClassBytes {
    byte[] get(String className) throws IOException;
  }

  ControllerRun(Properties props, Collection<Path> sourceDirs, ClassBytes classBytes,
      Map<String, String> env) {
    this.changedLines = ChangedLines.fromEnv(env);
    this.mutators = MutatorSelection.fromEnv(env);
    this.eventsFile = Path.of(required(props, "eventsFile"));
    this.reportPath = Path.of(required(props, "reportPath"));
    this.workspaceRoot = Path.of(required(props, "workspaceRoot")).toAbsolutePath().normalize();
    this.ignores = IgnoreRules.read(workspaceRoot);
    this.targets = list(props.getProperty("target", "")).stream()
        .map(t -> t.replaceAll("/+$", "")).collect(Collectors.toList());
    this.tests = list(props.getProperty("tests", "")).stream()
        .map(t -> t.replace('\\', '/').replaceAll("\\.[^./]+$", ""))
        .collect(Collectors.toList());
    String exclude = props.getProperty("excludeDescriptions", "");
    this.excludeDescriptions = exclude.isEmpty() ? null : exclude;
    this.sourceDirs = sourceDirs;
    this.classBytes = classBytes == null ? name -> null : classBytes;
    this.calls = new CallSlices(this.classBytes);
  }

  /** Warnings about `mutation-ignore.json`: a malformed file, a rejected rule, an unknown mutator. */
  List<String> ignoreWarnings() {
    return ignores.warnings;
  }

  /** Why the run is partial because of the ignore file, or null. */
  String partialReason() {
    return ignores.partialReason();
  }

  /** The `path` rule or inline marker that ignores the mutant, or null; a rule wins. */
  synchronized Ignore ignoredBy(MutationDetails d) {
    String path = path(d);
    IgnoreRules.Rule rule = ignores.firstMatch(path, simpleMutator(d), r -> calls.matches(r, d));
    if (rule != null) return rule;
    return markersOf(path, d.getClassName().asJavaName()).find(reportLine(d), simpleMutator(d));
  }

  /**
   * The markers of the source file at [path], read once per file. A class whose source cannot be
   * found warns once, naming the class: its markers cannot be honoured, and the mutants are tested.
   */
  private InlineMarkers markersOf(String path, String className) {
    List<String> source = lines(path);
    if (source.isEmpty()) {
      if (unreadableClasses.add(className)) {
        markerWarnings.add("pit: source " + path + " of " + className + " was not found under the"
            + " source directories; inline markers in it were not read");
      }
      return InlineMarkers.NONE;
    }
    return markers.computeIfAbsent(path, p -> {
      InlineMarkers parsed = InlineMarkers.parse(p, source, p.endsWith(".kt"));
      markerWarnings.addAll(parsed.warnings);
      return parsed;
    });
  }

  /**
   * The warnings about inline markers and call rules raised since the last call: a marker that
   * cannot be used, a source that was not found, a class or method whose bytecode could not be read.
   */
  synchronized List<String> takeMarkerWarnings() {
    List<String> out = new ArrayList<>(markerWarnings);
    markerWarnings.clear();
    for (String failure : calls.failures()) {
      if (reportedCallFailures.add(failure)) {
        out.add("pit: call rules were not applied to " + failure + ": its bytecode could not be read");
      }
    }
    return out;
  }

  /** The source line a mutant is reported on: PIT's line, or the call site of an inlined one. */
  int reportLine(MutationDetails d) {
    int line = d.getLineNumber();
    return line > lines(path(d)).size() ? smap(d.getClassName().asJavaName()).callSite(line) : line;
  }

  private static String simpleMutator(MutationDetails d) {
    String m = d.getMutator();
    return m.substring(m.lastIndexOf('.') + 1);
  }

  /** Records [d] as ignored by [rule] for the final report and returns its mutant JSON. */
  synchronized String recordIgnored(MutationDetails d, Ignore ignore) {
    String mutant = Mutants.ignored(d, ignore.statusReason(), lines(path(d)),
        () -> smap(d.getClassName().asJavaName()));
    ignoredByFile.computeIfAbsent(path(d), k -> new ArrayList<>()).add(mutant);
    return mutant;
  }

  /** The ignored mutants recorded so far, by workspace-relative file. */
  synchronized Map<String, List<String>> ignoredMutants() {
    Map<String, List<String>> copy = new TreeMap<>();
    ignoredByFile.forEach((k, v) -> copy.put(k, new ArrayList<>(v)));
    return copy;
  }

  /** The comma-separated entries of [value], trimmed, empty ones dropped. */
  private static List<String> list(String value) {
    return Arrays.stream(value.split(",")).map(String::trim).filter(t -> !t.isEmpty())
        .collect(Collectors.toList());
  }

  /** The run opened in this process, or null before the plan interceptor opens it. */
  static synchronized ControllerRun current() {
    return current;
  }

  private static String required(Properties props, String key) {
    String value = props.getProperty(key);
    if (value == null || value.isEmpty()) {
      throw new IllegalStateException("PIT plugin property '" + key + "' is required by the"
          + " mutation controller listener (pluginConfiguration / features)");
    }
    return value;
  }

  /** One per PIT main process; the first caller truncates the events file. */
  static synchronized ControllerRun open(ReportOptions options) {
    if (current == null) {
      current = new ControllerRun(options.getFreeFormProperties(), options.getSourcePaths(),
          options.getClassPath());
      try {
        Files.createDirectories(current.eventsFile.toAbsolutePath().getParent());
        Files.writeString(current.eventsFile, "");
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    return current;
  }

  synchronized void emit(String json) {
    try {
      Files.writeString(eventsFile, json + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /**
   * Warnings about the mutator selection: unknown names, and an engine other than `controller`,
   * which would leave the selection unapplied.
   */
  List<String> selectionWarnings(String mutationEngine) {
    if (mutators == null) return List.of();
    List<String> all = new java.util.ArrayList<>(mutators.warnings());
    if (!ControllerEngineFactory.NAME.equals(mutationEngine)) {
      all.add("pit: mutators selection is not applied; set mutationEngine = \""
          + ControllerEngineFactory.NAME + "\" in the build");
    }
    return all;
  }

  /**
   * Whether the mutant is in the run: inside a target, not excluded by description and, in a diff
   * run (`MUTATION_CHANGED_LINES` set), on a changed line.
   */
  synchronized boolean keeps(MutationDetails d) {
    if (excludeDescriptions != null && d.getDescription().matches(excludeDescriptions)) return false;
    String path = path(d);
    if (changedLines != null && !onChangedLine(d, path)) return false;
    if (targets.isEmpty()) return true;
    return targets.stream().anyMatch(t -> path.equals(t) || path.startsWith(t + "/"));
  }

  /**
   * Whether the mutant's report line (PIT's line mapped through the SMAP, as in the report) is
   * changed. A line that cannot be mapped is dropped and counted ([unmapped]): the report would
   * show PIT's raw line, which the controller's own line cut then drops, so keeping it would test
   * a mutant that is never reported or gated.
   */
  private boolean onChangedLine(MutationDetails d, String path) {
    int line = d.getLineNumber();
    if (line > lines(path).size()) {
      Smap smap = smap(d.getClassName().asJavaName());
      if (!smap.covers(line)) {
        unmapped++;
        return false;
      }
      line = smap.callSite(line);
    }
    return changedLines.contains(path, line);
  }

  /** The number of mutants [keeps] dropped because their line could not be mapped to a source line. */
  synchronized int unmapped() {
    return unmapped;
  }

  /**
   * The stderr note for the mutants dropped as unmapped since the last call, or null when there
   * are none. The run is shared by every class's interceptor, so the cumulative count would repeat.
   */
  synchronized String takeUnmappedNote() {
    int delta = unmapped - reportedUnmapped;
    reportedUnmapped = unmapped;
    if (delta == 0) return null;
    return "mutation controller: dropped " + delta
        + " mutant(s) whose line cannot be mapped to a source line (no SMAP range)";
  }

  /**
   * Whether [test] belongs to one of the `tests` files: its top-level class, as a path, ends one
   * of them at a directory boundary (`a.b.CTest$Nested` matches `src/test/kotlin/a/b/CTest.kt`).
   */
  boolean runsTest(TestInfo test) {
    if (tests.isEmpty()) return true;
    String name = TestInfo.toDefiningClassName().apply(test).asJavaName();
    int nested = name.indexOf('$');
    String path = (nested < 0 ? name : name.substring(0, nested)).replace('.', '/');
    return tests.stream().anyMatch(t -> t.equals(path) || t.endsWith("/" + path));
  }

  /** Workspace-relative `/` source path, found under one of PIT's source directories. */
  String path(MutationDetails d) {
    String name = d.getClassName().asJavaName();
    int dot = name.lastIndexOf('.');
    String pkgDir = dot < 0 ? "" : name.substring(0, dot).replace('.', '/') + "/";
    for (Path dir : sourceDirs) {
      Path candidate = dir.resolve(pkgDir + d.getFilename());
      if (Files.exists(candidate)) {
        return workspaceRoot.relativize(candidate.toAbsolutePath().normalize()).toString()
            .replace('\\', '/');
      }
    }
    return pkgDir + d.getFilename();
  }

  synchronized List<String> lines(String path) {
    return sources.computeIfAbsent(path, p -> {
      try {
        return Files.readAllLines(workspaceRoot.resolve(p), StandardCharsets.UTF_8);
      } catch (IOException e) {
        return new ArrayList<>();
      }
    });
  }

  String mutant(MutationDetails d, Optional<MutationResult> result) {
    return Mutants.json(d, result, lines(path(d)), () -> smap(d.getClassName().asJavaName()));
  }

  private synchronized Smap smap(String className) {
    return smaps.computeIfAbsent(className, name -> {
      try {
        return Smap.fromClass(classBytes.get(name));
      } catch (IOException | RuntimeException e) {
        return Smap.EMPTY;
      }
    });
  }
}
