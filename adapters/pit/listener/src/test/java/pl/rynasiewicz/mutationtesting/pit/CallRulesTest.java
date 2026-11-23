package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pitest.classinfo.ClassName;
import org.pitest.classpath.ClassloaderByteArraySource;
import org.pitest.mutationtest.EngineArguments;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.gregor.config.GregorEngineFactory;
import pl.rynasiewicz.mutationtesting.pit.fixtures.CallFixtures;

/** `call` rules over mutants PIT's own engine generates for {@link CallFixtures}. */
class CallRulesTest {
  private static final String OUTER = CallFixtures.class.getName();
  private static final String PKG = "pl.rynasiewicz.mutationtesting.pit.fixtures.";
  private static List<MutationDetails> all;

  @TempDir Path root;

  @BeforeAll
  static void generate() {
    all = new GregorEngineFactory()
        .createEngine(EngineArguments.arguments().withMutators(List.of("ALL")))
        .createMutator(new ClassloaderByteArraySource(CallFixtures.class.getClassLoader()))
        .findMutations(ClassName.fromString(OUTER));
  }

  private static byte[] bytes(String className) throws IOException {
    try (InputStream in = CallRulesTest.class.getClassLoader()
        .getResourceAsStream(className.replace('.', '/') + ".class")) {
      return in == null ? null : in.readAllBytes();
    }
  }

  private static CallSlices slices() {
    return new CallSlices(CallRulesTest::bytes);
  }

  private static IgnoreRules.Rule rule(String call, String... mutators) {
    String filter = mutators.length == 0 ? ""
        : ",\"mutators\":[" + java.util.Arrays.stream(mutators).map(m -> "\"" + m + "\"").collect(Collectors.joining(",")) + "]";
    IgnoreRules rules = IgnoreRules.parse("{\"rules\":[{\"call\":\"" + call + "\"" + filter + ",\"reason\":\"r\"}]}");
    assertEquals(List.of(), rules.warnings);
    return rules.rules.get(0);
  }

  private static List<MutationDetails> in(String method) {
    return all.stream().filter(d -> d.getMethod().equals(method)).collect(Collectors.toList());
  }

  private static String simple(MutationDetails d) {
    return d.getMutator().substring(d.getMutator().lastIndexOf('.') + 1);
  }

  private static Set<String> mutators(List<MutationDetails> ds) {
    return ds.stream().map(CallRulesTest::simple).collect(Collectors.toCollection(TreeSet::new));
  }

  private static List<MutationDetails> matched(IgnoreRules.Rule rule, String method) {
    CallSlices slices = slices();
    return in(method).stream().filter(d -> slices.matches(rule, d)).collect(Collectors.toList());
  }

  private static List<MutationDetails> unmatched(IgnoreRules.Rule rule, String method) {
    CallSlices slices = slices();
    return in(method).stream().filter(d -> !slices.matches(rule, d)).collect(Collectors.toList());
  }

  private static long count(List<MutationDetails> ds, String mutator) {
    return ds.stream().filter(d -> simple(d).equals(mutator)).count();
  }

  @Test
  void theFixtureProducesMutantsForEveryScenario() {
    for (String m : List.of("guarded", "arith", "ternary", "staticTernary", "both", "viaLocal", "multiLine",
        "neighbours", "overloads", "subclass", "other", "construct", "nested", "afterBranch")) {
      assertFalse(in(m).isEmpty(), m);
    }
    assertFalse(all.stream().noneMatch(d -> d.getMethod().startsWith("lambda$")));
  }

  @Test
  void aCallRuleIgnoresTheInvokeAndTheMutantsOnItsReceiverAndArguments() {
    IgnoreRules.Rule rule = rule("Sink.log");
    assertEquals(in("arith").size(), matched(rule, "arith").size(), "every mutant of audit.log(a + b*c) is on the call");
    assertTrue(unmatched(rule, "arith").isEmpty());
  }

  @Test
  void aMutantOnAnotherPartOfTheStatementIsKept() {
    IgnoreRules.Rule rule = rule("Sink.log");
    List<MutationDetails> kept = unmatched(rule, "guarded");
    assertTrue(mutators(kept).contains("ConditionalsBoundaryMutator"), kept.toString());
    assertTrue(mutators(kept).contains("NegateConditionalsMutator"), kept.toString());
    assertEquals(Set.of("VoidMethodCallMutator"), mutators(matched(rule, "guarded")).stream()
        .filter(m -> m.startsWith("Void")).collect(Collectors.toSet()));
  }

  @Test
  void theSliceIsTransitive() {
    List<MutationDetails> math = in("arith").stream().filter(d -> simple(d).equals("MathMutator")).collect(Collectors.toList());
    assertEquals(2, math.size(), "a + b*c has an add and a multiply");
    assertEquals(2, count(matched(rule("Sink.log"), "arith"), "MathMutator"));
  }

  @Test
  void theConditionalJumpsOfAnOperandAreIncluded() {
    for (String method : List.of("ternary", "staticTernary", "both", "nested")) {
      String call = method.equals("staticTernary") ? "Sink.stat" : "Sink.log";
      assertEquals(in(method).size(), matched(rule(call), method).size(), method);
    }
  }

  @Test
  void anOperandComputedInAnEarlierStatementAndPassedThroughALocalStaysUnmatched() {
    List<MutationDetails> kept = unmatched(rule("Sink.log"), "viaLocal");
    assertEquals(1, count(kept, "MathMutator"), kept.toString());
    assertEquals(1, count(matched(rule("Sink.log"), "viaLocal"), "VoidMethodCallMutator"));
  }

  @Test
  void aCallWhoseArgumentsSpanSeveralLinesMatchesTheArgumentMutantsWhereverTheyAre() {
    // The match is by instruction, not by line: javac numbers the whole call with one line.
    List<MutationDetails> math = matched(rule("Sink.log"), "multiLine").stream()
        .filter(d -> simple(d).equals("MathMutator")).collect(Collectors.toList());
    assertEquals(2, math.size(), "the add on one argument line and the multiply on the next");
    assertTrue(unmatched(rule("Sink.log"), "multiLine").isEmpty());
  }

  @Test
  void aMutantOnAnotherStatementOfTheSameMethodIsKept() {
    List<MutationDetails> kept = unmatched(rule("Sink.log"), "neighbours");
    assertEquals(1, count(kept, "MathMutator"), kept.toString());
    List<MutationDetails> after = unmatched(rule("Sink.log"), "afterBranch");
    assertTrue(count(after, "MathMutator") >= 1, after.toString());
    assertTrue(mutators(after).contains("ConditionalsBoundaryMutator"), after.toString());
  }

  @Test
  void everyOverloadMatches() {
    List<MutationDetails> hit = matched(rule("Sink.log"), "overloads");
    assertEquals(3, count(hit, "VoidMethodCallMutator"), hit.toString());
    assertEquals(1, count(hit, "MathMutator"), "the a + 1 argument of the two-argument overload");
  }

  @Test
  void aLambdaBodyInvokingTheCallMatchesInsideTheLambdaOnly() {
    List<MutationDetails> lambdaBody = all.stream().filter(d -> d.getMethod().startsWith("lambda$lambda$")).collect(Collectors.toList());
    assertFalse(lambdaBody.isEmpty());
    CallSlices slices = slices();
    IgnoreRules.Rule rule = rule("Sink.log");
    assertTrue(lambdaBody.stream().allMatch(d -> slices.matches(rule, d)), lambdaBody.toString());
    assertEquals(in("lambda").size(), unmatched(rule, "lambda").size(), "a * 2 in the enclosing method is kept");
  }

  @Test
  void theTargetMatchesTheOwnersSimpleOrQualifiedNameAndABareMethodAnyOwner() {
    assertTrue(matched(rule("Sink.log"), "other").isEmpty(), "Other.log is not Sink.log");
    assertEquals(in("other").size(), matched(rule("Other.log"), "other").size());
    assertEquals(in("other").size(), matched(rule(PKG + "CallFixtures$Other.log"), "other").size());
    assertEquals(in("other").size(), matched(rule("*.log"), "other").size());
    assertEquals(in("other").size(), matched(rule("log"), "other").size(), "a bare method matches any owner");
    assertEquals(in("arith").size(), matched(rule("log"), "arith").size());
    assertTrue(matched(rule("Sink.stat"), "arith").isEmpty());
  }

  @Test
  void aStaticCallMatchesAndAnInstanceCallThroughASubclassTypedReceiverMatchesTheDeclaringType() {
    assertEquals(in("staticTernary").size(), matched(rule("Sink.stat"), "staticTernary").size());
    assertEquals(in("subclass").size(), matched(rule("SubSink.log"), "subclass").size());
    assertEquals(in("subclass").size(), matched(rule("Sink.log"), "subclass").size(),
        "the receiver is a SubSink, whose superclass declares log");
  }

  @Test
  void aConstructorOperandIsPartOfTheCallsArguments() {
    assertEquals(in("construct").size(), matched(rule("Sink.log"), "construct").size());
    assertTrue(mutators(matched(rule("Sink.log"), "construct")).contains("ConstructorCallMutator"));
    assertTrue(mutators(matched(rule("Sink.log"), "construct")).contains("MathMutator"));
  }

  @Test
  void aMutatorFilterNarrowsTheMatch() {
    List<MutationDetails> hit = matched(rule("Sink.log", "MATH"), "arith");
    assertEquals(2, hit.size());
    assertEquals(Set.of("MathMutator"), mutators(hit));
  }

  @Test
  void aRuleWithNoInvokeMatchesNothing() {
    CallSlices slices = slices();
    IgnoreRules.Rule rule = rule("Nowhere.nothing");
    assertTrue(all.stream().noneMatch(d -> slices.matches(rule, d)));
  }

  @Test
  void unreadableClassBytesMatchNothingAndDoNotThrow() {
    CallSlices none = new CallSlices(name -> null);
    assertTrue(all.stream().noneMatch(d -> none.matches(rule("Sink.log"), d)));
    CallSlices broken = new CallSlices(name -> new byte[] {1, 2, 3});
    assertTrue(all.stream().noneMatch(d -> broken.matches(rule("Sink.log"), d)));
  }

  @Test
  void aCallRuleIgnoresThroughThePlanInterceptorWithTheRuleInItsReason() throws Exception {
    Path source = root.resolve("src/test/java/pl/rynasiewicz/mutationtesting/pit/fixtures");
    Files.createDirectories(source);
    Files.copy(Path.of("src/test/java/pl/rynasiewicz/mutationtesting/pit/fixtures/CallFixtures.java"),
        source.resolve("CallFixtures.java"));
    Files.writeString(root.resolve("events"), "");
    Files.writeString(root.resolve("mutation-ignore.json"),
        "{\"rules\":[{\"call\":\"Sink.log\",\"reason\":\"audit trail\"}]}");
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    ControllerRun run = new ControllerRun(props, List.of(root.resolve("src/test/java")),
        (ControllerRun.ClassBytes) CallRulesTest::bytes, Map.of());
    var kept = PlanInterceptorFactory.plan(run, in("arith"), "controller");
    assertTrue(kept.isEmpty(), "every mutant of audit.log(a + b*c) is ignored: " + kept);
    String events = Files.readString(root.resolve("events"));
    assertTrue(events.contains("\"statusReason\":\"audit trail (ignored by mutation-ignore.json#0)\""), events);
    var neighbours = PlanInterceptorFactory.plan(run, in("neighbours"), "controller");
    assertEquals(1, neighbours.stream().filter(d -> simple(d).equals("MathMutator")).count(), "a * b stays tested");
  }

  @Test
  void bytecodeThatCannotBeReadWarnsOnceAndTheMutantsAreTested() throws Exception {
    Path source = root.resolve("src/test/java/pl/rynasiewicz/mutationtesting/pit/fixtures");
    Files.createDirectories(source);
    Files.copy(Path.of("src/test/java/pl/rynasiewicz/mutationtesting/pit/fixtures/CallFixtures.java"),
        source.resolve("CallFixtures.java"));
    Files.writeString(root.resolve("events"), "");
    Files.writeString(root.resolve("mutation-ignore.json"), "{\"rules\":[{\"call\":\"Sink.log\",\"reason\":\"r\"}]}");
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    ControllerRun run = new ControllerRun(props, List.of(root.resolve("src/test/java")),
        (ControllerRun.ClassBytes) name -> new byte[] {1, 2, 3}, Map.of());
    var kept = PlanInterceptorFactory.plan(run, in("arith"), "controller");
    assertEquals(in("arith").size(), kept.size());
    var warnings = Files.readAllLines(root.resolve("events")).stream().filter(e -> e.contains("\"type\":\"warning\"")).collect(Collectors.toList());
    assertEquals(1, warnings.size(), warnings.toString());
    assertTrue(warnings.get(0).contains("call rules were not applied"), warnings.get(0));
  }

  @Test
  void theListenersPublishedDependenciesAreUnchanged() throws Exception {
    String build = Files.readString(Path.of("build.gradle.kts"));
    assertFalse(build.matches("(?s).*\\n\\s*(api|implementation|runtimeOnly)\\(.*"), build);
  }

  @Test
  void numericConversionsFieldAndArrayIncrementsStayOnTheCall() {
    IgnoreRules.Rule rule = rule("Sink.log");
    for (String m : List.of("narrow", "widen")) {
      assertFalse(in(m).isEmpty(), m);
      assertTrue(count(matched(rule, m), "VoidMethodCallMutator") == 1, m + " the invoke itself");
      assertTrue(unmatched(rule, m).stream().noneMatch(d -> simple(d).equals("MathMutator")
          || simple(d).equals("VoidMethodCallMutator")), m + " " + unmatched(rule, m));
    }
  }

  @Test
  void anIncrementOfAFieldOrArrayElementMatchesTheCallButKeepsTheStoreSide() {
    IgnoreRules.Rule rule = rule("Sink.log");
    for (String m : List.of("fieldInc", "arrInc")) {
      assertEquals(1, count(matched(rule, m), "VoidMethodCallMutator"), m + " the invoke itself");
      assertEquals(1, count(unmatched(rule, m), "MathMutator"), m + " the increment feeds the store, not the call");
    }
  }

  @Test
  void aTryCatchOrSwitchMethodMatchesTheCallButNotItsNeighbours() {
    IgnoreRules.Rule rule = rule("Sink.log");
    for (String m : List.of("tryCatch", "switched")) {
      assertEquals(1, count(matched(rule, m), "MathMutator"), m + " a + 1 inside the call");
      assertEquals(1, count(unmatched(rule, m), "MathMutator"), m + " total = a * 2 is not on the call");
    }
  }

  @Test
  void aKotlinDefaultsBridgeAndCompanionOwnerMatchTheNamedCall() {
    IgnoreRules.Rule rule = rule("Sink.log");
    assertTrue(rule.callMethodMatches("log$default"));
    assertFalse(rule.callMethodMatches("logs$default"));
    IgnoreRules.Rule owned = rule("Outer.log");
    assertTrue(owned.callTargetMatches("pkg.Outer$Companion"));
    assertFalse(owned.callTargetMatches("pkg.Other$Companion"));
  }
}
