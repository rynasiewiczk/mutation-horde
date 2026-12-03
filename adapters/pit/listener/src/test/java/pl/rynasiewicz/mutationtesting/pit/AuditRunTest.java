package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pitest.classinfo.ClassName;
import org.pitest.mutationtest.DetectionStatus;
import org.pitest.mutationtest.MutationResult;
import org.pitest.mutationtest.MutationStatusTestPair;
import org.pitest.mutationtest.engine.Location;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.MutationIdentifier;

/** `MUTATION_AUDIT=1`: ignored mutants are tested and keep their status; only the reason says whether the ignore is needed. */
class AuditRunTest {
  @TempDir Path root;

  private static final String MATH = "org.pitest.mutationtest.engine.gregor.mutators.MathMutator";
  private static final String JAVA = "src/main/java/p/J.java";
  private static final String RULE = "{\"rules\":[{\"path\":\"src/main/java/p/J.java\",\"mutators\":[\"MATH\"],\"reason\":\"cosmetic\"}]}";

  private static MutationDetails mutant(int index, int line) {
    Location location = Location.location(ClassName.fromString("p.J"), "m", "()I");
    return new MutationDetails(new MutationIdentifier(location, index, MATH), "J.java", "replaced", line, 0);
  }

  private static MutationResult result(MutationDetails d, DetectionStatus status) {
    return new MutationResult(d, new MutationStatusTestPair(1, status, "p.JTest.kills()"));
  }

  private ControllerRun run(String rules, Map<String, String> env, String... javaLines) throws Exception {
    Path file = root.resolve(JAVA);
    Files.createDirectories(file.getParent());
    Files.writeString(file, String.join("\n", javaLines) + "\n");
    Files.writeString(root.resolve("events"), "");
    if (rules != null) Files.writeString(root.resolve("mutation-ignore.json"), rules);
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    return new ControllerRun(props, List.of(root.resolve("src/main/java")), name -> null, env);
  }

  private static final Map<String, String> AUDIT = Map.of("MUTATION_AUDIT", "1");
  private static final String[] SOURCE = {"package p;", "class J {", "  int f(int a) { return a + 1; }", "  int g(int a) { return a * 2; }", "}"};

  private List<String> events(String type) throws Exception {
    return Files.readAllLines(root.resolve("events")).stream()
        .filter(e -> e.contains("\"type\":\"" + type + "\"")).collect(Collectors.toList());
  }

  private static String json(ControllerRun run, MutationDetails d, DetectionStatus status) {
    return run.mutant(d, Optional.of(result(d, status)));
  }

  @Test
  void anAuditRunTestsTheMatchedMutantsInsteadOfWithholdingThem() throws Exception {
    ControllerRun run = run(RULE, AUDIT, SOURCE);
    MutationDetails covered = mutant(1, 3);
    Collection<MutationDetails> toTest = PlanInterceptorFactory.plan(run, List.of(covered), "controller");
    assertEquals(1, toTest.size(), "the ignored mutant is handed to PIT");
    assertTrue(events("mutantTested").isEmpty(), "and nothing is reported Ignored");
    assertTrue(events("planReady").get(0).contains("p.J#m()I@1:MathMutator"), events("planReady").toString());
    assertTrue(run.ignoredMutants().isEmpty());
  }

  @Test
  void aKilledMutantKeepsItsStatusAndTheReasonSaysTheIgnoreIsNoLongerNeeded() throws Exception {
    ControllerRun run = run(RULE, AUDIT, SOURCE);
    MutationDetails d = mutant(1, 3);
    PlanInterceptorFactory.plan(run, List.of(d), "controller");
    String m = json(run, d, DetectionStatus.KILLED);
    assertTrue(m.contains("\"status\":\"Killed\""), m);
    assertTrue(m.contains("\"statusReason\":\"ignore mutation-ignore.json#0 no longer needed\""), m);
    assertTrue(m.contains("\"killedBy\""), "the tested result is kept: " + m);
  }

  @Test
  void aTimeoutIsDetectedButNotProven() throws Exception {
    ControllerRun run = run(RULE, AUDIT, SOURCE);
    MutationDetails d = mutant(1, 3);
    PlanInterceptorFactory.plan(run, List.of(d), "controller");
    String m = json(run, d, DetectionStatus.TIMED_OUT);
    assertTrue(m.contains("\"status\":\"Timeout\""), m);
    assertTrue(m.contains("\"statusReason\":\"ignore mutation-ignore.json#0 (timed out, not proven)\""), m);
    assertTrue(m.contains("\"auditVerdict\":\"inconclusive\""), m);
  }

  @Test
  void aSurvivedMutantMeansTheIgnoreIsStillNeeded() throws Exception {
    ControllerRun run = run(RULE, AUDIT, SOURCE);
    MutationDetails d = mutant(1, 3);
    PlanInterceptorFactory.plan(run, List.of(d), "controller");
    String m = json(run, d, DetectionStatus.SURVIVED);
    assertTrue(m.contains("\"statusReason\":\"ignore mutation-ignore.json#0 still needed\""), m);
    assertTrue(m.contains("\"status\":\"Survived\""), m);
  }

  @Test
  void aNoCoverageMutantIsNotReachedNotStillNeeded() throws Exception {
    ControllerRun run = run(RULE, AUDIT, SOURCE);
    MutationDetails d = mutant(1, 3);
    PlanInterceptorFactory.plan(run, List.of(d), "controller");
    String m = json(run, d, DetectionStatus.NO_COVERAGE);
    assertTrue(m.contains("\"status\":\"NoCoverage\""), m);
    assertFalse(m.contains("still needed"), m);
  }

  @Test
  void everyStatusGetsItsAuditVerdict() throws Exception {
    ControllerRun run = run(RULE, AUDIT, SOURCE);
    MutationDetails d = mutant(1, 3);
    PlanInterceptorFactory.plan(run, List.of(d), "controller");
    Map<DetectionStatus, String> expected = new LinkedHashMap<>();
    expected.put(DetectionStatus.KILLED, "noLongerNeeded");
    expected.put(DetectionStatus.SURVIVED, "stillNeeded");
    expected.put(DetectionStatus.NO_COVERAGE, "uncovered");
    expected.put(DetectionStatus.NON_VIABLE, "inconclusive");
    expected.put(DetectionStatus.RUN_ERROR, "inconclusive");
    expected.put(DetectionStatus.MEMORY_ERROR, "inconclusive");
    expected.put(DetectionStatus.TIMED_OUT, "inconclusive");
    expected.put(DetectionStatus.EQUIVALENT, "inconclusive");
    expected.forEach((s, v) -> {
      String m = json(run, d, s);
      assertTrue(m.contains("\"auditVerdict\":\"" + v + "\""), s + ": " + m);
      assertTrue(m.contains("\"auditIgnore\":\"mutation-ignore.json:path=src/main/java/p/J.java mutators=MATH\""), s + ": " + m);
    });
  }

  @Test
  void anIgnoredMutantInAnAuditWarnsOnce() throws Exception {
    ControllerRun run = run(RULE, AUDIT, SOURCE);
    MutationDetails d = mutant(1, 3);
    PlanInterceptorFactory.plan(run, List.of(d), "controller");
    run.takeMarkerWarnings();
    json(run, d, DetectionStatus.EQUIVALENT);
    json(run, d, DetectionStatus.EQUIVALENT);
    List<String> warnings = run.takeMarkerWarnings();
    assertEquals(1, warnings.stream().filter(w -> w.contains("Ignored")).count(), warnings.toString());
  }

  @Test
  void aPendingMutantHasNoVerdict() throws Exception {
    ControllerRun run = run(RULE, AUDIT, SOURCE);
    MutationDetails d = mutant(1, 3);
    PlanInterceptorFactory.plan(run, List.of(d), "controller");
    assertFalse(run.mutant(d, Optional.empty()).contains("auditVerdict"));
  }

  @Test
  void narrowedTestsMakeASurvivorInconclusiveButNotAKill() throws Exception {
    Map<String, String> env = Map.of("MUTATION_AUDIT", "1", "MUTATION_TESTS_NARROWED", "1");
    ControllerRun run = run(RULE, env, SOURCE);
    MutationDetails d = mutant(1, 3);
    PlanInterceptorFactory.plan(run, List.of(d), "controller");
    String survived = json(run, d, DetectionStatus.SURVIVED);
    assertTrue(survived.contains("\"auditVerdict\":\"inconclusive\""), survived);
    assertFalse(survived.contains("still needed"), survived);
    assertTrue(json(run, d, DetectionStatus.KILLED).contains("\"auditVerdict\":\"noLongerNeeded\""));
  }

  @Test
  void aRuleIdIgnoresMutatorOrderAndEmptyPatterns() {
    String a = IgnoreRules.parse("{\"rules\":[{\"path\":\"x\",\"mutators\":[\"MATH\",\"INCREMENTS\"],\"reason\":\"r\"}]}").rules.get(0).auditId();
    String b = IgnoreRules.parse("{\"rules\":[{\"path\":\"x\",\"mutators\":[\" INCREMENTS\",\"\",\"MATH\"],\"reason\":\"r\"}]}").rules.get(0).auditId();
    assertEquals(a, b);
    assertTrue(a.endsWith("mutators=INCREMENTS,MATH"), a);
  }

  @Test
  void aRuleIdIsUnchangedWhenARuleIsInsertedAboveIt() throws Exception {
    String above = "{\"rules\":[{\"path\":\"src/other/**\",\"reason\":\"r\"},"
        + "{\"path\":\"src/main/java/p/J.java\",\"mutators\":[\"MATH\"],\"reason\":\"cosmetic\"}]}";
    ControllerRun run = run(above, AUDIT, SOURCE);
    MutationDetails d = mutant(1, 3);
    PlanInterceptorFactory.plan(run, List.of(d), "controller");
    String m = json(run, d, DetectionStatus.KILLED);
    assertTrue(m.contains("\"auditIgnore\":\"mutation-ignore.json:path=src/main/java/p/J.java mutators=MATH\""), m);
  }

  @Test
  void aCompileOrRuntimeErrorGetsNoLabelAndKeepsTheError() throws Exception {
    ControllerRun run = run(RULE, AUDIT, SOURCE);
    MutationDetails d = mutant(1, 3);
    PlanInterceptorFactory.plan(run, List.of(d), "controller");
    String compile = json(run, d, DetectionStatus.NON_VIABLE);
    assertTrue(compile.contains("\"status\":\"CompileError\""), compile);
    assertFalse(compile.contains("needed"), compile);
    for (DetectionStatus s : List.of(DetectionStatus.RUN_ERROR, DetectionStatus.MEMORY_ERROR)) {
      String m = json(run, d, s);
      assertTrue(m.contains("\"status\":\"RuntimeError\""), m);
      assertFalse(m.contains("needed"), m);
    }
  }

  @Test
  void noMutantIsEverRelabelledIgnoredInAnAuditRun() throws Exception {
    ControllerRun run = run(RULE, AUDIT, SOURCE);
    MutationDetails d = mutant(1, 3);
    PlanInterceptorFactory.plan(run, List.of(d), "controller");
    for (DetectionStatus s : List.of(DetectionStatus.KILLED, DetectionStatus.SURVIVED, DetectionStatus.NO_COVERAGE,
        DetectionStatus.TIMED_OUT, DetectionStatus.NON_VIABLE, DetectionStatus.RUN_ERROR)) {
      assertFalse(json(run, d, s).contains("\"status\":\"Ignored\""), s.name());
    }
  }

  @Test
  void mutantsThatAreNotIgnoredKeepTheirNormalStatusesAndReasons() throws Exception {
    ControllerRun run = run("{\"rules\":[{\"path\":\"src/other/**\",\"reason\":\"r\"}]}", AUDIT, SOURCE);
    MutationDetails d = mutant(1, 4);
    PlanInterceptorFactory.plan(run, List.of(d), "controller");
    String m = json(run, d, DetectionStatus.KILLED);
    assertTrue(m.contains("\"statusReason\":\"p.JTest.kills()\""), m);
    assertFalse(m.contains("needed"), m);
  }

  @Test
  void aMarkerIsAuditedTheSameWayAndNamesItsLine() throws Exception {
    ControllerRun run = run(null, AUDIT, "package p;", "class J {", "  // mutation-ignore next-line MATH : cosmetic",
        "  int f(int a) { return a + 1; }", "}");
    MutationDetails d = mutant(1, 4);
    PlanInterceptorFactory.plan(run, List.of(d), "controller");
    String m = json(run, d, DetectionStatus.KILLED);
    assertTrue(m.contains("\"statusReason\":\"ignore " + JAVA + ":3 no longer needed\""), m);
    assertTrue(m.contains("\"auditIgnore\":\"" + JAVA + ":3\""), m);
  }

  @Test
  void withoutTheVariableNothingChanges() throws Exception {
    ControllerRun run = run(RULE, Map.of(), SOURCE);
    MutationDetails d = mutant(1, 3);
    assertEquals(0, PlanInterceptorFactory.plan(run, List.of(d), "controller").size(), "withheld as before");
    assertEquals(1, events("mutantTested").size());
    assertTrue(events("mutantTested").get(0).contains("\"status\":\"Ignored\""));
    String m = json(run, d, DetectionStatus.KILLED);
    assertFalse(m.contains("needed"), m);
    assertFalse(m.contains("auditVerdict") || m.contains("auditIgnore"), m);
  }

  @Test
  void theFinalReportCarriesTheAuditedStatusAndReason() throws Exception {
    ControllerRun run = run(RULE, AUDIT, SOURCE);
    MutationDetails d = mutant(1, 3);
    PlanInterceptorFactory.plan(run, List.of(d), "controller");
    Map<String, List<String>> byFile = new LinkedHashMap<>();
    byFile.put(JAVA, List.of(json(run, d, DetectionStatus.KILLED)));
    ControllerEventsListenerFactory.endRun(run, byFile, List.of(DetectionStatus.KILLED));
    String report = Files.readString(root.resolve("report.json"));
    assertTrue(report.contains("\"status\":\"Killed\"") && report.contains("no longer needed"), report);
    assertFalse(report.contains("\"status\":\"Ignored\""), report);
  }
}
