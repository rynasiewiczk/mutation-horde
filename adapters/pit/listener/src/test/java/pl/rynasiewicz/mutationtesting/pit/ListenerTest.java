package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.pitest.classinfo.ClassName;
import org.pitest.coverage.TestInfo;
import org.pitest.mutationtest.build.TestFilter;
import org.pitest.mutationtest.DetectionStatus;
import org.pitest.mutationtest.MutationResult;
import org.pitest.mutationtest.MutationStatusTestPair;
import org.pitest.mutationtest.engine.Location;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.MutationIdentifier;

class ListenerTest {
  @TempDir Path root;

  private static final String MUTATOR =
      "org.pitest.mutationtest.engine.gregor.mutators.MathMutator";

  private static MutationDetails details(String cls, int index, int line, String description) {
    Location location = Location.location(ClassName.fromString(cls), "add", "(II)I");
    MutationIdentifier id = new MutationIdentifier(location, index, MUTATOR);
    return new MutationDetails(id, cls.substring(cls.lastIndexOf('.') + 1) + ".kt", description,
        line, 0);
  }

  private static MutationResult result(MutationDetails d, DetectionStatus status) {
    return new MutationResult(d, new MutationStatusTestPair(1, status, "a.ATest.kills()"));
  }

  private static String json(MutationDetails d, Optional<MutationResult> r, List<String> src) {
    return Mutants.json(d, r, src, () -> Smap.EMPTY);
  }

  @Test
  void everyPitStatusMapsToTheReportSchema() {
    Map<DetectionStatus, String> expected = new EnumMap<>(DetectionStatus.class);
    expected.put(DetectionStatus.KILLED, "Killed");
    expected.put(DetectionStatus.SURVIVED, "Survived");
    expected.put(DetectionStatus.NO_COVERAGE, "NoCoverage");
    expected.put(DetectionStatus.TIMED_OUT, "Timeout");
    expected.put(DetectionStatus.NON_VIABLE, "CompileError");
    expected.put(DetectionStatus.MEMORY_ERROR, "RuntimeError");
    expected.put(DetectionStatus.RUN_ERROR, "RuntimeError");
    expected.put(DetectionStatus.EQUIVALENT, "Ignored");
    expected.put(DetectionStatus.NOT_STARTED, "RuntimeError");
    expected.put(DetectionStatus.STARTED, "RuntimeError");
    for (DetectionStatus s : DetectionStatus.values()) {
      assertEquals(expected.get(s), Statuses.reportStatus(s), s.name());
    }
  }

  @Test
  void anEquivalentMutantIsIgnoredWithTheReasonEquivalent() {
    MutationDetails d = details("a.B", 3, 1, "replaced");
    String m = json(d, Optional.of(result(d, DetectionStatus.EQUIVALENT)), List.of("x"));
    assertTrue(m.contains("\"status\":\"Ignored\""), m);
    assertTrue(m.contains("\"statusReason\":\"equivalent\""), m);
  }

  @Test
  void theIdIsClassMethodDescriptorIndexesAndMutator() {
    assertEquals("a.B#add(II)I@3:MathMutator", Mutants.id(details("a.B", 3, 1, "x").getId()));
  }

  @Test
  void twoMutantsOfOneMutatorOnOneLineGetDistinctIds() {
    assertNotEquals(Mutants.id(details("a.B", 3, 7, "x").getId()),
        Mutants.id(details("a.B", 9, 7, "x").getId()));
  }

  @Test
  void theLocationIsTheWholeLine() {
    String m = json(details("a.B", 1, 2, "x"), Optional.empty(), List.of("one", "  two();"));
    assertTrue(m.contains("\"start\":{\"line\":2,\"column\":1},\"end\":{\"line\":2,\"column\":9}"), m);
    assertTrue(m.contains("\"status\":\"Pending\""), m);
  }

  @Test
  void aLinePastTheFileEndIsRemappedThroughTheKotlinDebugSmap() {
    String smap = "SMAP\nB.kt\nKotlin\n*S Kotlin\n*F\n+ 1 B.kt\na/B\n*L\n1#1,5:1\n*E\n"
        + "*S KotlinDebug\n*F\n+ 1 B.kt\na/B\n*L\n4#1:33,3\n*E\n";
    Smap parsed = Smap.fromClass(classWithSmap(smap));
    String m = Mutants.json(details("a.B", 1, 34, "x"), Optional.empty(),
        List.of("1", "2", "3", "four();", "5"), () -> parsed);
    assertTrue(m.contains("\"start\":{\"line\":4,\"column\":1},\"end\":{\"line\":4,\"column\":8}"), m);
    assertTrue(m.contains("\"pit\":{\"line\":34"), m);
  }

  @Test
  void aLineWithNoSmapEntryIsLeftAsIs() {
    Smap parsed = Smap.parse("*S KotlinDebug\n*L\n4#1:33,3\n*E\n");
    assertEquals(40, parsed.callSite(40));
    assertEquals(4, parsed.callSite(35));
    assertEquals(12, Smap.parse("*S Kotlin\n*L\n4#1:12,3\n*E\n").callSite(12));
  }

  private static byte[] classWithSmap(String smap) {
    ClassWriter w = new ClassWriter(0);
    w.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "a/B", null, "java/lang/Object", null);
    w.visitSource("B.kt", smap);
    w.visitEnd();
    return w.toByteArray();
  }

  private ControllerRun run(String target, String exclude) throws Exception {
    Path src = root.resolve("src/main/kotlin");
    Files.createDirectories(src.resolve("a/b"));
    Files.writeString(src.resolve("a/b/C.kt"), "class C\n");
    Files.createDirectories(src.resolve("a/d"));
    Files.writeString(src.resolve("a/d/E.kt"), "class E\n");
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    if (target != null) props.setProperty("target", target);
    if (exclude != null) props.setProperty("excludeDescriptions", exclude);
    return new ControllerRun(props, List.of(src), null);
  }

  @Test
  void excludeDescriptionsDropsOnlyMatchingMutants() throws Exception {
    ControllerRun run = run(null, "removed call to kotlin/jvm/internal/Intrinsics::.*");
    assertFalse(run.keeps(details("a.b.C", 1, 1,
        "removed call to kotlin/jvm/internal/Intrinsics::checkNotNullParameter")));
    assertTrue(run.keeps(details("a.b.C", 1, 1, "removed call to kotlin/collections/CollectionsKt::first")));
  }

  @Test
  void targetKeepsMutantsInTheNamedFilesAndDirectories() throws Exception {
    assertEquals("src/main/kotlin/a/b/C.kt", run(null, null).path(details("a.b.C", 1, 1, "x")));
    ControllerRun file = run("src/main/kotlin/a/b/C.kt", null);
    assertTrue(file.keeps(details("a.b.C", 1, 1, "x")));
    assertFalse(file.keeps(details("a.d.E", 1, 1, "x")));
    ControllerRun dirs = run("src/main/kotlin/a/d/, src/main/kotlin/a/b/C.kt", null);
    assertTrue(dirs.keeps(details("a.d.E", 1, 1, "x")));
    assertTrue(dirs.keeps(details("a.b.C", 1, 1, "x")));
    assertFalse(run("src/main/kotlin/a/b/C", null).keeps(details("a.b.C", 1, 1, "x")));
  }

  private ControllerRun runWithChangedLines(String json) throws Exception {
    Path src = root.resolve("src/main/kotlin");
    Files.createDirectories(src.resolve("a/b"));
    Files.writeString(src.resolve("a/b/C.kt"), "class C\n".repeat(10));
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    Map<String, String> env = new LinkedHashMap<>();
    if (json != null) {
      Path file = root.resolve("changed.json");
      Files.writeString(file, json);
      env.put(ChangedLines.ENV, file.toString());
    }
    return new ControllerRun(props, List.of(src), (ControllerRun.ClassBytes) null, env);
  }

  @Test
  void aDiffRunKeepsMutantsOnChangedLinesAndDropsTheRest() throws Exception {
    ControllerRun run = runWithChangedLines(
        "{\"src/main/kotlin/a/b/C.kt\": [[3, 5], [9, 9]], \"other/D.kt\": [[1, 1]]}");
    assertTrue(run.keeps(details("a.b.C", 1, 3, "x")));
    assertTrue(run.keeps(details("a.b.C", 1, 5, "x")));
    assertTrue(run.keeps(details("a.b.C", 1, 9, "x")));
    assertFalse(run.keeps(details("a.b.C", 1, 2, "x")));
    assertFalse(run.keeps(details("a.b.C", 1, 6, "x")));
  }

  @Test
  void aDiffRunDropsEveryMutantOfAFileTheMapDoesNotName() throws Exception {
    assertFalse(runWithChangedLines("{\"other/D.kt\": [[1, 9]]}")
        .keeps(details("a.b.C", 1, 3, "x")));
    assertFalse(runWithChangedLines("{}").keeps(details("a.b.C", 1, 3, "x")));
  }

  @Test
  void withoutTheEnvVarNoMutantIsFilteredByLine() throws Exception {
    assertTrue(runWithChangedLines(null).keeps(details("a.b.C", 1, 300, "x")));
  }

  private ControllerRun runWithSmap(String changed, String smap, String source) throws Exception {
    Path src = root.resolve("src/main/kotlin");
    Files.createDirectories(src.resolve("a/b"));
    Files.writeString(src.resolve("a/b/C.kt"), source);
    Path file = root.resolve("changed.json");
    Files.writeString(file, changed);
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    byte[] bytes = smap == null ? null : classWithSmap(smap);
    return new ControllerRun(props, List.of(src), name -> bytes,
        Map.of(ChangedLines.ENV, file.toString()));
  }

  private static final String INLINE_SMAP = "SMAP\nC.kt\nKotlin\n*S Kotlin\n*F\n+ 1 C.kt\na/b/C\n*L\n"
      + "1#1,5:1\n*E\n*S KotlinDebug\n*F\n+ 1 C.kt\na/b/C\n*L\n4#1:33,3\n*E\n";
  private static final String FIVE_LINES = "a\nb\nc\nfour()\ne\n";

  @Test
  void aMutantInCodeInlinedIntoAChangedLineIsKept() throws Exception {
    ControllerRun run = runWithSmap("{\"src/main/kotlin/a/b/C.kt\": [[4, 4]]}", INLINE_SMAP, FIVE_LINES);
    assertTrue(run.keeps(details("a.b.C", 1, 34, "x")));
  }

  @Test
  void aMutantInCodeInlinedIntoAnUnchangedLineIsDropped() throws Exception {
    ControllerRun run = runWithSmap("{\"src/main/kotlin/a/b/C.kt\": [[1, 2]]}", INLINE_SMAP, FIVE_LINES);
    assertFalse(run.keeps(details("a.b.C", 1, 34, "x")));
  }

  @Test
  void aMutantWhoseLineCannotBeMappedIsDroppedAndCounted() throws Exception {
    String changed = "{\"src/main/kotlin/a/b/C.kt\": [[1, 1], [99, 99]]}";
    ControllerRun noSmap = runWithSmap(changed, null, FIVE_LINES);
    assertFalse(noSmap.keeps(details("a.b.C", 1, 99, "x")));
    assertEquals(1, noSmap.unmapped());
    ControllerRun gap = runWithSmap(changed, INLINE_SMAP, FIVE_LINES);
    assertFalse(gap.keeps(details("a.b.C", 1, 99, "x")));
    assertTrue(gap.keeps(details("a.b.C", 1, 1, "x")));
    assertEquals(1, gap.unmapped());
  }

  @Test
  void theUnmappedNoteReportsEachClassOnceNotACumulativeCount() throws Exception {
    ControllerRun run = runWithSmap("{\"src/main/kotlin/a/b/C.kt\": [[99, 99]]}", null, FIVE_LINES);
    assertNull(run.takeUnmappedNote());
    run.keeps(details("a.b.C", 1, 99, "x"));
    run.keeps(details("a.b.C", 1, 98, "x"));
    assertTrue(run.takeUnmappedNote().contains("dropped 2 mutant"));
    assertNull(run.takeUnmappedNote());
    run.keeps(details("a.b.C", 1, 97, "x"));
    assertTrue(run.takeUnmappedNote().contains("dropped 1 mutant"));
  }

  private ControllerRun runWithTests(String tests) {
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    if (tests != null) props.setProperty("tests", tests);
    return new ControllerRun(props, List.of(), null);
  }

  private static TestInfo test(String definingClass) {
    return new TestInfo(definingClass, definingClass + ".works()", 1, Optional.empty(), 1);
  }

  @Test
  void testsNarrowsEachMutantToTheNamedTestFiles() {
    ControllerRun run = runWithTests(",src/test/kotlin/a/b/CTest.kt, src/test/java/a/d/ETest.java");
    TestFilter filter = TestSelectionFactory.filter(() -> run);
    MutationDetails mutant = details("a.b.C", 1, 1, "x");
    assertTrue(filter.include(test("a.b.CTest"), mutant));
    assertTrue(filter.include(test("a.b.CTest$Nested"), mutant));
    assertTrue(filter.include(test("a.d.ETest"), mutant));
    assertFalse(filter.include(test("a.b.OtherTest"), mutant));
    assertFalse(filter.include(test("x.b.CTest"), mutant));
    assertFalse(filter.include(test("a.bb.CTest"), mutant));
  }

  @Test
  void emptyTestsKeepsEveryTest() {
    MutationDetails mutant = details("a.b.C", 1, 1, "x");
    assertTrue(runWithTests(null).runsTest(test("a.b.AnyTest")));
    assertTrue(runWithTests(",").runsTest(test("a.b.AnyTest")));
    assertTrue(TestSelectionFactory.filter(() -> null).include(test("a.b.AnyTest"), mutant));
  }

  /** The controller joins `${tests}` with ';' (RunSettings.TESTS_SEPARATOR); the leading ',' is the pom's. */
  @Test
  void testsJoinedWithSemicolonsKeepEveryNamedFile() {
    ControllerRun run = runWithTests(",src/test/java/shop/PricingTest.java;src/test/java/shop/ShippingTest.java");
    assertTrue(run.runsTest(test("shop.PricingTest")));
    assertTrue(run.runsTest(test("shop.ShippingTest")));
    assertFalse(run.runsTest(test("shop.OtherTest")));
  }

  @Test
  void theTestFilterIsRegisteredAndOnByDefault() throws Exception {
    String services = new String(getClass().getResourceAsStream(
        "/META-INF/services/org.pitest.mutationtest.build.TestFilterFactory").readAllBytes());
    assertTrue(services.contains(TestSelectionFactory.class.getName()), services);
    assertTrue(new TestSelectionFactory().provides().isOnByDefault());
  }

  @Test
  void aMissingRequiredPropertyNamesIt() {
    IllegalStateException e = assertThrows(IllegalStateException.class,
        () -> new ControllerRun(new Properties(), List.of(), null));
    assertTrue(e.getMessage().contains("eventsFile"), e.getMessage());
  }

  @Test
  void theReportIsSchemaVersionTwoWithSourcesAndRelativeKeys() {
    Map<String, List<String>> mutants = new LinkedHashMap<>();
    MutationDetails d = details("a.B", 1, 1, "x");
    mutants.put("src/a/B.kt", List.of(json(d, Optional.of(result(d, DetectionStatus.KILLED)),
        List.of("val x = 1"))));
    String doc = ReportDocument.json(root, mutants, p -> List.of("val x = 1", "val y = \"2\""));
    assertTrue(doc.startsWith("{\"schemaVersion\":\"2\""), doc);
    assertTrue(doc.contains("\"src/a/B.kt\":{\"language\":\"kotlin\",\"source\":\"val x = 1\\nval y = \\\"2\\\"\""), doc);
    assertFalse(doc.contains("Pending"), doc);
    assertFalse(doc.contains("\\\\"), doc);
  }

  @Test
  void jsonStringsAreEscaped() {
    assertEquals("\"a\\\"b\\\\c\\n\\t\\u0001\"", Json.str("a\"b\\c\n\t\u0001"));
    assertEquals("null", Json.str(null));
  }

  @Test
  void pitsScoreCountsItsOwnDetectedStatuses() {
    String line = Statuses.pitScoreLine(List.of(DetectionStatus.KILLED, DetectionStatus.NON_VIABLE,
        DetectionStatus.SURVIVED, DetectionStatus.NO_COVERAGE));
    assertTrue(line.startsWith("PIT mutation score: 50.0% (2 of 4 detected"), line);
    assertTrue(line.contains("the report-schema score does not"), line);
    assertTrue(Statuses.pitScoreLine(List.of()).startsWith("PIT mutation score: none"));
  }

  private String endedRunEvents(DetectionStatus... statuses) throws Exception {
    ControllerRun run = runWithTests(null);
    Files.writeString(run.eventsFile, "");
    ControllerEventsListenerFactory.endRun(run, new LinkedHashMap<>(), List.of(statuses));
    return Files.readString(run.eventsFile);
  }

  @Test
  void aRunWithEveryMutantFinishedEmitsRunFinished() throws Exception {
    assertTrue(endedRunEvents(DetectionStatus.KILLED, DetectionStatus.SURVIVED)
        .contains("\"type\":\"runFinished\""));
  }

  @Test
  void aNotStartedMutantLeavesTheRunWithoutRunFinished() throws Exception {
    assertFalse(endedRunEvents(DetectionStatus.KILLED, DetectionStatus.NOT_STARTED)
        .contains("runFinished"));
  }

  @Test
  void aStartedMutantStillEmitsRunFinishedSoTheTargetCanBeScored() throws Exception {
    assertTrue(endedRunEvents(DetectionStatus.KILLED, DetectionStatus.STARTED)
        .contains("\"type\":\"runFinished\""));
  }

  @Test
  void aStartedMutantEmitsAWarningBeforeRunFinished() throws Exception {
    String events = endedRunEvents(DetectionStatus.KILLED, DetectionStatus.STARTED);
    int warning = events.indexOf("\"type\":\"warning\"");
    assertTrue(warning >= 0, events);
    assertTrue(events.contains("\"message\":\"1 mutant"), events);
    assertTrue(warning < events.indexOf("\"type\":\"runFinished\""), events);
  }

  @Test
  void aRunWithoutAStartedMutantEmitsNoWarning() throws Exception {
    assertFalse(endedRunEvents(DetectionStatus.KILLED, DetectionStatus.NOT_STARTED)
        .contains("warning"));
    assertFalse(endedRunEvents(DetectionStatus.KILLED).contains("warning"));
  }

  @Test
  void anyStartedIsTrueOnlyForAStartedStatus() {
    assertTrue(Statuses.anyStarted(List.of(DetectionStatus.KILLED, DetectionStatus.STARTED)));
    assertFalse(Statuses.anyStarted(List.of(DetectionStatus.KILLED, DetectionStatus.NOT_STARTED)));
    assertFalse(Statuses.anyStarted(List.of()));
  }
}
