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
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import pl.rynasiewicz.mutationtesting.pit.FlakyBaseline.Run;
import pl.rynasiewicz.mutationtesting.pit.FlakyBaseline.Verdict;
import pl.rynasiewicz.mutationtesting.pit.JUnitXml.Outcome;

/** Compares Unmutated test runs against the shared cases in `adapters/contract/unmutated-run-cases.json`. */
class FlakyBaselineTest {
  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> cases() throws Exception {
    Map<String, Object> doc = (Map<String, Object>) MiniJson.parse(Files.readString(Path.of("../../contract/unmutated-run-cases.json")));
    return (List<Map<String, Object>>) (List<?>) doc.get("cases");
  }

  private static Outcome outcome(String name) {
    switch (name) {
      case "passed":
        return Outcome.PASSED;
      case "failed":
        return Outcome.FAILED;
      default:
        return Outcome.NOT_RUN;
    }
  }

  @SuppressWarnings("unchecked")
  private static Run run(Map<String, Object> json) {
    Map<String, Object> raw = (Map<String, Object>) json.get("outcomes");
    Map<String, Outcome> outcomes = null;
    if (raw != null) {
      outcomes = new LinkedHashMap<>();
      for (Map.Entry<String, Object> e : raw.entrySet()) outcomes.put(e.getKey(), outcome((String) e.getValue()));
    }
    return new Run(((Double) json.get("exitCode")).intValue(), outcomes);
  }

  @SuppressWarnings("unchecked")
  @TestFactory
  Stream<DynamicTest> sharedCases() throws Exception {
    return cases().stream().map(c -> DynamicTest.dynamicTest("shared case: " + c.get("name"), () -> {
      List<Run> runs = new ArrayList<>();
      for (Object r : (List<Object>) c.get("runs")) runs.add(run((Map<String, Object>) r));
      Map<String, Object> expect = (Map<String, Object>) c.get("expect");
      Verdict v = FlakyBaseline.combine(runs);
      assertEquals(expect.get("green"), v.green);
      assertEquals(expect.get("flaky"), v.flaky);
      assertEquals(expect.get("warnings"), v.warnings);
      assertEquals(expect.get("failures"), v.failures);
      assertEquals(expect.get("allCrashed"), v.allCrashed);
    }));
  }

  @Test
  void aNonZeroExitNamingNoFailingTestIsACrash() {
    assertTrue(new Run(1, Map.of("T", Outcome.PASSED)).crashed());
    assertFalse(new Run(1, Map.of("T", Outcome.FAILED)).crashed());
  }
}
