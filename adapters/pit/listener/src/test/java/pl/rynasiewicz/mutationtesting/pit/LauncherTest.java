package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The Unmutated test runs of the launcher: N runs, flaky hand-off, red baseline, test selection. */
class LauncherTest {
  @TempDir Path root;

  private static final String PIT_MARKER = "PIT";

  /** One scripted test run: the exit code and the (test name, outcome) pairs written as XML. */
  private static final class Script {
    final int exit;
    final String[][] cases;

    Script(int exit, String[]... cases) {
      this.exit = exit;
      this.cases = cases;
    }
  }

  private final List<List<String>> started = new ArrayList<>();
  private final List<Map<String, String>> envs = new ArrayList<>();

  private Launcher.Config config(String build, String... tests) {
    Launcher.Config c = new Launcher.Config();
    c.build = build;
    c.wrapper = "wrapper";
    c.workspace = root;
    c.events = root.resolve("out/events.jsonl");
    c.report = root.resolve("out/report.json");
    c.tests = List.of(tests);
    c.pit = List.of(PIT_MARKER);
    return c;
  }

  private Launcher.Processes processes(Launcher.Config c, int pitExit, boolean redSuite, Script... scripts) {
    int[] next = {0};
    Path reports = root.resolve(c.build.equals("maven") ? "target/surefire-reports" : "build/test-results/test");
    return (argv, dir, env) -> {
      started.add(argv);
      envs.add(env);
      if (argv.equals(c.pit)) return new Launcher.Result(pitExit, redSuite);
      Script s = scripts[next[0]++];
      try {
        Files.createDirectories(reports);
        StringBuilder xml = new StringBuilder("<testsuite>");
        for (String[] t : s.cases) {
          xml.append("<testcase classname=\"p.FooTest\" name=\"").append(t[0]).append("\">");
          if (t[1].equals("fail")) xml.append("<failure/>");
          if (t[1].equals("skip")) xml.append("<skipped/>");
          xml.append("</testcase>");
        }
        Files.writeString(reports.resolve("TEST-p.FooTest.xml"), xml.append("</testsuite>").toString());
      } catch (IOException e) {
        throw new RuntimeException(e);
      }
      return new Launcher.Result(s.exit, false);
    };
  }

  private static String[] pass(String name) {
    return new String[] {name, "pass"};
  }

  private static String[] fail(String name) {
    return new String[] {name, "fail"};
  }

  private List<String> events() throws IOException {
    return Files.readAllLines(root.resolve("out/events.jsonl"));
  }

  private static String test(String name) {
    return "[engine:junit-jupiter]/[class:p.FooTest]/[method:" + name + "()]";
  }

  @Test
  void absentRunsStartPitWithoutTestRuns() {
    Launcher.Config c = config("maven");
    assertEquals(0, Launcher.run(c, Map.of(), processes(c, 0, false)));
    assertEquals(List.of(c.pit), started);
    assertFalse(envs.get(0).containsKey(Launcher.HANDOFF_ENV));
  }

  @Test
  void aRerunNeverRunsTheSuiteFirst() {
    Launcher.Config c = config("maven");
    Map<String, String> env = Map.of(Launcher.BASELINE_ENV, "3", ControllerRun.RERUN_ENV, "x.json");
    assertEquals(0, Launcher.run(c, env, processes(c, 0, false)));
    assertEquals(List.of(c.pit), started);
  }

  @Test
  void aFlakyTestIsHandedToTheListener() throws Exception {
    Launcher.Config c = config("maven");
    Script a = new Script(0, pass("a"), pass("b"));
    Script b = new Script(1, pass("a"), fail("b"));
    String[] seen = new String[1];
    Launcher.Processes inner = processes(c, 0, false, a, b);
    Launcher.Processes spy = (argv, dir, env) -> {
      if (argv.equals(c.pit)) {
        try {
          seen[0] = Files.readString(Path.of(env.get(Launcher.HANDOFF_ENV)));
        } catch (IOException e) {
          throw new RuntimeException(e);
        }
      }
      return inner.run(argv, dir, env);
    };
    assertEquals(0, Launcher.run(c, Map.of(Launcher.BASELINE_ENV, "2"), spy));
    assertEquals(3, started.size());
    assertEquals(Map.of(Launcher.UNMUTATED_ENV, "1"), envs.get(0));
    assertEquals(Map.of(Launcher.UNMUTATED_ENV, "1"), envs.get(1));
    assertFalse(envs.get(2).containsKey(Launcher.UNMUTATED_ENV));
    assertFalse(Files.exists(Path.of(envs.get(2).get(Launcher.HANDOFF_ENV))));
    String handoff = null;
    assertEquals("{\"flaky\":[\"" + test("b") + "\"],\"warnings\":[]}", seen[0]);
  }

  @Test
  void aSuiteRedInEveryRunIsPartialAndPitIsNotStarted() throws Exception {
    Launcher.Config c = config("maven");
    Script red = new Script(1, pass("a"), fail("b"));
    assertEquals(0, Launcher.run(c, Map.of(Launcher.BASELINE_ENV, "2"), processes(c, 0, false, red, red)));
    assertFalse(started.contains(c.pit));
    String last = events().get(events().size() - 1);
    assertTrue(last.contains("\"runFinished\"") && last.contains("\"partial\":true"), last);
    assertTrue(last.contains("1 failing test: " + test("b")), last);
    assertTrue(Files.readString(c.report).contains("\"files\":{}"));
  }

  @Test
  void everyRunCrashingIsPartialToo() throws Exception {
    Launcher.Config c = config("maven");
    Script crash = new Script(1, pass("a"));
    assertEquals(0, Launcher.run(c, Map.of(Launcher.BASELINE_ENV, "2"), processes(c, 0, false, crash, crash)));
    assertFalse(started.contains(c.pit));
    String all = String.join("\n", events());
    assertTrue(all.contains("crashed") && all.contains("\"partial\":true"), all);
  }

  @Test
  void aRedSuiteAtOneRunBecomesPartialFromPitsOwnCheck() throws Exception {
    Launcher.Config c = config("maven");
    assertEquals(0, Launcher.run(c, Map.of(), processes(c, 1, true)));
    assertEquals(List.of(c.pit), started);
    assertTrue(events().get(events().size() - 1).contains("\"partial\":true"));
  }

  @Test
  void aPitFailureWithoutTheRedSuiteMessageKeepsItsExitCode() {
    Launcher.Config c = config("maven");
    assertEquals(1, Launcher.run(c, Map.of(), processes(c, 1, false)));
  }

  @Test
  void aBadCountWarnsAndRunsPitOnce() throws Exception {
    Launcher.Config c = config("maven");
    for (String bad : new String[] {"0", "abc"}) {
      started.clear();
      assertEquals(0, Launcher.run(c, Map.of(Launcher.BASELINE_ENV, bad), processes(c, 0, false)));
      assertEquals(List.of(c.pit), started);
      assertTrue(envs.get(envs.size() - 1).containsKey(Launcher.HANDOFF_ENV));
    }
  }

  @Test
  void anEmptyReportDirectoryAfterAGreenRunIsASetupError() {
    Launcher.Config c = config("maven");
    Launcher.Processes none = (argv, dir, env) -> new Launcher.Result(0, false);
    assertThrows(IllegalStateException.class, () -> Launcher.run(c, Map.of(Launcher.BASELINE_ENV, "2"), none));
  }

  @Test
  void staleReportsAreClearedBeforeEachRun() throws Exception {
    Launcher.Config c = config("maven");
    Path reports = root.resolve("target/surefire-reports");
    Files.createDirectories(reports);
    Files.writeString(reports.resolve("TEST-old.xml"), "<testsuite><testcase classname=\"p.Old\" name=\"x\"/></testsuite>");
    Script ok = new Script(0, pass("a"));
    Launcher.run(c, Map.of(Launcher.BASELINE_ENV, "2"), processes(c, 0, false, ok, ok));
    assertFalse(Files.exists(reports.resolve("TEST-old.xml")));
  }

  @Test
  void testSelectionBecomesClassNamesOnBothBuildTools() {
    Launcher.Config m = config("maven", "src/test/java/p/FooTest.java", "src/test/java/q/BarTest.java");
    assertEquals(List.of("wrapper", "-q", "test", "-Dtest=p.FooTest,q.BarTest"), Launcher.testArgv(m));
    Launcher.Config g = config("gradle", "src/test/java/p/FooTest.java");
    assertEquals(List.of("wrapper", "-q", "--continue", "--no-build-cache", "cleanTest", "test", "--tests", "p.FooTest"), Launcher.testArgv(g));
    assertEquals(List.of("wrapper", "-q", "test"), Launcher.testArgv(config("maven")));
  }

  @Test
  void aKotlinTestFileMapsToItsClassName() {
    assertEquals("p.FooTest", Launcher.className("core/src/test/kotlin/p/FooTest.kt"));
  }

  @Test
  void aSemicolonSeparatedSelectionRunsEveryClass() {
    Launcher.Config c = Launcher.parse(new String[] {"--build=maven", "--wrapper=w", "--workspace=/ws", "--events=e",
        "--report=r", "--tests=src/test/java/p/FooTest.java;src/test/java/q/BarTest.java", "--", "x"});
    assertEquals(List.of("w", "-q", "test", "-Dtest=p.FooTest,q.BarTest"), Launcher.testArgv(c));
  }

  @Test
  void aFlakyTestThatFailsPitsOwnCheckAfterGreenRunsKeepsItsNames() throws Exception {
    Launcher.Config c = config("maven");
    Script a = new Script(0, pass("a"), pass("b"));
    Script b = new Script(1, pass("a"), fail("b"));
    assertEquals(0, Launcher.run(c, Map.of(Launcher.BASELINE_ENV, "2"), processes(c, 1, true, a, b)));
    String all = String.join("\n", events());
    assertTrue(all.contains("\"flakyTests\"") && all.contains("[class:p.FooTest]/[method:b()]"), all);
    assertTrue(all.contains("PIT's own check failed after green Unmutated test runs"), all);
    assertTrue(all.contains("\"partial\":true"), all);
  }

  @Test
  void threeRunsMixCrashFlakyAndPass() throws Exception {
    Launcher.Config c = config("maven");
    Script ok = new Script(0, pass("a"), pass("b"));
    Script crash = new Script(1, pass("a"));
    Script flip = new Script(1, pass("a"), fail("b"));
    String[] seen = new String[1];
    Launcher.Processes inner = processes(c, 0, false, ok, crash, flip);
    Launcher.Processes spy = (argv, dir, env) -> {
      if (argv.equals(c.pit)) {
        try {
          seen[0] = Files.readString(Path.of(env.get(Launcher.HANDOFF_ENV)));
        } catch (IOException e) {
          throw new RuntimeException(e);
        }
      }
      return inner.run(argv, dir, env);
    };
    assertEquals(0, Launcher.run(c, Map.of(Launcher.BASELINE_ENV, "3"), spy));
    assertTrue(seen[0].contains(test("b")) && seen[0].contains("run 2 crashed"), seen[0]);
  }

  @Test
  void aRetriedTestInsideOneRunIsFlaky() throws Exception {
    Launcher.Config c = config("maven");
    String[] seen = new String[1];
    Path reports = root.resolve("target/surefire-reports");
    Launcher.Processes xml = (argv, dir, env) -> {
      if (argv.equals(c.pit)) {
        try {
          seen[0] = Files.readString(Path.of(env.get(Launcher.HANDOFF_ENV)));
        } catch (IOException e) {
          throw new RuntimeException(e);
        }
        return new Launcher.Result(0, false);
      }
      try {
        Files.createDirectories(reports);
        Files.writeString(reports.resolve("TEST-p.FooTest.xml"),
            "<testsuite><testcase classname=\"p.FooTest\" name=\"r\"><flakyFailure/></testcase></testsuite>");
      } catch (IOException e) {
        throw new RuntimeException(e);
      }
      return new Launcher.Result(0, false);
    };
    assertEquals(0, Launcher.run(c, Map.of(Launcher.BASELINE_ENV, "2"), xml));
    assertTrue(seen[0].contains(test("r")), seen[0]);
  }

  @Test
  void aBuildThatRanNoTestIsASetupErrorNotAPartialRun() {
    Launcher.Config c = config("maven", "src/test/java/p/NoSuchTest.java");
    Launcher.Processes none = (argv, dir, env) -> new Launcher.Result(1, false, true);
    IllegalStateException e = assertThrows(IllegalStateException.class,
        () -> Launcher.run(c, Map.of(Launcher.BASELINE_ENV, "2"), none));
    assertTrue(e.getMessage().contains("ran no test"), e.getMessage());
  }

  @Test
  void aBlankRerunVariableDoesNotSkipTheTestRuns() {
    Launcher.Config c = config("maven");
    Script ok = new Script(0, pass("a"));
    Map<String, String> env = Map.of(Launcher.BASELINE_ENV, "2", ControllerRun.RERUN_ENV, " ");
    assertEquals(0, Launcher.run(c, env, processes(c, 0, false, ok, ok)));
    assertEquals(3, started.size());
  }

  @Test
  void argumentsAreParsed() {
    Launcher.Config c = Launcher.parse(new String[] {"--build=gradle", "--wrapper=w", "--workspace=/ws", "--events=e", "--report=r",
        "--tests=a.java;b.java", "--", "gradlew", "pitest"});
    assertEquals(List.of("a.java", "b.java"), c.tests);
    assertEquals(List.of("gradlew", "pitest"), c.pit);
    assertThrows(IllegalArgumentException.class, () -> Launcher.parse(new String[] {"--build=maven"}));
    assertEquals(List.of(), Launcher.parse(new String[] {"--build=maven", "--wrapper=w", "--workspace=/ws", "--events=e",
        "--report=r", "--tests=", "--", "x"}).tests);
  }

  @Test
  void theListenerEmitsTheHandoffAfterTruncation() throws Exception {
    Path handoff = root.resolve("h.json");
    Files.writeString(handoff, "{\"flaky\":[\"" + test("b") + "\"],\"warnings\":[\"w1\"]}");
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("e.jsonl").toString());
    props.setProperty("reportPath", root.resolve("r.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    ControllerRun run = new ControllerRun(props, List.of(), name -> null, Map.of(Launcher.HANDOFF_ENV, handoff.toString()));
    Files.writeString(root.resolve("e.jsonl"), "");
    run.emitBaselineHandoff();
    List<String> lines = Files.readAllLines(root.resolve("e.jsonl"));
    assertEquals(2, lines.size());
    assertTrue(lines.get(0).contains("\"warning\"") && lines.get(0).contains("w1"));
    assertTrue(lines.get(1).contains("\"flakyTests\"") && lines.get(1).contains("[class:p.FooTest]"));
  }

  @Test
  void anUnreadableHandoffIsAWarningNotAFailure() throws Exception {
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("e.jsonl").toString());
    props.setProperty("reportPath", root.resolve("r.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    ControllerRun run = new ControllerRun(props, List.of(), name -> null,
        Map.of(Launcher.HANDOFF_ENV, root.resolve("missing.json").toString()));
    Files.writeString(root.resolve("e.jsonl"), "");
    run.emitBaselineHandoff();
    assertTrue(Files.readString(root.resolve("e.jsonl")).contains("cannot be read"));
  }
}
