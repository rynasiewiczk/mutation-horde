package pl.rynasiewicz.mutationtesting.pit;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import pl.rynasiewicz.mutationtesting.pit.JUnitXml.Outcome;

/**
 * The adapter's `run` entry point (JDK only). Runs the build's test task `MUTATION_BASELINE_RUNS` times
 * with no mutation, then starts PIT, or ends the run as partial when the suite is red. Flaky names and
 * warnings reach the listener through the `MUTATION_BASELINE_HANDOFF` file, because the listener
 * truncates the events file when PIT starts.
 *
 * <pre>
 * Launcher --build=maven|gradle --wrapper=PATH --workspace=DIR --events=FILE --report=FILE --tests=CSV -- PIT-ARGV
 * </pre>
 */
public final class Launcher {
  static final String BASELINE_ENV = "MUTATION_BASELINE_RUNS";
  static final String HANDOFF_ENV = "MUTATION_BASELINE_HANDOFF";
  /** Set for the Unmutated test runs only, so a test can behave differently there. */
  static final String UNMUTATED_ENV = "MUTATION_UNMUTATED_RUN";
  private static final List<String> NO_TESTS_LINES =
      List.of("No tests were executed", "No tests found for given includes", "No tests matching");
  private static final String RED_SUITE_LINE = "did not pass without mutation";

  /** Starts a process in [dir] and returns its exit code and the lines it wrote (stdout and stderr). */
  interface Processes {
    Result run(List<String> argv, Path dir, Map<String, String> env);
  }

  static final class Result {
    final int exitCode;
    final boolean sawRedSuite;
    final boolean sawNoTests;

    Result(int exitCode, boolean sawRedSuite) {
      this(exitCode, sawRedSuite, false);
    }

    Result(int exitCode, boolean sawRedSuite, boolean sawNoTests) {
      this.exitCode = exitCode;
      this.sawRedSuite = sawRedSuite;
      this.sawNoTests = sawNoTests;
    }
  }

  static final class Config {
    String build;
    String wrapper;
    Path workspace;
    Path events;
    Path report;
    List<String> tests = List.of();
    List<String> pit = List.of();
  }

  private Launcher() {}

  public static void main(String[] args) {
    int code;
    try {
      code = run(parse(args), System.getenv(), Launcher::start);
    } catch (RuntimeException e) {
      System.err.println("pit launcher: " + e.getMessage());
      code = 2;
    }
    System.exit(code);
  }

  static Config parse(String[] args) {
    Config c = new Config();
    int i = 0;
    for (; i < args.length && !args[i].equals("--"); i++) {
      String a = args[i];
      int eq = a.indexOf('=');
      if (!a.startsWith("--") || eq < 0) throw new IllegalArgumentException("unexpected argument " + a);
      String v = a.substring(eq + 1);
      switch (a.substring(2, eq)) {
        case "build": c.build = v; break;
        case "wrapper": c.wrapper = v; break;
        case "workspace": c.workspace = Path.of(v); break;
        case "events": c.events = Path.of(v); break;
        case "report": c.report = Path.of(v); break;
        case "tests":
          c.tests = Stream.of(v.split("[;,]")).map(String::trim).filter(s -> !s.isEmpty()).collect(Collectors.toList());
          break;
        default: throw new IllegalArgumentException("unknown option " + a);
      }
    }
    if (i >= args.length || i + 1 == args.length) throw new IllegalArgumentException("the PIT command after -- is missing");
    c.pit = List.of(args).subList(i + 1, args.length);
    if (!"maven".equals(c.build) && !"gradle".equals(c.build)) throw new IllegalArgumentException("--build must be maven or gradle");
    if (c.wrapper == null || c.workspace == null || c.events == null || c.report == null) {
      throw new IllegalArgumentException("--wrapper, --workspace, --events and --report are required");
    }
    return c;
  }

  /** The run; returns the exit code the controller sees. */
  static int run(Config c, Map<String, String> env, Processes processes) {
    List<String> warnings = new ArrayList<>();
    int runs = runCount(env.get(BASELINE_ENV), warnings);
    boolean rerun = env.get(ControllerRun.RERUN_ENV) != null && !env.get(ControllerRun.RERUN_ENV).isBlank();
    Map<String, String> pitEnv = new java.util.HashMap<>();
    List<String> flaky = List.of();
    if (runs >= 2 && !rerun) {
      List<FlakyBaseline.Run> results = new ArrayList<>();
      Set<String> inRun = new TreeSet<>();
      Path reports = reportDir(c);
      for (int i = 0; i < runs; i++) {
        clear(reports);
        Result test = processes.run(testArgv(c), c.workspace, Map.of(UNMUTATED_ENV, "1"));
        int exit = test.exitCode;
        if (test.sawNoTests) {
          throw new IllegalStateException("Unmutated test run " + (i + 1) + ": the build ran no test; check the selected tests "
              + c.tests);
        }
        Map<String, Outcome> outcomes = null;
        try {
          outcomes = JUnitXml.readDirectory(reports);
        } catch (IllegalStateException e) {
          if (exit == 0) throw new IllegalStateException("Unmutated test run " + (i + 1) + ": " + e.getMessage(), e);
        }
        if (outcomes != null) {
          for (Map.Entry<String, Outcome> e : outcomes.entrySet()) {
            if (e.getValue() == Outcome.FLAKY) {
              inRun.add(e.getKey());
              e.setValue(Outcome.PASSED);
            }
          }
        }
        results.add(new FlakyBaseline.Run(exit, outcomes));
      }
      FlakyBaseline.Verdict v = FlakyBaseline.combine(results);
      warnings.addAll(v.warnings);
      if (v.allCrashed) {
        return partial(c, warnings, List.of(), "All " + runs + " Unmutated test runs crashed; no mutant was tested");
      }
      if (!v.green) {
        return partial(c, warnings, List.of(), "The suite fails without mutation (" + v.failures.size()
            + " failing test" + (v.failures.size() == 1 ? "" : "s") + ": " + String.join(", ", v.failures)
            + "); no mutant was tested");
      }
      Set<String> all = new TreeSet<>(v.flaky);
      all.addAll(inRun);
      flaky = new ArrayList<>(all);
    }
    if (!warnings.isEmpty() || !flaky.isEmpty()) {
      Path handoff = c.events.toAbsolutePath().resolveSibling(c.events.getFileName() + ".baseline.json");
      write(handoff, "{\"flaky\":" + Json.strs(flaky) + ",\"warnings\":" + Json.strs(warnings) + "}");
      pitEnv.put(HANDOFF_ENV, handoff.toString());
    }
    Result pit;
    try {
      pit = processes.run(c.pit, c.workspace, pitEnv);
    } finally {
      String handoff = pitEnv.get(HANDOFF_ENV);
      if (handoff != null) {
        try {
          Files.deleteIfExists(Path.of(handoff));
        } catch (IOException ignored) {
          // a stale hand-off file is rewritten by the next run
        }
      }
    }
    if (pit.exitCode != 0 && pit.sawRedSuite && eventsEmpty(c.events)) {
      String reason = flaky.isEmpty()
          ? "The suite fails without mutation (PIT's own check); no mutant was tested"
          : "PIT's own check failed after green Unmutated test runs; these tests were flaky in them: "
              + String.join(", ", flaky) + "; no mutant was tested";
      return partial(c, warnings, flaky, reason);
    }
    return pit.exitCode;
  }

  /** N from the environment: absent is 1; 0 or non-numeric is a warning and 1. */
  static int runCount(String value, List<String> warnings) {
    if (value == null || value.isBlank()) return 1;
    try {
      int n = Integer.parseInt(value.trim());
      if (n >= 1) return n;
    } catch (NumberFormatException ignored) {
      // falls through to the warning
    }
    warnings.add(BASELINE_ENV + "=" + value + " is not a positive number; the Unmutated test runs were reduced to 1");
    return 1;
  }

  static List<String> testArgv(Config c) {
    List<String> argv = new ArrayList<>();
    argv.add(c.wrapper);
    argv.add("-q");
    List<String> classes = c.tests.stream().map(Launcher::className).collect(Collectors.toList());
    if (c.build.equals("maven")) {
      argv.add("test");
      if (!classes.isEmpty()) argv.add("-Dtest=" + String.join(",", classes));
    } else {
      argv.addAll(List.of("--continue", "--no-build-cache", "cleanTest", "test"));
      for (String cls : classes) {
        argv.add("--tests");
        argv.add(cls);
      }
    }
    return argv;
  }

  /** `src/test/java/p/FooTest.java` and `src/test/kotlin/p/FooTest.kt` become `p.FooTest`. */
  static String className(String file) {
    String f = file.replace('\\', '/');
    java.util.regex.Matcher m = java.util.regex.Pattern.compile("src/test/(?:java|kotlin)/").matcher(f);
    int end = -1;
    while (m.find()) end = m.end();
    if (end >= 0) f = f.substring(end);
    else {
      int slash = f.lastIndexOf('/');
      f = f.substring(slash + 1);
    }
    return f.replaceAll("\\.[^./]+$", "").replace('/', '.');
  }

  private static Path reportDir(Config c) {
    return c.workspace.resolve(c.build.equals("maven") ? "target/surefire-reports" : "build/test-results/test");
  }

  private static void clear(Path dir) {
    if (!Files.isDirectory(dir)) return;
    try (Stream<Path> s = Files.list(dir)) {
      for (Path p : s.collect(Collectors.toList())) {
        if (Files.isRegularFile(p)) Files.delete(p);
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Writes the empty report and the events of a run that tested nothing. */
  private static int partial(Config c, List<String> warnings, List<String> flaky, String reason) {
    try {
      Path report = c.report.toAbsolutePath();
      Files.createDirectories(report.getParent());
      Files.writeString(report, ReportDocument.json(c.workspace, Map.of(), f -> List.of()), StandardCharsets.UTF_8);
      Path events = c.events.toAbsolutePath();
      Files.createDirectories(events.getParent());
      Files.writeString(events, "", StandardCharsets.UTF_8);
      for (String w : warnings) {
        append(events, "{\"type\":\"warning\",\"protocolVersion\":1,\"message\":" + Json.str(w) + "}");
      }
      if (!flaky.isEmpty()) {
        append(events, "{\"type\":\"flakyTests\",\"protocolVersion\":1,\"names\":" + Json.strs(flaky) + "}");
      }
      append(events, "{\"type\":\"runFinished\",\"protocolVersion\":1,\"report\":"
          + Json.str(report.toString().replace('\\', '/')) + ",\"partial\":true,\"partialReason\":"
          + Json.str(reason) + "}");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return 0;
  }

  private static void append(Path file, String line) throws IOException {
    Files.writeString(file, line + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
  }

  private static void write(Path file, String text) {
    try {
      Files.createDirectories(file.getParent());
      Files.writeString(file, text, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static boolean eventsEmpty(Path events) {
    try {
      return !Files.exists(events) || Files.size(events) == 0;
    } catch (IOException e) {
      return false;
    }
  }

  /** The real process starter: output passes through and is scanned for PIT's red-suite message. */
  private static Result start(List<String> argv, Path dir, Map<String, String> env) {
    ProcessBuilder pb = new ProcessBuilder(argv).directory(dir.toFile()).redirectErrorStream(true);
    pb.environment().putAll(env);
    try {
      Process p = pb.start();
      boolean red = false;
      boolean noTests = false;
      try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
        for (String line; (line = r.readLine()) != null; ) {
          System.out.println(line);
          if (line.contains(RED_SUITE_LINE)) red = true;
          if (NO_TESTS_LINES.stream().anyMatch(line::contains)) noTests = true;
        }
      }
      return new Result(p.waitFor(), red, noTests);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted", e);
    }
  }
}
