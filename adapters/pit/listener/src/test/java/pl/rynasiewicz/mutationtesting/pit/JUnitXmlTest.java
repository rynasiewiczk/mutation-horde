package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pl.rynasiewicz.mutationtesting.pit.JUnitXml.Outcome;

/** Reads surefire and Gradle JUnit XML into outcomes keyed by the `killedBy` id form. */
class JUnitXmlTest {
  @TempDir Path dir;

  private static final String ENGINE = "[engine:junit-jupiter]/";

  static String suite(String... cases) {
    return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><testsuite name=\"s\">" + String.join("", cases) + "</testsuite>";
  }

  static String ok(String cls, String name) {
    return "<testcase name=\"" + name + "\" classname=\"" + cls + "\" time=\"0.1\"/>";
  }

  static String bad(String cls, String name, String tag) {
    return "<testcase name=\"" + name + "\" classname=\"" + cls + "\"><" + tag + " message=\"m\"/></testcase>";
  }

  static String skipped(String cls, String name) {
    return "<testcase name=\"" + name + "\" classname=\"" + cls + "\"><skipped/></testcase>";
  }

  private Map<String, Outcome> read(String... suites) throws Exception {
    for (int i = 0; i < suites.length; i++) Files.writeString(dir.resolve("TEST-" + i + ".xml"), suites[i]);
    return JUnitXml.readDirectory(dir);
  }

  @Test
  void outcomesAreMapped() throws Exception {
    Map<String, Outcome> o = read(suite(ok("a.A", "p"), bad("a.A", "f", "failure"), bad("a.A", "e", "error"), skipped("a.A", "s")));
    assertEquals(Outcome.PASSED, o.get(ENGINE + "[class:a.A]/[method:p()]"));
    assertEquals(Outcome.FAILED, o.get(ENGINE + "[class:a.A]/[method:f()]"));
    assertEquals(Outcome.FAILED, o.get(ENGINE + "[class:a.A]/[method:e()]"));
    assertEquals(Outcome.NOT_RUN, o.get(ENGINE + "[class:a.A]/[method:s()]"));
  }

  @Test
  void aSkippedTestIsNotRunLikeNotExecuted() {
    assertEquals(Outcome.NOT_RUN, JUnitXml.parse(suite(skipped("a.A", "s"))).values().iterator().next());
  }

  @Test
  void methodNamesKeepOrGainParentheses() {
    assertEquals(ENGINE + "[class:a.A]/[method:m()]", JUnitXml.killedBy("a.A", "m"));
    assertEquals(ENGINE + "[class:a.A]/[method:m()]", JUnitXml.killedBy("a.A", "m()"));
    assertEquals(ENGINE + "[class:a.A]/[method:sum(int, int)]", JUnitXml.killedBy("a.A", "sum(int, int)"));
  }

  @Test
  void parameterizedInvocationsShareTheMethodAndTheWorstOutcomeWins() {
    Map<String, Outcome> o = JUnitXml.parse(suite(
        ok("a.A", "sum(int)[1]"), bad("a.A", "sum(int)[2]", "failure"), ok("a.A", "sum(int)[3]")));
    assertEquals(1, o.size());
    assertEquals(Outcome.FAILED, o.get(ENGINE + "[class:a.A]/[method:sum(int)]"));
  }

  @Test
  void nestedClassesBecomeNestedClassSegments() {
    assertEquals(ENGINE + "[class:a.Outer]/[nested-class:Inner]/[method:m()]", JUnitXml.killedBy("a.Outer$Inner", "m"));
    assertEquals(ENGINE + "[class:a.Outer]/[nested-class:Inner]/[nested-class:Deep]/[method:m()]",
        JUnitXml.killedBy("a.Outer$Inner$Deep", "m"));
  }

  @Test
  void aTestInTwoFilesIsMergedByName() throws Exception {
    Map<String, Outcome> o = read(suite(ok("a.A", "m")), suite(bad("a.A", "m", "failure")));
    assertEquals(Outcome.FAILED, o.get(ENGINE + "[class:a.A]/[method:m()]"));
  }

  @Test
  void aMissingDirectoryIsASetupError() {
    assertTrue(assertThrows(IllegalStateException.class, () -> JUnitXml.readDirectory(dir.resolve("gone"))).getMessage().contains("gone"));
  }

  @Test
  void anEmptyDirectoryIsASetupError() {
    assertTrue(assertThrows(IllegalStateException.class, () -> JUnitXml.readDirectory(dir)).getMessage().contains("no test results"));
  }

  @Test
  void aMalformedFileNamesIt() throws Exception {
    Files.writeString(dir.resolve("TEST-bad.xml"), "<testsuite><testcase");
    assertTrue(assertThrows(IllegalStateException.class, () -> JUnitXml.readDirectory(dir)).getMessage().contains("TEST-bad.xml"));
  }

  @Test
  void aDoctypeIsRefused() throws Exception {
    Files.writeString(dir.resolve("TEST-x.xml"), "<!DOCTYPE x [<!ENTITY e \"v\">]><testsuite/>");
    assertThrows(IllegalStateException.class, () -> JUnitXml.readDirectory(dir));
  }

  @Test
  void onlyTestFilesAreRead() throws Exception {
    Files.writeString(dir.resolve("other.xml"), "not xml");
    Files.writeString(dir.resolve("TEST-a.xml"), suite(ok("a.A", "m")));
    assertEquals(1, JUnitXml.readDirectory(dir).size());
  }

  @Test
  void aSuiteWithNoCasesIsNotAnError() throws Exception {
    Files.writeString(dir.resolve("TEST-a.xml"), suite(ok("a.A", "m")));
    Files.writeString(dir.resolve("TEST-b.xml"), suite());
    assertEquals(List.of(ENGINE + "[class:a.A]/[method:m()]"), List.copyOf(JUnitXml.readDirectory(dir).keySet()));
  }

  @org.junit.jupiter.api.Test
  void surefireRerunMarkersAndRepeatedEntriesAreFlaky() {
    java.util.Map<String, JUnitXml.Outcome> out = JUnitXml.parse(
        "<testsuite><testcase classname=\"p.T\" name=\"a\"><flakyFailure/></testcase>"
            + "<testcase classname=\"p.T\" name=\"b\"><failure/></testcase>"
            + "<testcase classname=\"p.T\" name=\"b\"/>"
            + "<testcase classname=\"p.T\" name=\"c\"><failure/></testcase>"
            + "<testcase classname=\"p.T\" name=\"c\"><failure/></testcase></testsuite>");
    assertEquals(JUnitXml.Outcome.FLAKY, out.get(JUnitXml.killedBy("p.T", "a")));
    assertEquals(JUnitXml.Outcome.FLAKY, out.get(JUnitXml.killedBy("p.T", "b")));
    assertEquals(JUnitXml.Outcome.FAILED, out.get(JUnitXml.killedBy("p.T", "c")));
  }

  @org.junit.jupiter.api.Test
  void aFailingInvocationOfAParameterizedTestStaysFailed() {
    java.util.Map<String, JUnitXml.Outcome> out = JUnitXml.parse(
        "<testsuite><testcase classname=\"p.T\" name=\"m[1]\"><failure/></testcase>"
            + "<testcase classname=\"p.T\" name=\"m[2]\"/></testsuite>");
    assertEquals(JUnitXml.Outcome.FAILED, out.get(JUnitXml.killedBy("p.T", "m")));
  }
}
