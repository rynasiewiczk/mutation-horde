package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.pitest.classinfo.ClassName;
import org.pitest.mutationtest.engine.Location;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.MutationIdentifier;

class IgnoreRulesTest {
  @TempDir Path root;

  private static final String PKG = "org.pitest.mutationtest.engine.gregor.mutators.";
  private static final String MATH = PKG + "MathMutator";
  private static final String BOUNDARY = PKG + "ConditionalsBoundaryMutator";

  private static MutationDetails mutant(String cls, String file, int index, int line, String mutator) {
    Location location = Location.location(ClassName.fromString(cls), "add", "(II)I");
    return new MutationDetails(new MutationIdentifier(location, index, mutator), file,
        "replaced", line, 0);
  }

  private ControllerRun run(String rulesFile, String target, ControllerRun.ClassBytes bytes) throws Exception {
    Path src = root.resolve("src/main/kotlin");
    Files.createDirectories(src.resolve("a/b"));
    Files.writeString(src.resolve("a/b/C.kt"), "one\ntwo\nthree\nfour();\nfive\n");
    Files.createDirectories(src.resolve("a/d"));
    Files.writeString(src.resolve("a/d/E.kt"), "class E\n");
    if (rulesFile != null) Files.writeString(root.resolve("mutation-ignore.json"), rulesFile);
    Files.writeString(root.resolve("events"), "");
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    if (target != null) props.setProperty("target", target);
    return new ControllerRun(props, List.of(src), bytes, Map.of());
  }

  private ControllerRun run(String rulesFile) throws Exception {
    return run(rulesFile, null, name -> null);
  }

  private List<String> events() throws Exception {
    return Files.readAllLines(root.resolve("events"));
  }

  private List<String> events(String type) throws Exception {
    return events().stream().filter(e -> e.contains("\"type\":\"" + type + "\"")).collect(Collectors.toList());
  }

  private static String rules(String... entries) {
    return "{\"rules\":[" + String.join(",", entries) + "]}";
  }

  private static String pathRule(String glob, String reason, String... mutators) {
    String filter = mutators.length == 0 ? ""
        : ",\"mutators\":[" + java.util.Arrays.stream(mutators).map(m -> "\"" + m + "\"").collect(Collectors.joining(",")) + "]";
    return "{\"path\":\"" + glob + "\"" + filter + ",\"reason\":\"" + reason + "\"}";
  }

  private static List<String> names(Collection<MutationDetails> ds) {
    return ds.stream().map(d -> d.getClassName().asJavaName() + "@" + d.getId().getFirstIndex()).collect(Collectors.toList());
  }

  @Test
  void aMissingFileMeansNoIgnoresAndNoWarning() throws Exception {
    ControllerRun run = run(null);
    MutationDetails d = mutant("a.b.C", "C.kt", 1, 2, MATH);
    assertEquals(List.of("a.b.C@1"), names(PlanInterceptorFactory.plan(run, List.of(d), "controller")));
    assertTrue(events("warning").isEmpty(), events().toString());
    assertNull(run.partialReason());
  }

  @Test
  void aMalformedFileWarnsOnceAppliesNoRuleAndMakesTheRunPartial() throws Exception {
    for (String bad : List.of("{not json", "[]", "{\"rules\": 3}", "")) {
      Files.deleteIfExists(root.resolve("events"));
      ControllerRun run = run(bad);
      MutationDetails d = mutant("a.b.C", "C.kt", 1, 2, MATH);
      assertEquals(List.of("a.b.C@1"), names(PlanInterceptorFactory.plan(run, List.of(d), "controller")), bad);
      assertEquals(1, events("warning").size(), events().toString());
      assertTrue(events("warning").get(0).contains("no ignore rule was applied"), events().toString());
      ControllerEventsListenerFactory.endRun(run, new LinkedHashMap<>(), List.of());
      String finished = events("runFinished").get(0);
      assertTrue(finished.contains("\"partial\":true"), finished);
      assertTrue(finished.contains("mutation-ignore.json is malformed"), finished);
    }
  }

  @Test
  void aWellFormedFileLeavesTheRunNotPartial() throws Exception {
    ControllerRun run = run(rules(pathRule("src/**", "x")));
    ControllerEventsListenerFactory.endRun(run, new LinkedHashMap<>(), List.of());
    assertFalse(events("runFinished").get(0).contains("partial"), events().toString());
  }

  @Test
  void aRuleWithoutAReasonIsRejectedWithAWarningAndTheOthersStillApply() throws Exception {
    ControllerRun run = run(rules("{\"path\":\"src/**\"}", "{\"path\":\"src/**\",\"reason\":\"  \"}",
        pathRule("src/main/kotlin/a/b/**", "kept")));
    MutationDetails d = mutant("a.b.C", "C.kt", 1, 2, MATH);
    assertEquals(List.of(), names(PlanInterceptorFactory.plan(run, List.of(d), "controller")));
    assertEquals(2, events("warning").size(), events().toString());
    assertTrue(events("warning").get(0).contains("mutation-ignore.json#0"), events().toString());
    assertTrue(events("mutantTested").get(0).contains("kept (ignored by mutation-ignore.json#2)"), events().toString());
  }

  @Test
  void aRuleNeedsExactlyOneOfPathAndCall() throws Exception {
    ControllerRun run = run(rules("{\"reason\":\"r\"}", "{\"path\":\"a\",\"call\":\"b\",\"reason\":\"r\"}"));
    assertEquals(2, run.ignoreWarnings().size(), run.ignoreWarnings().toString());
  }

  @Test
  void aPathMatchIsIgnoredWithTheSourceInItsReasonAndAMutantTestedEvent() throws Exception {
    ControllerRun run = run(rules(pathRule("src/main/kotlin/a/b/*.kt", "generated")));
    MutationDetails inside = mutant("a.b.C", "C.kt", 1, 2, MATH);
    MutationDetails outside = mutant("a.d.E", "E.kt", 2, 1, MATH);
    assertEquals(List.of("a.d.E@2"), names(PlanInterceptorFactory.plan(run, List.of(inside, outside), "controller")));
    List<String> tested = events("mutantTested");
    assertEquals(1, tested.size(), events().toString());
    assertTrue(tested.get(0).contains("\"file\":\"src/main/kotlin/a/b/C.kt\""), tested.get(0));
    assertTrue(tested.get(0).contains("\"status\":\"Ignored\""), tested.get(0));
    assertTrue(tested.get(0).contains("\"statusReason\":\"generated (ignored by mutation-ignore.json#0)\""), tested.get(0));
    assertTrue(events("planReady").get(0).contains("a.b.C#add(II)I@1:MathMutator"), "an ignored mutant is in planReady");
  }

  @Test
  void aSingleStarStaysInOneFolderAndDoubleStarSpansFolders() throws Exception {
    ControllerRun narrow = run(rules(pathRule("src/*.kt", "r")));
    MutationDetails d = mutant("a.b.C", "C.kt", 1, 2, MATH);
    assertEquals(1, PlanInterceptorFactory.plan(narrow, List.of(d), "controller").size());
    Files.writeString(root.resolve("mutation-ignore.json"), rules(pathRule("**/C.kt", "r")));
    assertEquals(0, PlanInterceptorFactory.plan(new ControllerRun(props(), List.of(root.resolve("src/main/kotlin")),
        (ControllerRun.ClassBytes) name -> null, Map.of()), List.of(d), "controller").size());
  }

  private Properties props() {
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    return props;
  }

  @Test
  void aMutatorFilterNamesPitIdsAndGroups() throws Exception {
    ControllerRun run = run(rules(pathRule("src/**", "only math", "MATH"),
        pathRule("src/**", "a group", "REMOVE_CONDITIONALS"), pathRule("src/**", "boundary", "CONDITIONALS_BOUNDARY")));
    MutationDetails math = mutant("a.b.C", "C.kt", 1, 2, MATH);
    MutationDetails boundary = mutant("a.b.C", "C.kt", 2, 2, BOUNDARY);
    MutationDetails removal = mutant("a.b.C", "C.kt", 3, 2, PKG + "RemoveConditionalMutator_ORDER_IF");
    MutationDetails other = mutant("a.b.C", "C.kt", 4, 2, PKG + "IncrementsMutator");
    assertEquals(List.of("a.b.C@4"),
        names(PlanInterceptorFactory.plan(run, List.of(math, boundary, removal, other), "controller")));
    String all = String.join("\n", events("mutantTested"));
    assertTrue(all.contains("only math (ignored by mutation-ignore.json#0)"), all);
    assertTrue(all.contains("a group (ignored by mutation-ignore.json#1)"), all);
    assertTrue(all.contains("boundary (ignored by mutation-ignore.json#2)"), all);
  }

  @Test
  void anUnknownMutatorWarnsAndTheRuleMatchesNothing() throws Exception {
    ControllerRun run = run(rules(pathRule("src/**", "r", "NO_SUCH_MUTATOR")));
    MutationDetails d = mutant("a.b.C", "C.kt", 1, 2, MATH);
    assertEquals(List.of("a.b.C@1"), names(PlanInterceptorFactory.plan(run, List.of(d), "controller")));
    assertEquals(1, events("warning").size(), events().toString());
    assertTrue(events("warning").get(0).contains("unknown mutator 'NO_SUCH_MUTATOR'"), events().toString());
    assertTrue(events("warning").get(0).contains("mutation-ignore.json#0"), events().toString());
  }

  @Test
  void aMutantOutsideTheTargetIsNotReportedAtAll() throws Exception {
    ControllerRun run = run(rules(pathRule("src/**", "r")), "src/main/kotlin/a/d", name -> null);
    MutationDetails outside = mutant("a.b.C", "C.kt", 1, 2, MATH);
    assertEquals(List.of(), names(PlanInterceptorFactory.plan(run, List.of(outside), "controller")));
    assertTrue(events("mutantTested").isEmpty(), events().toString());
    assertFalse(events("planReady").get(0).contains("a.b.C"), events().toString());
    assertTrue(run.ignoredMutants().isEmpty());
  }

  @Test
  void mutantsThatAreNotIgnoredAreTestedUnchanged() throws Exception {
    ControllerRun run = run(rules(pathRule("src/main/kotlin/a/d/**", "r")));
    List<MutationDetails> all = new ArrayList<>(List.of(mutant("a.b.C", "C.kt", 1, 2, MATH), mutant("a.b.C", "C.kt", 2, 3, BOUNDARY)));
    assertEquals(List.of("a.b.C@1", "a.b.C@2"), names(PlanInterceptorFactory.plan(run, all, "controller")));
    assertTrue(events("mutantTested").isEmpty());
  }

  @Test
  void anIgnoredMutantIsInTheFinalReportAtItsSmapMappedLocationAndOutsideTheScore() throws Exception {
    String smap = "SMAP\nC.kt\nKotlin\n*S Kotlin\n*F\n+ 1 C.kt\na/b/C\n*L\n1#1,5:1\n*E\n"
        + "*S KotlinDebug\n*F\n+ 1 C.kt\na/b/C\n*L\n4#1:33,3\n*E\n";
    ControllerRun run = run(rules(pathRule("src/main/kotlin/a/b/C.kt", "inlined")), null, name -> classWithSmap(smap));
    MutationDetails d = mutant("a.b.C", "C.kt", 1, 34, MATH);
    assertEquals(List.of(), names(PlanInterceptorFactory.plan(run, List.of(d), "controller")));
    ControllerEventsListenerFactory.endRun(run, new LinkedHashMap<>(), List.of());
    String report = Files.readString(root.resolve("report.json"));
    assertTrue(report.contains("\"src/main/kotlin/a/b/C.kt\""), report);
    assertTrue(report.contains("\"status\":\"Ignored\",\"statusReason\":\"inlined (ignored by mutation-ignore.json#0)\""), report);
    assertTrue(report.contains("\"start\":{\"line\":4,\"column\":1},\"end\":{\"line\":4,\"column\":8}"), report);
    assertTrue(events("runFinished").size() == 1, events().toString());
  }

  private static byte[] classWithSmap(String smap) {
    ClassWriter w = new ClassWriter(0);
    w.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "a/b/C", null, "java/lang/Object", null);
    w.visitSource("C.kt", smap);
    w.visitEnd();
    return w.toByteArray();
  }

  @Test
  void theGlobSemanticsMatchTheOtherAdapters() {
    assertTrue(IgnoreRules.glob("a/**/b.kt").matcher("a/b.kt").matches());
    assertTrue(IgnoreRules.glob("a/**/b.kt").matcher("a/x/y/b.kt").matches());
    assertFalse(IgnoreRules.glob("a/*.kt").matcher("a/x/b.kt").matches());
    assertFalse(IgnoreRules.glob("a/?.kt").matcher("a/xy.kt").matches());
    assertTrue(IgnoreRules.glob("a/c+.kt").matcher("a/c+.kt").matches());
  }
}
