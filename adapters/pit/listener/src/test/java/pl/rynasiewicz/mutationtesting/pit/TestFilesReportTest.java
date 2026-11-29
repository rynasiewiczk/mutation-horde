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
    Path main = root.resolve("m/src/main/java");
    Files.createDirectories(main.resolve("a"));
    Files.writeString(main.resolve("a/C.java"), "package a;\nclass C {}\n");
    Path tests = root.resolve("m/src/test/java/a");
    Files.createDirectories(tests);
    Files.writeString(tests.resolve("ATest.java"), "package a;\nclass ATest {}\n");
    Files.writeString(tests.resolve("BTest.java"), "package a;\nclass BTest {}\n");
    Properties props = new Properties();
    props.setProperty("eventsFile", root.resolve("events").toString());
    props.setProperty("reportPath", root.resolve("out/report.json").toString());
    props.setProperty("workspaceRoot", root.toString());
    Map<String, byte[]> classes = Map.of("a.ATest", classFile("a.ATest", "ATest.java"),
        "a.BTest", classFile("a.BTest", "BTest.java"));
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
}
