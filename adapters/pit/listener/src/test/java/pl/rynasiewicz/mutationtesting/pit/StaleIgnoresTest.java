package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pitest.classinfo.ClassName;
import org.pitest.mutationtest.engine.Location;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.MutationIdentifier;

/** Stale ignore warnings: a rule or marker that matched no mutant in the files the run covers. */
class StaleIgnoresTest {
  @TempDir Path root;

  private static final String PKG = "org.pitest.mutationtest.engine.gregor.mutators.";
  private static final String MATH = PKG + "MathMutator";
  private static final String BOUNDARY = PKG + "ConditionalsBoundaryMutator";
  private static final String JAVA = "src/main/java/p/J.java";

  @AfterEach
  void uninstall() {
    ControllerRun.uninstall();
  }

  private static MutationDetails mutant(String cls, String file, int index, int line, String mutator) {
    Location location = Location.location(ClassName.fromString(cls), "m", "()I");
    return new MutationDetails(new MutationIdentifier(location, index, mutator), file, "replaced", line, 0);
  }

  private ControllerRun run(String rules, String target, Map<String, String> env, String... javaLines) throws Exception {
    Path file = root.resolve(JAVA);
    Files.createDirectories(file.getParent());
    Files.writeString(file, String.join("\n", javaLines) + "\n");
    Files.writeString(root.resolve("events"), "");
    if (rules != null) Files.writeString(root.resolve("mutation-ignore.json"), rules);
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    if (target != null) props.setProperty("target", target);
    return new ControllerRun(props, List.of(root.resolve("src/main/java")), name -> null, env);
  }

  private ControllerRun run(String rules, String... javaLines) throws Exception {
    return run(rules, null, Map.of(), javaLines);
  }

  private static final String[] SOURCE = {"package p;", "class J {", "  int f(int a) { return a + 1; }", "  int g(int a) { return a > 1 ? 1 : 2; }", "}"};

  private List<String> warnings() throws Exception {
    return Files.readAllLines(root.resolve("events")).stream()
        .filter(e -> e.contains("\"type\":\"warning\"")).collect(Collectors.toList());
  }

  private void finish(ControllerRun run) {
    ControllerEventsListenerFactory.endRun(run, new LinkedHashMap<>(), List.of());
  }

  private static String rule(String key, String value, String reason, String... mutators) {
    String filter = mutators.length == 0 ? ""
        : ",\"mutators\":[" + java.util.Arrays.stream(mutators).map(m -> "\"" + m + "\"").collect(Collectors.joining(",")) + "]";
    return "{\"" + key + "\":\"" + value + "\"" + filter + ",\"reason\":\"" + reason + "\"}";
  }

  private static String rules(String... entries) {
    return "{\"rules\":[" + String.join(",", entries) + "]}";
  }

  private Collection<MutationDetails> plan(ControllerRun run, MutationDetails... ms) {
    return PlanInterceptorFactory.plan(run, List.of(ms), "controller");
  }

  @Test
  void aRuleThatMatchedNoMutantInTheCoveredFilesWarnsOnceNamingIt() throws Exception {
    ControllerRun run = run(rules(rule("path", "src/main/java/p/*.java", "r", "INCREMENTS")), SOURCE);
    plan(run, mutant("p.J", "J.java", 1, 3, MATH));
    finish(run);
    List<String> w = warnings();
    assertEquals(1, w.size(), w.toString());
    assertTrue(w.get(0).contains("mutation-ignore.json#0") && w.get(0).contains("matched no mutant"), w.get(0));
    assertTrue(w.get(0).contains("src/main/java/p/*.java"), w.get(0));
  }

  @Test
  void aMarkerThatMatchedNoMutantWarnsOnceNamingItsLine() throws Exception {
    ControllerRun run = run(null, "package p;", "class J {", "  // mutation-ignore next-line MATH : r",
        "  int g(int a) { return a > 1 ? 1 : 2; }", "}");
    plan(run, mutant("p.J", "J.java", 1, 4, BOUNDARY));
    finish(run);
    List<String> w = warnings();
    assertEquals(1, w.size(), w.toString());
    assertTrue(w.get(0).contains(JAVA + ":3") && w.get(0).contains("matched no mutant"), w.get(0));
  }

  @Test
  void rulesAndMarkersThatMatchedAreNotStale() throws Exception {
    ControllerRun run = run(rules(rule("path", "src/main/java/p/*.java", "r", "MATH")), "package p;", "class J {",
        "  // mutation-ignore next-line CONDITIONALS_BOUNDARY : r", "  int g(int a) { return a > 1 ? 1 : 2; }",
        "  int f(int a) { return a + 1; }", "}");
    plan(run, mutant("p.J", "J.java", 1, 4, BOUNDARY), mutant("p.J", "J.java", 2, 5, MATH));
    finish(run);
    assertEquals(List.of(), warnings());
  }

  @Test
  void aSecondOverlappingRuleOrStackedMarkerThatAlsoMatchedIsNotStale() throws Exception {
    ControllerRun run = run(rules(rule("path", "src/main/java/p/*.java", "first"), rule("path", "src/**", "second")),
        "package p;", "class J {", "  // mutation-ignore next-line : one", "  // mutation-ignore next-line MATH : two",
        "  int f(int a) { return a + 1; }", "}");
    plan(run, mutant("p.J", "J.java", 1, 5, MATH));
    finish(run);
    assertEquals(List.of(), warnings());
  }

  @Test
  void aRuleOutsideTheCoveredFilesIsNotWarnedAbout() throws Exception {
    ControllerRun run = run(rules(rule("path", "src/main/java/q/**", "other package"), rule("path", "docs/**", "docs")), SOURCE);
    plan(run, mutant("p.J", "J.java", 1, 3, MATH));
    finish(run);
    assertEquals(List.of(), warnings());
  }

  @Test
  void aSourceFileInTheTargetIsCoveredEvenWithoutMutants() throws Exception {
    ControllerRun run = run(rules(rule("path", "src/main/java/p/J.java", "no mutable code")), SOURCE);
    plan(run);
    finish(run);
    List<String> w = warnings();
    assertEquals(1, w.size(), w.toString());
    assertTrue(w.get(0).contains("mutation-ignore.json#0"), w.get(0));
  }

  @Test
  void aMarkerInAFileWithoutMutantsIsStaleToo() throws Exception {
    ControllerRun run = run(null, "package p;", "class J {", "  // mutation-ignore next-line : r", "  static final int V = 42;", "}");
    plan(run);
    finish(run);
    List<String> w = warnings();
    assertEquals(1, w.size(), w.toString());
    assertTrue(w.get(0).contains(JAVA + ":3"), w.get(0));
  }

  @Test
  void aRunWithNoSourceFilesCoversNothingAndWarnsAboutNothing() throws Exception {
    ControllerRun run = run(rules(rule("path", "src/**", "r")), "src/main/java/other", Map.of(), SOURCE);
    plan(run);
    finish(run);
    assertEquals(List.of(), warnings());
  }

  @Test
  void stalenessUsesTheFullListBeforeChangedLines() throws Exception {
    Path changed = root.resolve("changed.json");
    Files.writeString(changed, "{\"src/main/java/p/J.java\": [[4, 4]]}");
    ControllerRun run = run(rules(rule("path", "src/main/java/p/*.java", "math is fine", "MATH")), null,
        Map.of(ChangedLines.ENV, changed.toString()), SOURCE);
    // the MATH mutant is on line 3, outside the changed lines, so it is not tested ...
    assertEquals(List.of(), plan(run, mutant("p.J", "J.java", 1, 3, MATH)).stream().map(d -> d.getId().getFirstIndex()).collect(Collectors.toList()));
    assertTrue(Files.readString(root.resolve("events")).contains("\"type\":\"planReady\",\"protocolVersion\":1,\"mutants\":[]"));
    finish(run);
    // ... yet the rule that covers it is not stale
    assertEquals(List.of(), warnings());
  }

  @Test
  void aRuleWhoseMutantsTheTargetRemovedIsNotJudged() throws Exception {
    ControllerRun run = run(rules(rule("path", "src/main/java/p/*.java", "r", "INCREMENTS")), "src/main/java/other", Map.of(), SOURCE);
    plan(run, mutant("p.J", "J.java", 1, 3, MATH));
    finish(run);
    assertEquals(List.of(), warnings());
  }

  @Test
  void noStaleWarningsOnAMutantRun() throws Exception {
    Files.writeString(root.resolve("rerun.json"), "{\"id\":\"p.J#none()I@0:MathMutator\",\"original\":\"x\",\"flaky\":[]}");
    ControllerRun run = run(rules(rule("path", "src/main/java/p/*.java", "r", "INCREMENTS")), null,
        Map.of("MUTATION_RERUN", root.resolve("rerun.json").toString()), SOURCE);
    plan(run, mutant("p.J", "J.java", 1, 3, MATH));
    finish(run);
    assertEquals(List.of(), warnings());
  }

  @Test
  void staleWarningsComeOnceEvenWhenThePlanRunsPerBatch() throws Exception {
    ControllerRun run = run(rules(rule("path", "src/main/java/p/*.java", "r", "INCREMENTS")), SOURCE);
    plan(run, mutant("p.J", "J.java", 1, 3, MATH));
    plan(run, mutant("p.J", "J.java", 2, 4, BOUNDARY));
    finish(run);
    assertEquals(1, warnings().size(), warnings().toString());
  }

  private static byte[] bytes(String className) throws IOException {
    try (InputStream in = StaleIgnoresTest.class.getClassLoader().getResourceAsStream(className.replace('.', '/') + ".class")) {
      return in == null ? null : in.readAllBytes();
    }
  }

  private ControllerRun fixtureRun(String rules, String target) throws Exception {
    Path source = root.resolve("src/test/java/pl/rynasiewicz/mutationtesting/pit/fixtures");
    Files.createDirectories(source);
    Files.copy(Path.of("src/test/java/pl/rynasiewicz/mutationtesting/pit/fixtures/CallFixtures.java"), source.resolve("CallFixtures.java"));
    Files.writeString(root.resolve("events"), "");
    Files.writeString(root.resolve("mutation-ignore.json"), rules);
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    if (target != null) props.setProperty("target", target);
    return new ControllerRun(props, List.of(root.resolve("src/test/java")), (ControllerRun.ClassBytes) StaleIgnoresTest::bytes, new HashMap<>());
  }

  private List<MutationDetails> fixtureMutants() {
    return new org.pitest.mutationtest.engine.gregor.config.GregorEngineFactory()
        .createEngine(org.pitest.mutationtest.EngineArguments.arguments().withMutators(List.of("DEFAULTS")))
        .createMutator(new org.pitest.classpath.ClassloaderByteArraySource(getClass().getClassLoader()))
        .findMutations(ClassName.fromString("pl.rynasiewicz.mutationtesting.pit.fixtures.CallFixtures"));
  }

  @Test
  void aCallRuleWithNoInvokeIsStaleAndOneThatMatchedIsNot() throws Exception {
    ControllerRun run = fixtureRun(rules(rule("call", "Nowhere.nothing", "gone"), rule("call", "Sink.log", "audit")), null);
    PlanInterceptorFactory.plan(run, fixtureMutants(), "controller");
    finish(run);
    List<String> w = warnings();
    assertEquals(1, w.size(), w.toString());
    assertTrue(w.get(0).contains("mutation-ignore.json#0") && w.get(0).contains("Nowhere.nothing"), w.get(0));
  }

  @Test
  void aCallRuleIsNotJudgedWhenTheRunIsNarrowedToATarget() throws Exception {
    ControllerRun run = fixtureRun(rules(rule("call", "Nowhere.nothing", "gone")),
        "src/test/java/pl/rynasiewicz/mutationtesting/pit/fixtures");
    PlanInterceptorFactory.plan(run, fixtureMutants(), "controller");
    finish(run);
    assertEquals(List.of(), warnings());
  }

  @Test
  void unusedFlagIsFalseForAnIgnoreFreeWorkspace() throws Exception {
    ControllerRun run = run(null, SOURCE);
    plan(run, mutant("p.J", "J.java", 1, 3, MATH));
    finish(run);
    assertFalse(Files.readString(root.resolve("events")).contains("matched no mutant"));
  }
}
