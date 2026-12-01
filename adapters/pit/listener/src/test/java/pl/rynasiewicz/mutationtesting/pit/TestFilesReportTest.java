package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
import org.pitest.mutationtest.DetectionStatus;
import org.pitest.mutationtest.MutationResult;
import org.pitest.mutationtest.MutationStatusTestPair;
import org.pitest.mutationtest.engine.Location;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.MutationIdentifier;

class TestFilesReportTest {
  @TempDir Path root;

  private static final String MUTATOR = "org.pitest.mutationtest.engine.gregor.mutators.MathMutator";
  private static final String KILLER =
      "a.ATest.[engine:junit-jupiter]/[class:a.ATest]/[method:kills()]";
  private static final String COVERER =
      "a.BTest.[engine:junit-jupiter]/[class:a.BTest]/[method:covers()]";

  private static MutationDetails details(int index) {
    Location location = Location.location(ClassName.fromString("a.C"), "add", "(II)I");
    return new MutationDetails(new MutationIdentifier(location, index, MUTATOR), "C.java", "x", 1, 0);
  }

  private static MutationResult result(MutationDetails d, List<String> killing, List<String> covering) {
    DetectionStatus status = killing.isEmpty() ? DetectionStatus.SURVIVED : DetectionStatus.KILLED;
    return new MutationResult(d, new MutationStatusTestPair(killing.size(), status, killing, List.of(), covering));
  }

  private static byte[] classFile(String name, String sourceFile) {
    ClassWriter w = new ClassWriter(0);
    w.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, name.replace('.', '/'), null, "java/lang/Object", null);
    w.visitSource(sourceFile, null);
    w.visitEnd();
    return w.toByteArray();
  }

  private ControllerRun run() throws Exception {
    return run(root.resolve("out/report.json"), null);
  }

  private ControllerRun run(Path reportPath, String testsProp) throws Exception {
    Path main = root.resolve("m/src/main/java");
    Files.createDirectories(main.resolve("a"));
    Files.writeString(main.resolve("a/C.java"), "package a;\nclass C {}\n");
    Path tests = root.resolve("m/src/test/java/a");
    Files.createDirectories(tests);
    Files.writeString(tests.resolve("ATest.java"), "package a;\nclass ATest {}\n");
    Files.writeString(tests.resolve("BTest.java"), "package a;\nclass BTest {}\n");
    Files.createDirectories(reportPath.getParent());
    Properties props = new Properties();
    props.setProperty("eventsFile", reportPath.resolveSibling("events").toString());
    props.setProperty("reportPath", reportPath.toString());
    if (testsProp != null) props.setProperty("tests", testsProp);
    props.setProperty("workspaceRoot", root.toString());
    Files.writeString(tests.resolve("KTest.kt"), "package a\nclass Other\n");
    Map<String, byte[]> classes = Map.of("a.ATest", classFile("a.ATest", "ATest.java"),
        "a.BTest", classFile("a.BTest", "BTest.java"), "a.Other", classFile("a.Other", "KTest.kt"));
    ControllerRun.ClassBytes bytes = classes::get;
    return new ControllerRun(props, List.of(main), bytes, Map.of());
  }

  /** Runs [results] through the run's mutant JSON and writes the report as the listener does. */
  private String report(ControllerRun run, List<MutationResult> results) throws Exception {
    Files.writeString(run.eventsFile, "");
    List<String> mutants = new ArrayList<>();
    List<DetectionStatus> statuses = new ArrayList<>();
    for (MutationResult r : results) {
      mutants.add(run.mutant(r.getDetails(), Optional.of(r)));
      statuses.add(r.getStatus());
    }
    Map<String, List<String>> byFile = new LinkedHashMap<>();
    byFile.put("m/src/main/java/a/C.java", mutants);
    ControllerEventsListenerFactory.endRun(run, byFile, statuses);
    return Files.readString(run.reportPath);
  }

  private static org.pitest.coverage.TestInfo test(String definingClass) {
    return new org.pitest.coverage.TestInfo(definingClass, definingClass + ".works()", 1, Optional.empty(), 1);
  }

  private static int count(String text, String part) {
    int n = 0;
    for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + part.length())) n++;
    return n;
  }

  @Test
  void theReportListsEachKillingAndCoveringTestOnceUnderItsFileHoweverManyMutantsNameIt() throws Exception {
    String doc = report(run(), List.of(
        result(details(1), List.of(KILLER), List.of(KILLER, COVERER)),
        result(details(2), List.of(KILLER), List.of(KILLER)),
        result(details(3), List.of(), List.of(COVERER))));
    assertTrue(doc.contains("\"testFilesIncomplete\":true"), doc);
    assertTrue(doc.contains("\"m/src/test/java/a/ATest.java\":{\"tests\":[{\"id\":" + Json.str(KILLER)
        + ",\"name\":" + Json.str("[engine:junit-jupiter]/[class:a.ATest]/[method:kills()]") + "}]}"), doc);
    assertTrue(doc.contains("\"m/src/test/java/a/BTest.java\":{\"tests\":[{\"id\":" + Json.str(COVERER)), doc);
    assertEquals(1, count(doc, "\"id\":" + Json.str(KILLER)), doc);
    assertEquals(1, count(doc, "\"id\":" + Json.str(COVERER)), doc);
    assertTrue(doc.contains("\"killedBy\":[" + Json.str(KILLER) + "]"), doc);
  }

  @Test
  void aReportWithNoKillingOrCoveringTestsHasNoTestFiles() throws Exception {
    String doc = report(run(), List.of(result(details(1), List.of(), List.of())));
    assertFalse(doc.contains("testFiles"), doc);
  }

  @Test
  void anIdThatDoesNotResolveStaysInKilledByAndIsAbsentFromTestFiles() throws Exception {
    String gone = "z.Missing.[engine:junit-jupiter]/[class:z.Missing]/[method:m()]";
    String doc = report(run(), List.of(result(details(1), List.of(KILLER, gone), List.of())));
    assertTrue(doc.contains("\"killedBy\":[" + Json.str(KILLER) + "," + Json.str(gone) + "]"), doc);
    String listed = doc.substring(doc.indexOf("\"testFiles\""));
    assertEquals(1, count(listed, "\"id\":"), listed);
    assertTrue(doc.contains("\"testFilesIncomplete\":true"), doc);
  }

  @Test
  void aRunWhoseIdsAllFailToResolveStillSaysTheListIsIncomplete() throws Exception {
    String gone = "z.Missing.[engine:junit-jupiter]/[class:z.Missing]/[method:m()]";
    String doc = report(run(), List.of(result(details(1), List.of(gone), List.of())));
    assertTrue(doc.contains("\"testFiles\":{},\"testFilesIncomplete\":true"), doc);
  }

  @Test
  void quotesBackslashesAndBacktickNamesWithSpacesAreEscapedInTestFiles() {
    String id = "a.ATest.`it says \"hi\" \\ there`";
    Map<String, Map<String, String>> files = new LinkedHashMap<>();
    files.put("m/src/test/java/a/ATest.java", Map.of(id, "`it says \"hi\" \\ there`"));
    String doc = ReportDocument.json(root, new LinkedHashMap<>(), p -> List.of(), files);
    assertTrue(doc.contains("{\"id\":\"a.ATest.`it says \\\"hi\\\" \\\\ there`\",\"name\":\"`it says \\\"hi\\\" \\\\ there`\"}"), doc);
  }

  @Test
  void withoutAGroupingTheDocumentHasNeitherKey() {
    String doc = ReportDocument.json(root, new LinkedHashMap<>(), p -> List.of());
    assertFalse(doc.contains("testFiles"), doc);
  }

  @Test
  void aKotlinClassInAFileWithAnotherNameIsSelectedThroughTests() throws Exception {
    ControllerRun run = run(root.resolve("out/report.json"), "m/src/test/java/a/KTest.kt");
    assertTrue(run.runsTest(test("a.Other")));
    assertFalse(run.runsTest(test("a.ATest")));
  }

  @Test
  void theClassNameRuleStillSelectsATestByItsFileName() throws Exception {
    ControllerRun run = run(root.resolve("out/report.json"), "m/src/test/java/a/ATest.java");
    assertTrue(run.runsTest(test("a.ATest")));
    assertTrue(run.runsTest(test("a.ATest$Nested")));
    assertFalse(run.runsTest(test("a.BTest")));
  }

  @Test
  void anUnreadableWorkspaceWritesTheReportWithoutTestFilesAndWarnsOnce() throws Exception {
    Path out = Files.createTempDirectory("pit-out");
    ControllerRun run = run(out.resolve("report.json"), null);
    Files.writeString(run.eventsFile, "");
    MutationDetails d = details(1);
    String mutant = run.mutant(d, Optional.of(result(d, List.of(KILLER), List.of())));
    try (var walk = Files.walk(root)) {
      walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
    }
    Map<String, List<String>> byFile = new LinkedHashMap<>();
    byFile.put("m/src/main/java/a/C.java", List.of(mutant));
    ControllerEventsListenerFactory.endRun(run, byFile, List.of(DetectionStatus.KILLED));
    String doc = Files.readString(run.reportPath);
    assertFalse(doc.contains("\"testFiles\""), doc);
    String events = Files.readString(run.eventsFile);
    assertEquals(1, count(events, "testFiles"), events);
    assertTrue(events.contains("\"type\":\"warning\""), events);
    assertTrue(events.contains("\"type\":\"runFinished\""), events);
  }

  private static void deleteTree(Path dir) throws Exception {
    try (var walk = Files.walk(dir)) {
      walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
    }
  }

  @Test
  void anUnreadableWorkspaceMakesRunsTestFalseWithoutThrowingAndTestFilesNullWithAProblem() throws Exception {
    ControllerRun run = run(root.resolve("out/report.json"), "m/src/test/java/a/ATest.java");
    MutationDetails d = details(1);
    run.mutant(d, Optional.of(result(d, List.of(KILLER), List.of())));
    deleteTree(root);
    assertFalse(run.runsTest(test("a.Other")));
    assertFalse(run.runsTest(test("a.BTest")));
    assertEquals(null, run.testFiles());
    String problem = run.takeTestFilesProblem();
    assertTrue(problem != null && problem.contains("testFiles"), String.valueOf(problem));
  }

  @Test
  void theIndexIsBuiltOncePerRunSoALaterDeletedSourceStillResolves() throws Exception {
    ControllerRun run = run(root.resolve("out/report.json"), "m/src/test/java/a/ATest.java");
    assertFalse(run.runsTest(test("a.BTest")));
    Files.delete(root.resolve("m/src/test/java/a/BTest.java"));
    MutationDetails d = details(1);
    run.mutant(d, Optional.of(result(d, List.of(), List.of(COVERER))));
    Map<String, Map<String, String>> files = run.testFiles();
    assertTrue(files != null && files.containsKey("m/src/test/java/a/BTest.java"), String.valueOf(files));
    assertEquals(null, run.takeTestFilesProblem());
  }

  @Test
  void aRealClassPathPicksTheModuleThatBuiltTheTestClass() throws Exception {
    Path main = root.resolve("m/src/main/java");
    Files.createDirectories(main);
    for (String module : List.of("m", "m2")) {
      Path src = root.resolve(module + "/src/test/java/a");
      Files.createDirectories(src);
      Files.writeString(src.resolve("ATest.java"), "package a;\nclass ATest {}\n");
    }
    Path classes = root.resolve("m2/target/test-classes/a");
    Files.createDirectories(classes);
    Files.write(classes.resolve("ATest.class"), classFile("a.ATest", "ATest.java"));
    Files.createDirectories(root.resolve("out"));
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("out/events").toString());
    props.setProperty("reportPath", root.resolve("out/report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    org.pitest.classpath.ClassPath classPath = new org.pitest.classpath.ClassPath(
        new org.pitest.classpath.DirectoryClassPathRoot(root.resolve("m2/target/test-classes").toFile()));
    ControllerRun run = new ControllerRun(props, List.of(main), classPath, Map.of());
    MutationDetails d = details(1);
    run.mutant(d, Optional.of(result(d, List.of(KILLER), List.of())));
    Map<String, Map<String, String>> files = run.testFiles();
    assertTrue(files != null && files.keySet().equals(java.util.Set.of("m2/src/test/java/a/ATest.java")), String.valueOf(files));
  }

  @Test
  void theTestFilesObjectMatchesTheReportSchema() throws Exception {
    String doc = report(run(), List.of(result(details(1), List.of(KILLER), List.of(COVERER))));
    Map<?, ?> top = (Map<?, ?>) MiniJson.parse(doc);
    Map<?, ?> testFiles = (Map<?, ?>) top.get("testFiles");
    assertFalse(testFiles.isEmpty());
    for (Object file : testFiles.values()) {
      List<?> tests = (List<?>) ((Map<?, ?>) file).get("tests");
      assertFalse(tests.isEmpty());
      for (Object test : tests) {
        Map<?, ?> definition = (Map<?, ?>) test;
        assertTrue(definition.get("id") instanceof String && definition.get("name") instanceof String, doc);
      }
    }
    assertEquals(Boolean.TRUE, top.get("testFilesIncomplete"));
  }
}
