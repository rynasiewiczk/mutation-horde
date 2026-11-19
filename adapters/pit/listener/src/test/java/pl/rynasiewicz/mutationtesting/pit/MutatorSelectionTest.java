package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MutatorSelectionTest {
  private static final String PKG = "org.pitest.mutationtest.engine.gregor.mutators.";
  private static final String MATH = PKG + "MathMutator";
  private static final String BOUNDARY = PKG + "ConditionalsBoundaryMutator";
  private static final String NULL_RETURNS = PKG + "returns.NullReturnValsMutator";
  private static final String EQUAL_IF = PKG + "RemoveConditionalMutator_EQUAL_IF";
  private static final String EQUAL_ELSE = PKG + "RemoveConditionalMutator_EQUAL_ELSE";
  private static final String FROM_A_PLUGIN = "com.example.CustomMutator";

  private static MutatorSelection of(String json) {
    return MutatorSelection.parse(json);
  }

  @Test
  void anAbsentOrBlankVariableFiltersNothing() {
    assertNull(MutatorSelection.fromEnv(Map.of()));
    assertNull(MutatorSelection.fromEnv(Map.of(MutatorSelection.ENV, " ")));
  }

  @Test
  void anEmptySelectionKeepsEveryMutator() {
    MutatorSelection s = of("{\"include\":[],\"exclude\":[]}");
    assertTrue(s.keeps(MATH));
    assertTrue(s.keeps(FROM_A_PLUGIN));
    assertTrue(s.warnings().isEmpty());
  }

  @Test
  void anExcludedIdDropsOnlyThatMutator() {
    MutatorSelection s = of("{\"exclude\":[\"MATH\"]}");
    assertFalse(s.keeps(MATH));
    assertTrue(s.keeps(BOUNDARY));
    assertTrue(s.keeps(FROM_A_PLUGIN));
  }

  @Test
  void anIncludeKeepsOnlyTheNamedMutatorsAndGroups() {
    MutatorSelection s = of("{\"include\":[\"math\",\"RETURNS\"]}");
    assertTrue(s.keeps(MATH));
    assertTrue(s.keeps(NULL_RETURNS));
    assertFalse(s.keeps(BOUNDARY));
    assertFalse(s.keeps(FROM_A_PLUGIN));
  }

  @Test
  void aGroupIncludeExpandsToItsMembers() {
    MutatorSelection defaults = of("{\"include\":[\"DEFAULTS\"]}");
    assertTrue(defaults.keeps(BOUNDARY));
    assertTrue(defaults.keeps(EQUAL_ELSE));
    assertFalse(defaults.keeps(EQUAL_IF));
    assertTrue(of("{\"include\":[\"STRONGER\"]}").keeps(EQUAL_IF));
    assertTrue(of("{\"include\":[\"ALL\"]}").keeps(EQUAL_IF));
  }

  @Test
  void patternsAreGlobs() {
    MutatorSelection s = of("{\"exclude\":[\"REMOVE_CONDITIONALS_*_IF\"]}");
    assertFalse(s.keeps(EQUAL_IF));
    assertTrue(s.keeps(EQUAL_ELSE));
  }

  @Test
  void excludeWinsOverInclude() {
    MutatorSelection s = of("{\"include\":[\"DEFAULTS\"],\"exclude\":[\"MATH\"]}");
    assertFalse(s.keeps(MATH));
    assertTrue(s.keeps(BOUNDARY));
  }

  @Test
  void anUnknownNameWarnsAndDropsNothing() {
    MutatorSelection s = of("{\"exclude\":[\"NOPE\",\"MATH\"]}");
    assertEquals(1, s.warnings().size());
    assertTrue(s.warnings().get(0).contains("NOPE"));
    assertFalse(s.keeps(MATH));
    assertTrue(s.keeps(BOUNDARY));
  }

  @Test
  void unreadableJsonKeepsEverythingAndWarns() {
    MutatorSelection s = of("{\"include\":");
    assertEquals(1, s.warnings().size());
    assertTrue(s.keeps(MATH));
  }

  @Test
  void runKeepsOnlyMutantsTheSelectionAllows() throws Exception {
    java.util.Properties props = new java.util.Properties();
    props.setProperty("eventsFile", "events");
    props.setProperty("reportPath", "report.json");
    props.setProperty("workspaceRoot", ".");
    ControllerRun run = new ControllerRun(props, List.of(), null,
        Map.of(MutatorSelection.ENV, "{\"exclude\":[\"MATH\"]}"));
    org.pitest.mutationtest.engine.Location location = org.pitest.mutationtest.engine.Location
        .location(org.pitest.classinfo.ClassName.fromString("a.C"), "m", "()V");
    org.pitest.mutationtest.engine.MutationDetails math = new org.pitest.mutationtest.engine.MutationDetails(
        new org.pitest.mutationtest.engine.MutationIdentifier(location, 1, MATH), "C.kt", "x", 1, 0);
    org.pitest.mutationtest.engine.MutationDetails boundary = new org.pitest.mutationtest.engine.MutationDetails(
        new org.pitest.mutationtest.engine.MutationIdentifier(location, 2, BOUNDARY), "C.kt", "x", 1, 0);
    assertFalse(run.keeps(math));
    assertTrue(run.keeps(boundary));
  }

  @Test
  void aNumberedRemoveSwitchMutantIsNamedByRemoveSwitch() {
    String switchMutant = PKG + "experimental.RemoveSwitchMutator_3";
    assertFalse(of("{\"exclude\":[\"REMOVE_SWITCH\"]}").keeps(switchMutant));
    assertTrue(of("{\"include\":[\"remove_switch\"]}").keeps(switchMutant));
    assertFalse(of("{\"include\":[\"MATH\"]}").keeps(switchMutant));
    assertTrue(of("{\"include\":[\"ALL\"]}").keeps(switchMutant));
  }

  @Test
  void anIncludeOfOnlyUnknownNamesKeepsNothingAndWarns() {
    MutatorSelection s = of("{\"include\":[\"NOPE\"]}");
    assertEquals(2, s.warnings().size());
    assertTrue(s.warnings().get(1).contains("no mutants will run"));
    assertFalse(s.keeps(MATH));
    assertFalse(s.keeps(FROM_A_PLUGIN));
  }

  @Test
  void anIncludeOutsideTheActiveMutatorsWarns() {
    MutatorSelection s = of("{\"include\":[\"NON_VOID_METHOD_CALLS\",\"MATH\"]}");
    List<String> warnings = s.inactiveWarnings(List.of());
    assertEquals(1, warnings.size());
    assertTrue(warnings.get(0).contains("NON_VOID_METHOD_CALLS"));
    assertFalse(warnings.get(0).contains("names MATH"));
    assertTrue(s.inactiveWarnings(List.of("DEFAULTS", "NON_VOID_METHOD_CALLS")).isEmpty());
    assertTrue(of("{\"include\":[\"EXPERIMENTAL_SWITCH\"]}").inactiveWarnings(List.of("STRONGER")).isEmpty());
    assertEquals(1, of("{\"include\":[\"MATH\"]}").inactiveWarnings(List.of("STRONGER", "-MATH")).size());
  }

  @Test
  void anUnknownConfiguredMutatorGroupSkipsTheInactiveWarning() {
    assertTrue(of("{\"include\":[\"NON_VOID_METHOD_CALLS\"]}").inactiveWarnings(List.of("MY_PLUGIN_GROUP")).isEmpty());
  }
}
