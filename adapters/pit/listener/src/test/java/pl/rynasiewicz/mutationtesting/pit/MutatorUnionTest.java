package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pitest.classinfo.ClassName;
import org.pitest.classpath.ClassloaderByteArraySource;
import org.pitest.mutationtest.EngineArguments;
import org.pitest.mutationtest.engine.MutationDetails;

/**
 * The main process generates the union of the active mutators and those ignore rules and markers
 * name, so a rule naming an excluded or non-default mutator is judged on real mutants; the
 * extras are dropped before testing. A minion builds the plain selection.
 */
class MutatorUnionTest {
  @TempDir Path root;

  private static final String FIXTURE = "pl.rynasiewicz.mutationtesting.pit.fixtures.CallFixtures";
  private static final String EXCLUDE_MATH = "{\"exclude\":[\"MATH\"]}";

  @AfterEach
  void uninstall() {
    ControllerRun.uninstall();
  }

  private static byte[] bytes(String className) throws IOException {
    try (InputStream in = MutatorUnionTest.class.getClassLoader().getResourceAsStream(className.replace('.', '/') + ".class")) {
      return in == null ? null : in.readAllBytes();
    }
  }

  private ControllerRun install(String rules, Map<String, String> env) throws Exception {
    Path source = root.resolve("src/test/java/pl/rynasiewicz/mutationtesting/pit/fixtures");
    Files.createDirectories(source);
    Files.copy(Path.of("src/test/java/pl/rynasiewicz/mutationtesting/pit/fixtures/CallFixtures.java"), source.resolve("CallFixtures.java"));
    Files.writeString(root.resolve("events"), "");
    if (rules != null) Files.writeString(root.resolve("mutation-ignore.json"), rules);
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    ControllerRun run = new ControllerRun(props, List.of(root.resolve("src/test/java")), (ControllerRun.ClassBytes) MutatorUnionTest::bytes, env);
    ControllerRun.install(run);
    return run;
  }

  private List<MutationDetails> generate(Map<String, String> env) {
    return new ControllerEngineFactory()
        .createEngine(EngineArguments.arguments().withMutators(List.of("DEFAULTS")), env)
        .createMutator(new ClassloaderByteArraySource(getClass().getClassLoader()))
        .findMutations(ClassName.fromString(FIXTURE));
  }

  private static Set<String> mutators(Collection<MutationDetails> ds) {
    return ds.stream().map(d -> d.getMutator().substring(d.getMutator().lastIndexOf('.') + 1)).collect(Collectors.toSet());
  }

  private static String rules(String mutator) {
    return "{\"rules\":[{\"path\":\"src/test/java/**\",\"mutators\":[\"" + mutator + "\"],\"reason\":\"r\"}]}";
  }

  private List<String> events(String type) throws Exception {
    return Files.readAllLines(root.resolve("events")).stream().filter(e -> e.contains("\"type\":\"" + type + "\"")).collect(Collectors.toList());
  }

  @Test
  void activeClassesResolveGroupsIdsAndExclusions() {
    Set<String> defaults = MutatorSelection.activeClasses(List.of());
    assertTrue(defaults.contains("MathMutator") && defaults.contains("VoidMethodCallMutator"), defaults.toString());
    assertFalse(defaults.contains("NonVoidMethodCallMutator"));
    Set<String> noMath = MutatorSelection.activeClasses(List.of("DEFAULTS", "-MATH"));
    assertFalse(noMath.contains("MathMutator"), noMath.toString());
    assertTrue(noMath.contains("ConditionalsBoundaryMutator"));
    assertEquals(Set.of("MathMutator"), MutatorSelection.activeClasses(List.of("MATH")));
  }

  @Test
  void withoutARuleNamingAnExcludedMutatorTheEngineIsThePlainSelection() throws Exception {
    install(null, Map.of());
    assertFalse(mutators(generate(Map.of("MUTATION_MUTATORS", EXCLUDE_MATH))).contains("MathMutator"));
  }

  @Test
  void aRuleNamingAnExcludedMutatorMakesTheMainProcessGenerateItsMutants() throws Exception {
    Map<String, String> env = Map.of("MUTATION_MUTATORS", EXCLUDE_MATH);
    install(rules("MATH"), env);
    assertTrue(mutators(generate(env)).contains("MathMutator"));
  }

  @Test
  void aRuleNamingAMutatorOutsideDefaultsMakesTheMainProcessGenerateItToo() throws Exception {
    install(rules("REMOVE_CONDITIONALS_ORDER_IF"), Map.of());
    assertTrue(mutators(generate(Map.of())).contains("RemoveConditionalMutator_ORDER_IF"));
  }

  @Test
  void aRuleNamingOnlyActiveMutatorsChangesNothing() throws Exception {
    install(rules("CONDITIONALS_BOUNDARY"), Map.of());
    List<MutationDetails> union = generate(Map.of());
    ControllerRun.uninstall();
    List<MutationDetails> plain = generate(Map.of());
    assertEquals(plain.size(), union.size());
  }

  @Test
  void aMarkerNamingAnExcludedMutatorCountsToo() throws Exception {
    Map<String, String> env = Map.of("MUTATION_MUTATORS", EXCLUDE_MATH);
    ControllerRun run = install(null, env);
    Path dir = root.resolve("src/test/java/p");
    Files.createDirectories(dir);
    Files.writeString(dir.resolve("M.java"), "package p;\nclass M {\n  // mutation-ignore next-line MATH : r\n  int f(int a) { return a + 1; }\n}\n");
    assertTrue(mutators(generate(env)).contains("MathMutator"), "markers under the source directories are scanned");
    assertTrue(run.takeMarkerWarnings().isEmpty());
  }

  @Test
  void theExtrasAreDroppedBeforeTestingAndNotReportedButTheRuleIsNotStale() throws Exception {
    Map<String, String> env = Map.of("MUTATION_MUTATORS", EXCLUDE_MATH);
    ControllerRun run = install(rules("MATH"), env);
    List<MutationDetails> all = generate(env);
    assertTrue(mutators(all).contains("MathMutator"));
    Collection<MutationDetails> kept = PlanInterceptorFactory.plan(run, all, "controller");
    assertFalse(mutators(kept).contains("MathMutator"), "a mutant of a mutator the selection excludes is not tested");
    assertTrue(events("mutantTested").isEmpty(), "and not reported as Ignored either");
    assertFalse(events("planReady").get(0).contains("MathMutator"), "nor planned");
    ControllerEventsListenerFactory.endRun(run, new LinkedHashMap<>(), new ArrayList<>());
    assertTrue(events("warning").isEmpty(), events("warning").toString());
  }

  @Test
  void aMutatorOutsideDefaultsIsDroppedTheSameWay() throws Exception {
    ControllerRun run = install(rules("REMOVE_CONDITIONALS_ORDER_IF"), Map.of());
    List<MutationDetails> all = generate(Map.of());
    Collection<MutationDetails> kept = PlanInterceptorFactory.plan(run, all, "controller");
    assertTrue(mutators(all).contains("RemoveConditionalMutator_ORDER_IF"), "generated for the rule");
    assertFalse(mutators(kept).contains("RemoveConditionalMutator_ORDER_IF"));
    assertTrue(mutators(kept).contains("MathMutator"), "the active mutators are still tested");
  }

  @Test
  void aMinionBuildsThePlainSelectionAndResolvesEveryKeptId() throws Exception {
    Map<String, String> env = Map.of("MUTATION_MUTATORS", EXCLUDE_MATH);
    ControllerRun run = install(rules("MATH"), env);
    Collection<MutationDetails> kept = PlanInterceptorFactory.plan(run, generate(env), "controller");
    ControllerRun.uninstall();
    org.pitest.mutationtest.engine.Mutater minion = new ControllerEngineFactory()
        .createEngine(EngineArguments.arguments().withMutators(List.of("DEFAULTS")), env)
        .createMutator(new ClassloaderByteArraySource(getClass().getClassLoader()));
    for (MutationDetails d : kept) {
      assertTrue(minion.getMutation(d.getId()) != null, d.getId().toString());
    }
    assertFalse(mutators(new ArrayList<>(generate(env))).contains("MathMutator"));
  }

  @Test
  void aFilterlessRuleUnderAnIncludeSelectionStillGetsTheDefaultMutatorsGenerated() throws Exception {
    Map<String, String> env = Map.of("MUTATION_MUTATORS", "{\"include\":[\"MATH\"]}");
    install("{\"rules\":[{\"path\":\"src/test/java/**\",\"reason\":\"r\"}]}", env);
    assertTrue(mutators(generate(env)).contains("ConditionalsBoundaryMutator"));
  }

  @Test
  void aNumberedMutatorIdIsNotDroppedAndItsFilterMatches() throws Exception {
    ControllerRun run = install(rules("REMOVE_SWITCH"), Map.of());
    List<MutationDetails> all = generate(Map.of());
    Collection<MutationDetails> kept = PlanInterceptorFactory.plan(run, all, "controller");
    assertTrue(mutators(all).stream().anyMatch(m -> m.startsWith("RemoveSwitchMutator_")), mutators(all).toString());
    assertTrue(IgnoreRules.parse(rules("REMOVE_SWITCH")).rules.get(0).mutatorOk("RemoveSwitchMutator_3"));
    assertFalse(kept.isEmpty());
  }

  @Test
  void aMissingUnionWarnsWhenASelectionAndRulesExist() throws Exception {
    ControllerRun run = install(rules("MATH"), Map.of("MUTATION_MUTATORS", EXCLUDE_MATH));
    assertTrue(run.unionMissing());
    generate(Map.of("MUTATION_MUTATORS", EXCLUDE_MATH));
    assertFalse(run.unionMissing());
  }
}
