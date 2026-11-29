package pl.rynasiewicz.mutationtesting.pit;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/**
 * Reads the JUnit XML that surefire and Gradle write (`TEST-*.xml`) into outcomes by test id. Ids are
 * in the form PIT reports in `killedBy` for JUnit 5 (`[engine:junit-jupiter]/[class:C]/[method:m()]`),
 * so a flaky name matches a mutant's killer. The XML carries no parameter types for a method without
 * parameters, and a parameterized method's invocations share one id (worst outcome wins).
 */
final class JUnitXml {
  private JUnitXml() {}

  /** What a test did in one run; skipped tests did not run. */
  enum Outcome {
    PASSED,
    FAILED,
    /** Passed after a retry within the run (surefire `flakyFailure`, or one test reported twice with both results). */
    FLAKY,
    NOT_RUN;

    Outcome worst(Outcome other) {
      if (this == FAILED || other == FAILED) return FAILED;
      if (this == FLAKY || other == FLAKY) return FLAKY;
      if (this == PASSED || other == PASSED) return PASSED;
      return NOT_RUN;
    }
  }

  private static final String ENGINE = "[engine:junit-jupiter]/";

  /** Outcomes of every `TEST-*.xml` in [dir]; a missing directory or no test results is a setup error. */
  static Map<String, Outcome> readDirectory(Path dir) {
    if (!Files.isDirectory(dir)) throw new IllegalStateException(dir + ": no test report directory was written");
    List<Path> files;
    try (Stream<Path> s = Files.list(dir)) {
      files = s.filter(p -> {
        String n = p.getFileName().toString();
        return n.startsWith("TEST-") && n.endsWith(".xml");
      }).sorted().collect(Collectors.toList());
    } catch (IOException e) {
      throw new IllegalStateException(dir + ": " + e.getMessage(), e);
    }
    Map<String, Outcome> merged = new LinkedHashMap<>();
    for (Path file : files) {
      Map<String, Outcome> one;
      try {
        one = parse(Files.readString(file, StandardCharsets.UTF_8));
      } catch (IllegalStateException | IOException e) {
        throw new IllegalStateException(file.getFileName() + " is not readable JUnit XML: " + e.getMessage(), e);
      }
      one.forEach((k, v) -> merged.merge(k, v, Outcome::worst));
    }
    if (merged.isEmpty()) throw new IllegalStateException(dir + " holds no test results");
    return merged;
  }

  /** Outcomes in one report; invocations of one method share its id. */
  static Map<String, Outcome> parse(String xml) {
    Document doc;
    try {
      DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
      f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
      f.setXIncludeAware(false);
      f.setExpandEntityReferences(false);
      DocumentBuilder b = f.newDocumentBuilder();
      b.setErrorHandler(null);
      doc = b.parse(new InputSource(new StringReader(xml)));
    } catch (Exception e) {
      throw new IllegalStateException(e.getMessage(), e);
    }
    Map<String, Outcome> raw = new LinkedHashMap<>();
    Map<String, String> ids = new LinkedHashMap<>();
    NodeList cases = doc.getElementsByTagName("testcase");
    for (int i = 0; i < cases.getLength(); i++) {
      Element c = (Element) cases.item(i);
      String key = c.getAttribute("classname") + "#" + c.getAttribute("name");
      ids.put(key, killedBy(c.getAttribute("classname"), c.getAttribute("name")));
      Outcome o = outcome(c);
      Outcome before = raw.get(key);
      // The same test reported twice with different results is a retry: it is flaky, not failed.
      raw.put(key, before == null ? o : before == o ? o : mixed(before, o));
    }
    Map<String, Outcome> out = new LinkedHashMap<>();
    raw.forEach((key, o) -> out.merge(ids.get(key), o, Outcome::worst));
    return out;
  }

  private static Outcome mixed(Outcome a, Outcome b) {
    boolean ran = a != Outcome.NOT_RUN && b != Outcome.NOT_RUN;
    return ran ? Outcome.FLAKY : a.worst(b);
  }

  private static Outcome outcome(Element testcase) {
    if (has(testcase, "failure") || has(testcase, "error")) return Outcome.FAILED;
    if (has(testcase, "flakyFailure") || has(testcase, "flakyError")) return Outcome.FLAKY;
    if (has(testcase, "skipped")) return Outcome.NOT_RUN;
    return Outcome.PASSED;
  }

  private static boolean has(Element e, String tag) {
    return e.getElementsByTagName(tag).getLength() > 0;
  }

  /** The `killedBy` form of a JUnit 5 test: nested classes (`Outer$Inner`) become `[nested-class:]` segments. */
  static String killedBy(String className, String name) {
    List<String> parts = new ArrayList<>();
    Collections.addAll(parts, className.split("\\$"));
    StringBuilder b = new StringBuilder(ENGINE).append("[class:").append(parts.get(0)).append(']');
    for (String nested : parts.subList(1, parts.size())) b.append("/[nested-class:").append(nested).append(']');
    String method = name.replaceFirst("\\[\\d+\\]$", "");
    if (!method.contains("(")) method += "()";
    return b.append("/[method:").append(method).append(']').toString();
  }
}
