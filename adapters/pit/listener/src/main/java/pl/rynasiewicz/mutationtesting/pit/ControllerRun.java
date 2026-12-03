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
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.pitest.mutationtest.DetectionStatus;
import org.pitest.classpath.ClassPath;
import org.pitest.coverage.TestInfo;
import org.pitest.mutationtest.MutationResult;
import org.pitest.mutationtest.config.ReportOptions;
import org.pitest.mutationtest.engine.MutationDetails;

/**
 * The run's settings and shared state in PIT's main process, from PIT's free-form plugin
 * properties: `eventsFile`, `reportPath`, `workspaceRoot`, `target` (comma-separated
 * workspace-relative files or directories; empty means everything), `tests` (workspace-relative
 * test files separated by ',' or ';'; empty means every test) and `excludeDescriptions` (a regex over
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
  private final ClassLocation classLocation;
  private final Map<String, List<String>> sources = new HashMap<>();
  private final Map<String, Smap> smaps = new HashMap<>();
  static final String RERUN_ENV = "MUTATION_RERUN";
  static final String AUDIT_ENV = "MUTATION_AUDIT";
  /** `1` on an Audit run over hand-narrowed tests: a survivor then proves nothing (ADR 0027). */
  static final String TESTS_NARROWED_ENV = "MUTATION_TESTS_NARROWED";

  private final CallSlices calls;
  private final boolean mutantRun;
  private final Rerun rerun;
  private final boolean audit;
  private final boolean testsNarrowed;
  private boolean warnedAuditIgnored;
  private final String baselineHandoff;
  private Set<String> extraClasses = Set.of();
  private boolean unionDecided;
  private boolean namesMutators;
  private final Set<String> unresolvedNames = new HashSet<>();
  private final Set<Integer> matchedRules = new HashSet<>();
  private final Set<String> matchedMarkers = new HashSet<>();
  private final Set<String> coveredFiles = new TreeSet<>();
  private final Set<String> testIds = new TreeSet<>();
  private final Map<String, Optional<String>> resolvedClasses = new HashMap<>();
  private TestFiles testIndex;
  private String testIndexFailure;
  private String testFilesProblem;
  private final Map<String, InlineMarkers> markers = new TreeMap<>();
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
    this(props, sourceDirs, classPath == null ? name -> null : classPath::getClassData, ClassLocation.of(classPath), env);
  }

  /** The bytes of a class by Java name, null when unknown. */
  interface ClassBytes {
    byte[] get(String className) throws IOException;
  }

  ControllerRun(Properties props, Collection<Path> sourceDirs, ClassBytes classBytes,
      Map<String, String> env) {
    this(props, sourceDirs, classBytes, ClassLocation.NONE, env);
  }

  ControllerRun(Properties props, Collection<Path> sourceDirs, ClassBytes classBytes, ClassLocation classLocation,
      Map<String, String> env) {
    this.classLocation = classLocation == null ? ClassLocation.NONE : classLocation;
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
    String rerun = env.get(RERUN_ENV);
    this.mutantRun = rerun != null && !rerun.isBlank();
    this.rerun = mutantRun ? readRerun(rerun) : null;
    this.audit = "1".equals(env.get(AUDIT_ENV));
    this.testsNarrowed = audit && "1".equals(env.get(TESTS_NARROWED_ENV));
    this.baselineHandoff = env.get(Launcher.HANDOFF_ENV);
  }

  /** The mutant a re-run names: its id and the source line text it must still sit on. */
  private static final class Rerun {
    final String id;
    final String original;

    Rerun(String id, String original) {
      this.id = id;
      this.original = original;
    }
  }

  /**
   * Reads the `MUTATION_RERUN` file `{"id", "original", "flaky": [...]}`. A missing, unreadable or
   * malformed file is an error, never a whole-file run. `flaky` is ignored: PIT has no reused result
   * to confirm.
   */
  private static Rerun readRerun(String file) {
    Object json;
    try {
      json = MiniJson.parse(Files.readString(Path.of(file), StandardCharsets.UTF_8));
    } catch (IOException | RuntimeException e) {
      throw new IllegalStateException("pit: the re-run file " + file + " cannot be read: " + e.getMessage(), e);
    }
    Object id = json instanceof Map ? ((Map<?, ?>) json).get("id") : null;
    Object original = json instanceof Map ? ((Map<?, ?>) json).get("original") : null;
    if (!(id instanceof String) || ((String) id).isEmpty() || !(original instanceof String)) {
      throw new IllegalStateException("pit: the re-run file " + file
          + " must be {\"id\": string, \"original\": string, \"flaky\": [...]}");
    }
    return new Rerun((String) id, ((String) original).replace("\r", ""));
  }

  /** Warnings about `mutation-ignore.json`: a malformed file, a rejected rule, an unknown mutator. */
  List<String> ignoreWarnings() {
    return ignores.warnings;
  }

  /** Why the run is partial because of the ignore file, or null. */
  String partialReason() {
    return ignores.partialReason();
  }

  /**
   * The `path` or `call` rule or inline marker that ignores the mutant, or null; a rule wins, in
   * file order. Every rule and marker that covers the mutant counts as used, so a second one that
   * overlaps the first is not reported stale, and the mutant's file counts as covered by the run.
   */
  synchronized Ignore ignoredBy(MutationDetails d) {
    String path = path(d);
    String mutator = simpleMutator(d);
    coveredFiles.add(path);
    InlineMarkers fileMarkers = markersOf(path, d.getClassName().asJavaName());
    Ignore first = null;
    for (IgnoreRules.Rule rule : ignores.rules) {
      boolean hit = rule.isCall() ? calls.matches(rule, d) : rule.matchesPath(path, mutator);
      if (!hit) continue;
      matchedRules.add(rule.index);
      if (first == null) first = rule;
    }
    int line = reportLine(d);
    for (InlineMarkers.Marker marker : fileMarkers.markers) {
      if (marker.targetLine != line || !marker.mutatorOk(mutator)) continue;
      matchedMarkers.add(marker.source());
      if (first == null) first = marker;
    }
    return first;
  }

  /**
   * The markers of the source file at [path], read once per file. A class whose source cannot be
   * found warns once, naming the class: its markers cannot be honoured, and the mutants are tested.
   */
  private InlineMarkers markersOf(String path, String className) {
    List<String> source = lines(path);
    if (source.isEmpty()) {
      unresolvedNames.add(path.substring(path.lastIndexOf('/') + 1));
      if (unreadableClasses.add(className)) {
        markerWarnings.add("pit: source " + path + " of " + className + " was not found under the"
            + " source directories; inline markers in it were not read");
      }
      return InlineMarkers.NONE;
    }
    return parsedMarkers(path, source);
  }

  private InlineMarkers parsedMarkers(String path, List<String> source) {
    return markers.computeIfAbsent(path, p -> {
      InlineMarkers parsed = InlineMarkers.parse(p, source, p.endsWith(".kt"));
      markerWarnings.addAll(parsed.warnings);
      return parsed;
    });
  }

  /**
   * Warnings for the rules and markers that matched no mutant in the files this run covers: every
   * source file in the target, with the mutants it has before changed lines, mutator selection and
   * re-run filters narrow them. A `path` rule is judged only when its glob covers a covered file; a
   * `call` rule only on a run without a target, which sees every class; a marker only in a covered
   * file. A single-mutant re-run covers nothing, so it warns about nothing.
   */
  synchronized List<String> staleWarnings() {
    List<String> out = new ArrayList<>();
    if (mutantRun) return out;
    // A file in the target counts as covered even when it has no mutants (a rule on it is stale).
    for (String path : sourceFiles()) {
      coveredFiles.add(path);
      List<String> source = lines(path);
      if (!source.isEmpty()) parsedMarkers(path, source);
    }
    // A file some class could not be matched to is judged by nobody: its rules and markers may be live.
    coveredFiles.removeIf(f -> unresolvedNames.contains(f.substring(f.lastIndexOf('/') + 1)));
    if (coveredFiles.isEmpty()) return out;
    for (IgnoreRules.Rule rule : ignores.rules) {
      if (matchedRules.contains(rule.index)) continue;
      String what;
      if (rule.isCall()) {
        if (!targets.isEmpty()) continue;
        what = "call \"" + rule.call + "\"";
      } else {
        if (coveredFiles.stream().noneMatch(rule::coversFile)) continue;
        what = "path \"" + rule.path + "\"";
      }
      out.add("pit: " + rule.source() + " (" + what + ") matched no mutant in the files this run covers;"
          + " it may be stale");
    }
    for (Map.Entry<String, InlineMarkers> file : markers.entrySet()) {
      if (!coveredFiles.contains(file.getKey())) continue;
      for (InlineMarkers.Marker marker : file.getValue().markers) {
        if (matchedMarkers.contains(marker.source())) continue;
        out.add("pit: " + marker.source() + " (inline marker) matched no mutant in the files this run"
            + " covers; it may be stale");
      }
    }
    return out;
  }

  /**
   * The mutator ids to add to PIT's `mutators` list [engineMutators] so that every mutator an
   * ignore rule or inline marker names is generated in this process, even one the selection
   * excludes or the defaults lack. Empty when nothing is missing. When not empty, mutants of
   * mutators outside [engineMutators] are dropped by [selected] before testing: they exist only so
   * a rule naming them can be judged.
   */
  synchronized List<String> unionExtras(Collection<String> engineMutators) {
    Set<String> active = MutatorSelection.activeClasses(engineMutators);
    Set<String> named = new java.util.LinkedHashSet<>();
    boolean unfiltered = false;
    for (IgnoreRules.Rule rule : ignores.rules) {
      named.addAll(rule.namedMutators());
      unfiltered |= !rule.hasMutatorFilter();
    }
    for (String path : sourceFiles()) {
      List<String> source = lines(path);
      if (source.stream().noneMatch(l -> l.contains("mutation-ignore"))) continue;
      for (InlineMarkers.Marker marker : parsedMarkers(path, source).markers) {
        named.addAll(marker.namedMutators());
        unfiltered |= !marker.hasMutatorFilter();
      }
    }
    // A rule or marker without a mutator filter covers every mutator PIT would generate by default.
    if (unfiltered) named.addAll(MutatorSelection.activeClasses(List.of()));
    unionDecided = true;
    namesMutators = !named.isEmpty();
    named.removeAll(active);
    if (named.isEmpty()) return List.of();
    extraClasses = named;
    return MutatorSelection.idsForClasses(named);
  }

  /** The workspace-relative Java and Kotlin sources under PIT's source directories that the target keeps. */
  private List<String> sourceFiles() {
    List<String> out = new ArrayList<>();
    for (Path dir : sourceDirs) {
      if (!Files.isDirectory(dir)) continue;
      try (java.util.stream.Stream<Path> walk = Files.walk(dir)) {
        walk.filter(Files::isRegularFile)
            .map(f -> workspaceRoot.relativize(f.toAbsolutePath().normalize()).toString().replace('\\', '/'))
            .filter(f -> f.endsWith(".java") || f.endsWith(".kt"))
            .filter(this::inTarget).forEach(out::add);
      } catch (IOException | RuntimeException e) {
        markerWarnings.add("pit: could not scan " + dir + " for inline markers: " + e.getMessage());
      }
    }
    return out;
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

  /**
   * The entries of [value] separated by ',' or ';', trimmed, empty ones dropped. The controller joins
   * `${tests}` with ';'; a pom's leading ',' keeps an empty value set.
   */
  private static List<String> list(String value) {
    return Arrays.stream(value.split("[,;]")).map(String::trim).filter(t -> !t.isEmpty())
        .collect(Collectors.toList());
  }

  /** Makes [run] the run of this process, as [open] does; for tests. */
  static synchronized void install(ControllerRun run) {
    current = run;
  }

  /** Forgets the run of this process, so the process reads as a minion; for tests. */
  static synchronized void uninstall() {
    current = null;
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
      current.emitBaselineHandoff();
    }
    return current;
  }

  /**
   * Emits what the launcher learned from the Unmutated test runs: its warnings and one `flakyTests`
   * event. A missing or unreadable file is a warning, never a failed run.
   */
  void emitBaselineHandoff() {
    if (baselineHandoff == null || baselineHandoff.isBlank()) return;
    try {
      Object json = MiniJson.parse(Files.readString(Path.of(baselineHandoff), StandardCharsets.UTF_8));
      Map<?, ?> map = (Map<?, ?>) json;
      for (Object w : (List<?>) map.get("warnings")) {
        emit("{\"type\":\"warning\",\"protocolVersion\":1,\"message\":" + Json.str((String) w) + "}");
      }
      List<String> flaky = new ArrayList<>();
      for (Object n : (List<?>) map.get("flaky")) flaky.add((String) n);
      if (!flaky.isEmpty()) emit("{\"type\":\"flakyTests\",\"protocolVersion\":1,\"names\":" + Json.strs(flaky) + "}");
    } catch (IOException | RuntimeException e) {
      emit("{\"type\":\"warning\",\"protocolVersion\":1,\"message\":"
          + Json.str("pit: the Unmutated test run result " + baselineHandoff + " cannot be read: " + e.getMessage()) + "}");
    }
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
   * run (`MUTATION_CHANGED_LINES` set), on a changed line, and not generated only to judge an
   * ignore rule (a mutator outside the active selection).
   */
  synchronized boolean keeps(MutationDetails d) {
    return inScope(d) && selected(d);
  }

  /** Whether the mutant is in the files and descriptions the run covers, before the narrowing filters. */
  synchronized boolean inScope(MutationDetails d) {
    if (excludeDescriptions != null && d.getDescription().matches(excludeDescriptions)) return false;
    return inTarget(path(d));
  }

  private boolean inTarget(String path) {
    if (targets.isEmpty()) return true;
    return targets.stream().anyMatch(t -> path.equals(t) || path.startsWith(t + "/"));
  }

  /**
   * Whether an in-scope mutant is tested: on a changed line in a diff run, and of a mutator the
   * selection leaves active when extra mutators were generated for ignore rules.
   */
  synchronized boolean selected(MutationDetails d) {
    if (rerun != null && !isRerunTarget(d)) return false;
    if (changedLines != null && !onChangedLine(d, path(d))) return false;
    // Only the mutators generated for the ignore rules are dropped, so a mutator this class does not
    // know (a third-party one, or `RemoveSwitchMutator_3`) is never lost.
    return extraClasses.isEmpty() || !extraClasses.contains(simpleMutator(d));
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

  /**
   * Whether [d] is the re-run's mutant: the id matches, and the whole source line it is reported on
   * (SMAP-mapped, CR removed) still equals `original`. A changed line yields no result, with a
   * warning naming it; an edit that only shifts the line does not.
   */
  private boolean isRerunTarget(MutationDetails d) {
    if (!rerun.id.equals(Mutants.id(d.getId()))) return false;
    String path = path(d);
    int line = reportLine(d);
    List<String> source = lines(path);
    String text = line >= 1 && line <= source.size() ? source.get(line - 1).replace("\r", "") : null;
    if (rerun.original.equals(text)) return true;
    markerWarnings.add("pit: re-run of " + rerun.id + " skipped: " + path + ":" + line
        + " changed since the mutant was recorded");
    return false;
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
    if (tests.stream().anyMatch(t -> t.equals(path) || t.endsWith("/" + path))) return true;
    return testPathOf(name).map(p -> tests.contains(p)).orElse(false);
  }

  /** The workspace path (no extension) of the test source declaring class [name], by the `SourceFile` rule; cached. */
  private synchronized Optional<String> testPathOf(String name) {
    TestFiles index = testFilesIndex();
    return resolvedClasses.computeIfAbsent(name, n -> {
      String path = index.pathOfClass(n);
      return path == null ? Optional.empty() : Optional.of(path.replaceAll("\\.[^./]+$", ""));
    });
  }

  /**
   * The workspace index, built once per run, at the first test or report that needs it. A failure to read or
   * parse the workspace gives an empty index (never a rebuild per test) and a [testFilesProblem].
   */
  private synchronized TestFiles testFilesIndex() {
    if (testIndex != null) return testIndex;
    try {
      testIndex = TestFiles.ofWorkspace(workspaceRoot, classBytes, classLocation);
    } catch (IOException | RuntimeException e) {
      testIndex = new TestFiles(workspaceRoot, Map.of(), classBytes, classLocation);
      testIndexFailure = e.toString();
    }
    return testIndex;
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
    Mutants.Audit auditOf = null;
    if (audit && result.isPresent()) {
      Ignore ignore = ignoredBy(d);
      if (ignore != null) auditOf = new Mutants.Audit(ignore.source(), ignore.auditId(), testsNarrowed);
      if (ignore != null && result.get().getStatus() == DetectionStatus.EQUIVALENT) warnAuditIgnored();
    }
    result.ifPresent(r -> {
      synchronized (this) {
        testIds.addAll(r.getKillingTests());
        testIds.addAll(r.getCoveringTests());
      }
    });
    return Mutants.json(d, result, lines(path(d)), () -> smap(d.getClassName().asJavaName()), auditOf);
  }

  /** An Audit run tests every mutant, so an Ignored one is unexpected; its verdict is inconclusive. Warned once per run. */
  private synchronized void warnAuditIgnored() {
    if (warnedAuditIgnored) return;
    warnedAuditIgnored = true;
    markerWarnings.add("pit: an Audit run reported a mutant an ignore covers as Ignored; its audit verdict is inconclusive");
  }

  /**
   * The test ids named by any mutant's `killedBy`/`coveredBy` so far, grouped by test source path with a
   * file-unique name each (ids that resolve to no single file are left out); null when no mutant named a test.
   * A failure to read the workspace gives null and a [takeTestFilesProblem].
   */
  synchronized Map<String, Map<String, String>> testFiles() {
    if (testIds.isEmpty()) return null;
    try {
      TestFiles index = testFilesIndex();
      if (testIndexFailure != null) {
        testFilesProblem = "the report has no testFiles, so its tests are not tied to files: " + testIndexFailure;
        return null;
      }
      return index.group(testIds);
    } catch (RuntimeException e) {
      testFilesProblem = "the report has no testFiles, so its tests are not tied to files: " + e;
      return null;
    }
  }

  /** The reason [testFiles] gave up, once; null when it did not. */
  synchronized String takeTestFilesProblem() {
    String problem = testFilesProblem;
    testFilesProblem = null;
    return problem;
  }

  /**
   * Whether the main process should have widened the mutator list for ignore rules but did not:
   * the engine is built by something other than the controller engine, or PIT asked for mutators
   * before the plan interceptor opened the run.
   */
  synchronized boolean unionMissing() {
    return !unionDecided && mutators != null && !ignores.rules.isEmpty();
  }

  /** Whether this is an audit run (`MUTATION_AUDIT=1`): ignored mutants are tested, not withheld. */
  boolean audit() {
    return audit;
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
