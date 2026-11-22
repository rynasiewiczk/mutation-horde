package pl.rynasiewicz.mutationtesting.pit;

import org.pitest.classpath.ClassPath;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.pitest.mutationtest.EngineArguments;

class MutatorSelectionTest {
  private static MutatorSelection of(String json) {
    return MutatorSelection.parse(json);
  }

  /** The mutators PIT's own engine generates for [json] over a build that sets [configured]. */
  private static Collection<String> generated(String json, List<String> configured) {
    EngineArguments args = EngineArguments.arguments().withMutators(configured);
    return new ControllerEngineFactory().createEngine(args, Map.of(MutatorSelection.ENV, json))
        .getMutatorNames();
  }

  @Test
  void anAbsentOrBlankVariableSelectsNothing() {
    assertNull(MutatorSelection.fromEnv(Map.of()));
    assertNull(MutatorSelection.fromEnv(Map.of(MutatorSelection.ENV, " ")));
  }

  @Test
  void anEmptySelectionLeavesTheBuildsMutatorsAlone() {
    MutatorSelection s = of("{\"include\":[],\"exclude\":[]}");
    assertEquals(List.of("STRONGER"), s.mutators(List.of("STRONGER")));
    assertEquals(List.of("DEFAULTS"), s.mutators(List.of()));
    assertTrue(s.warnings().isEmpty());
  }

  @Test
  void excludeBecomesNativeMinusEntries() {
    MutatorSelection s = of("{\"exclude\":[\"MATH\"]}");
    assertEquals(List.of("DEFAULTS", "-MATH"), s.mutators(List.of()));
    assertEquals(List.of("STRONGER", "-MATH"), s.mutators(List.of("STRONGER")));
  }

  @Test
  void globsAndGroupsExpandToIdsInTheExclusion() {
    List<String> out = of("{\"exclude\":[\"REMOVE_CONDITIONALS_*_IF\"]}").mutators(List.of());
    assertEquals(List.of("DEFAULTS", "-REMOVE_CONDITIONALS_ORDER_IF", "-REMOVE_CONDITIONALS_EQUAL_IF"), out);
  }

  @Test
  void includeIsTheMutatorList() {
    List<String> out = of("{\"include\":[\"math\",\"RETURNS\"]}").mutators(List.of("DEFAULTS"));
    assertEquals(List.of("MATH", "TRUE_RETURNS", "FALSE_RETURNS", "EMPTY_RETURNS", "NULL_RETURNS",
        "PRIMITIVE_RETURNS"), out);
  }

  @Test
  void excludeWinsOverInclude() {
    assertEquals(List.of("MATH", "INVERT_NEGS", "-MATH"),
        of("{\"include\":[\"MATH\",\"INVERT_NEGS\"],\"exclude\":[\"MATH\"]}").mutators(List.of()));
  }

  @Test
  void theEngineGeneratesOnlyTheSelectedMutators() {
    Collection<String> names = generated("{\"exclude\":[\"MATH\"]}", List.of());
    assertFalse(names.contains("MATH"));
    assertTrue(names.contains("CONDITIONALS_BOUNDARY"));
    assertEquals(List.of("MATH"), List.copyOf(generated("{\"include\":[\"math\"]}", List.of())));
  }

  @Test
  void anIncludeOutsideTheBuildsMutatorsIsGenerated() {
    assertTrue(generated("{\"include\":[\"NON_VOID_METHOD_CALLS\"]}", List.of())
        .contains("NON_VOID_METHOD_CALLS"));
  }

  @Test
  void anUnknownNameWarnsAndExcludesNothing() {
    MutatorSelection s = of("{\"exclude\":[\"NOPE\",\"MATH\"]}");
    assertEquals(1, s.warnings().size());
    assertTrue(s.warnings().get(0).contains("NOPE"));
    assertEquals(List.of("DEFAULTS", "-MATH"), s.mutators(List.of()));
  }

  @Test
  void unreadableJsonLeavesTheBuildsMutatorsAndWarns() {
    MutatorSelection s = of("{\"include\":");
    assertEquals(1, s.warnings().size());
    assertEquals(List.of("DEFAULTS"), s.mutators(List.of()));
  }

  @Test
  void anIncludeOfOnlyUnknownNamesGeneratesNothingAndWarns() {
    MutatorSelection s = of("{\"include\":[\"NOPE\"]}");
    assertEquals(2, s.warnings().size());
    assertTrue(s.warnings().get(1).contains("no mutants will run"));
    assertTrue(generated("{\"include\":[\"NOPE\"]}", List.of()).isEmpty());
  }

  @Test
  void aNumberedRemoveSwitchIsSelectedByItsGroup() {
    assertEquals(List.of("DEFAULTS", "-REMOVE_SWITCH"),
        of("{\"exclude\":[\"remove_switch\"]}").mutators(List.of()));
  }

  private static ControllerRun runWith(String json) {
    java.util.Properties props = new java.util.Properties();
    props.setProperty("eventsFile", "events");
    props.setProperty("reportPath", "report.json");
    props.setProperty("workspaceRoot", ".");
    return new ControllerRun(props, List.of(), (ClassPath) null, Map.of(MutatorSelection.ENV, json));
  }

  @Test
  void aSelectionWithoutTheControllerEngineWarnsThatItIsNotApplied() {
    ControllerRun run = runWith("{\"exclude\":[\"MATH\"]}");
    assertEquals(1, run.selectionWarnings("gregor").size());
    assertTrue(run.selectionWarnings("gregor").get(0).contains("mutationEngine"));
    assertTrue(run.selectionWarnings("controller").isEmpty());
  }

  @Test
  void theEngineIsRegisteredByName() throws Exception {
    String services = new String(getClass().getResourceAsStream(
        "/META-INF/services/org.pitest.mutationtest.MutationEngineFactory").readAllBytes());
    assertTrue(services.contains(ControllerEngineFactory.class.getName()), services);
    assertEquals("controller", new ControllerEngineFactory().name());
  }
}
