package spike.pit;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.stream.Collectors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.pitest.classpath.ClassPath;
import org.pitest.mutationtest.DetectionStatus;
import org.pitest.mutationtest.config.ReportOptions;
import org.pitest.mutationtest.MutationResult;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.MutationIdentifier;

/** Spike: PIT mutants as report-schema MutantResult JSON, and the shared events file. */
final class Mutants {
  private static Path eventsFile;
  private static Map<String, List<String>> sourceLines = new HashMap<>();

  private Mutants() {}

  private static ClassPath classPath;
  private static final Map<String, String> smaps = new HashMap<>();

  /** Opens the events file once per JVM; the first opener truncates it. */
  static synchronized void open(ReportOptions options) {
    if (eventsFile != null) return;
    Properties props = options.getFreeFormProperties();
    classPath = options.getClassPath();
    eventsFile = Path.of(props.getProperty("eventsFile", "build/pit-events.ndjson"));
    try {
      Files.createDirectories(eventsFile.toAbsolutePath().getParent());
      Files.writeString(eventsFile, "");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static synchronized void emit(String json) {
    try {
      Files.writeString(eventsFile, json + "\n", StandardCharsets.UTF_8,
          java.nio.file.StandardOpenOption.APPEND);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Stable across runs: class, method, descriptor, instruction indexes and mutator. */
  static String id(MutationIdentifier id) {
    String indexes = id.getIndexes().stream().map(String::valueOf).collect(Collectors.joining("_"));
    String mutator = id.getMutator().substring(id.getMutator().lastIndexOf('.') + 1);
    return id.getClassName().asJavaName() + "#" + id.getLocation().getMethodName()
        + id.getLocation().getMethodDesc() + "@" + indexes + ":" + mutator;
  }

  /** Workspace-relative source path, found under one of PIT's source dirs. */
  static String path(MutationDetails d, Collection<Path> sourceDirs, Path workspaceRoot) {
    String name = d.getClassName().asJavaName();
    int dot = name.lastIndexOf('.');
    String pkgDir = dot < 0 ? "" : name.substring(0, dot).replace('.', '/') + "/";
    for (Path dir : sourceDirs) {
      Path candidate = dir.resolve(pkgDir + d.getFilename());
      if (Files.exists(candidate)) {
        return workspaceRoot.toAbsolutePath().normalize()
            .relativize(candidate.toAbsolutePath().normalize()).toString().replace('\\', '/');
      }
    }
    return pkgDir + d.getFilename();
  }

  static List<String> lines(Path workspaceRoot, String path) {
    return sourceLines.computeIfAbsent(path, p -> {
      try {
        return Files.readAllLines(workspaceRoot.resolve(p), StandardCharsets.UTF_8);
      } catch (IOException e) {
        return new ArrayList<>();
      }
    });
  }

  /**
   * Kotlin gives code inlined from another file (stdlib lambdas such as `any {}`) line numbers past
   * the end of the source file. The class's SMAP, stratum KotlinDebug, maps each such range back to
   * the call site: `23#1:33,3` means output lines 33..35 come from line 23 of file 1.
   * Spike shortcut: the SMAP text is found in the raw class bytes, not through a class reader.
   */
  static int callSite(MutationDetails d, int line) {
    String smap = smaps.computeIfAbsent(d.getClassName().asJavaName(), name -> {
      byte[] bytes;
      try {
        bytes = classPath.getClassData(name);
      } catch (IOException e) {
        return "";
      }
      if (bytes == null) return "";
      String raw = new String(bytes, StandardCharsets.ISO_8859_1);
      int debug = raw.indexOf("*S KotlinDebug");
      if (debug < 0) return "";
      int end = raw.indexOf("*E", debug);
      return raw.substring(debug, end < 0 ? raw.length() : end);
    });
    Matcher m = Pattern.compile("(\\d+)#\\d+(?:,\\d+)?:(\\d+)(?:,(\\d+))?").matcher(smap);
    while (m.find()) {
      int out = Integer.parseInt(m.group(2));
      int range = m.group(3) == null ? 1 : Integer.parseInt(m.group(3));
      if (line >= out && line < out + range) return Integer.parseInt(m.group(1));
    }
    return line;
  }

  static String status(DetectionStatus s) {
    switch (s) {
      case KILLED: return "Killed";
      case SURVIVED: return "Survived";
      case NO_COVERAGE: return "NoCoverage";
      case TIMED_OUT: return "Timeout";
      case NON_VIABLE: return "CompileError";
      case EQUIVALENT: return "Ignored";
      default: return "RuntimeError"; // MEMORY_ERROR, RUN_ERROR, NOT_STARTED, STARTED
    }
  }

  /** PIT reports no columns: the whole line, from column 1 to one past its last character. */
  static String mutant(MutationDetails d, Optional<MutationResult> r, Path workspaceRoot,
      String path) {
    List<String> src = lines(workspaceRoot, path);
    int pitLine = d.getLineNumber();
    int line = pitLine > src.size() ? callSite(d, pitLine) : pitLine;
    int endColumn = line >= 1 && line <= src.size() ? src.get(line - 1).length() + 1 : 2;
    StringBuilder b = new StringBuilder("{");
    b.append("\"id\":").append(Json.str(id(d.getId())));
    b.append(",\"mutatorName\":").append(Json.str(
        d.getMutator().substring(d.getMutator().lastIndexOf('.') + 1)));
    b.append(",\"description\":").append(Json.str(d.getDescription()));
    b.append(",\"location\":{\"start\":{\"line\":").append(line).append(",\"column\":1}")
        .append(",\"end\":{\"line\":").append(line).append(",\"column\":").append(endColumn)
        .append("}}");
    b.append(",\"pit\":{\"line\":").append(pitLine).append(",\"method\":").append(Json.str(d.getMethod()))
        .append(",\"indexes\":").append(d.getId().getIndexes())
        .append(",\"class\":").append(Json.str(d.getClassName().asJavaName()));
    if (r.isPresent()) {
      b.append(",\"status\":").append(Json.str(r.get().getStatus().name()))
          .append(",\"testsRun\":").append(r.get().getNumberOfTestsRun());
    }
    b.append("}");
    if (r.isEmpty()) {
      b.append(",\"status\":\"Pending\"");
    } else {
      MutationResult res = r.get();
      b.append(",\"status\":").append(Json.str(status(res.getStatus())));
      if (res.getStatus() == DetectionStatus.EQUIVALENT) {
        b.append(",\"statusReason\":\"equivalent\"");
      } else if (res.getKillingTest().isPresent()) {
        b.append(",\"statusReason\":").append(Json.str(res.getKillingTest().get()));
      }
      b.append(",\"testsCompleted\":").append(res.getNumberOfTestsRun());
      b.append(",\"killedBy\":").append(Json.strs(res.getKillingTests()));
      b.append(",\"coveredBy\":").append(Json.strs(res.getCoveringTests()));
    }
    return b.append("}").toString();
  }
}
