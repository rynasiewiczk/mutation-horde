package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

/** `MUTATION_RERUN`: only the named mutant is kept, tested and reported, guarded by the line's source text. */
class RerunTest {
  @TempDir Path root;

  private static final String MATH = "org.pitest.mutationtest.engine.gregor.mutators.MathMutator";
  private static final String JAVA = "src/main/java/p/J.java";
  private static final String[] SOURCE = {"package p;", "class J {", "  int f(int a) { return a + 1; }",
      "  int g(int a) { return a * 2; }", "}"};
  private static final String F_LINE = "  int f(int a) { return a + 1; }";
  private static final String ID_F = "p.J#m()I@1:MathMutator";

  private static MutationDetails mutant(int index, int line) {
    Location location = Location.location(ClassName.fromString("p.J"), "m", "()I");
    return new MutationDetails(new MutationIdentifier(location, index, MATH), "J.java", "replaced", line, 0);
  }

  private static String signal(String id, String original) {
    return "{\"id\":\"" + id + "\",\"original\":\"" + original + "\",\"flaky\":[]}";
  }

  private ControllerRun run(String rerun, String rules, String... source) throws Exception {
    Path file = root.resolve(JAVA);
    Files.createDirectories(file.getParent());
    Files.writeString(file, String.join("\n", source) + "\n");
    Files.writeString(root.resolve("events"), "");
    if (rules != null) Files.writeString(root.resolve("mutation-ignore.json"), rules);
    Path rerunFile = root.resolve("rerun.json");
    if (rerun != null) Files.writeString(rerunFile, rerun);
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    return new ControllerRun(props, List.of(root.resolve("src/main/java")), name -> null,
        Map.of("MUTATION_RERUN", rerunFile.toString()));
  }

  private List<String> events(String type) throws Exception {
    return Files.readAllLines(root.resolve("events")).stream()
        .filter(e -> e.contains("\"type\":\"" + type + "\"")).collect(Collectors.toList());
  }

  private static String json(ControllerRun run, MutationDetails d, DetectionStatus status) {
    return run.mutant(d, Optional.of(new MutationResult(d, new MutationStatusTestPair(1, status, "p.JTest.t()"))));
  }

  @Test
  void onlyTheNamedIdIsPlannedAndHandedToPit() throws Exception {
    ControllerRun run = run(signal(ID_F, F_LINE), null, SOURCE);
    Collection<MutationDetails> toTest = PlanInterceptorFactory.plan(run,
        List.of(mutant(1, 3), mutant(2, 3), mutant(3, 4)), "controller");
    assertEquals(1, toTest.size());
    assertEquals(ID_F, Mutants.id(toTest.iterator().next().getId()));
    assertEquals(1, events("planReady").size());
    assertFalse(events("planReady").get(0).contains("@2:") || events("planReady").get(0).contains("@3:"));
  }

  @Test
  void theRerunOutcomeIsReportedForEachStatus() throws Exception {
    ControllerRun run = run(signal(ID_F, F_LINE), null, SOURCE);
    MutationDetails d = mutant(1, 3);
    PlanInterceptorFactory.plan(run, List.of(d), "controller");
    Map<DetectionStatus, String> expected = new LinkedHashMap<>();
    expected.put(DetectionStatus.KILLED, "Killed");
    expected.put(DetectionStatus.SURVIVED, "Survived");
    expected.put(DetectionStatus.NO_COVERAGE, "NoCoverage");
    expected.put(DetectionStatus.TIMED_OUT, "Timeout");
    expected.put(DetectionStatus.RUN_ERROR, "RuntimeError");
    expected.forEach((s, name) -> assertTrue(json(run, d, s).contains("\"status\":\"" + name + "\""), s.name()));
  }

  @Test
  void anIgnoreRuleThatStillMatchesReportsIgnored() throws Exception {
    String rule = "{\"rules\":[{\"path\":\"" + JAVA + "\",\"reason\":\"cosmetic\"}]}";
    ControllerRun run = run(signal(ID_F, F_LINE), rule, SOURCE);
    Collection<MutationDetails> toTest =
        PlanInterceptorFactory.plan(run, List.of(mutant(1, 3), mutant(2, 4)), "controller");
    assertEquals(0, toTest.size());
    assertEquals(1, events("mutantTested").size(), events("mutantTested").toString());
    assertTrue(events("mutantTested").get(0).contains("\"status\":\"Ignored\""));
    assertTrue(events("mutantTested").get(0).contains(ID_F));
  }

  @Test
  void anIdThatIsNotFoundProducesNoResult() throws Exception {
    ControllerRun run = run(signal("p.J#gone()I@9:MathMutator", "x"), null, SOURCE);
    Collection<MutationDetails> toTest = PlanInterceptorFactory.plan(run, List.of(mutant(1, 3)), "controller");
    assertEquals(0, toTest.size());
    assertTrue(events("mutantTested").isEmpty());
  }

  @Test
  void aDifferentLineTextProducesNoResultAndWarnsWithTheLine() throws Exception {
    ControllerRun run = run(signal(ID_F, "  int f(int a) { return a - 1; }"), null, SOURCE);
    Collection<MutationDetails> toTest = PlanInterceptorFactory.plan(run, List.of(mutant(1, 3)), "controller");
    assertEquals(0, toTest.size());
    assertTrue(events("mutantTested").isEmpty());
    String warning = events("warning").stream().filter(w -> w.contains("changed")).findFirst().orElse("");
    assertTrue(warning.contains(JAVA + ":3"), events("warning").toString());
  }

  @Test
  void aShiftedLineStillMatchesByIdAndTheGuardComparesTheNewLine() throws Exception {
    // An edit above the method moved it from line 3 to line 4; PIT reports line 4 for the same id.
    ControllerRun run = run(signal(ID_F, F_LINE), null,
        "package p;", "class J {", "  // added", F_LINE, "}");
    Collection<MutationDetails> toTest = PlanInterceptorFactory.plan(run, List.of(mutant(1, 4)), "controller");
    assertEquals(1, toTest.size());
  }

  @Test
  void aCarriageReturnInTheSignalOrTheSourceIsIgnoredByTheGuard() throws Exception {
    ControllerRun run = run(signal(ID_F, F_LINE + "\\r"), null,
        "package p;", "class J {", F_LINE + "\r", "}");
    assertEquals(1, PlanInterceptorFactory.plan(run, List.of(mutant(1, 3)), "controller").size());
  }

  @Test
  void aMalformedMissingOrIncompleteSignalFileIsAnAdapterError() {
    assertThrows(IllegalStateException.class, () -> run("{not json", null, SOURCE));
    assertThrows(IllegalStateException.class, () -> run(null, null, SOURCE));
    assertThrows(IllegalStateException.class, () -> run("{\"original\":\"x\",\"flaky\":[]}", null, SOURCE));
    assertThrows(IllegalStateException.class, () -> run("{\"id\":\"a\",\"flaky\":[]}", null, SOURCE));
    assertThrows(IllegalStateException.class, () -> run("[]", null, SOURCE));
  }

  @Test
  void aNonEmptyFlakyListIsIgnoredWithoutError() throws Exception {
    ControllerRun run = run("{\"id\":\"" + ID_F + "\",\"original\":\"" + F_LINE + "\","
        + "\"flaky\":[\"p.JTest.t()\"]}", null, SOURCE);
    assertEquals(1, PlanInterceptorFactory.plan(run, List.of(mutant(1, 3)), "controller").size());
  }
}
