package pl.rynasiewicz.mutationtesting.pit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import pl.rynasiewicz.mutationtesting.pit.FlakyBaseline.Run;
import pl.rynasiewicz.mutationtesting.pit.FlakyBaseline.Verdict;
import pl.rynasiewicz.mutationtesting.pit.JUnitXml.Outcome;

/** Compares Unmutated test runs, with the policy of dart_mutant's `combineBaselines`. */
class FlakyBaselineTest {
  private static Run run(int exit, Object... nameOutcome) {
    Map<String, Outcome> m = new LinkedHashMap<>();
    for (int i = 0; i < nameOutcome.length; i += 2) m.put((String) nameOutcome[i], (Outcome) nameOutcome[i + 1]);
    return new Run(exit, m);
  }

  private static Run ok(Object... nameOutcome) {
    boolean red = false;
    for (int i = 1; i < nameOutcome.length; i += 2) red |= nameOutcome[i] == Outcome.FAILED;
    return run(red ? 1 : 0, nameOutcome);
  }

  @Test
  void passingInOneRunAndFailingInTheOtherIsFlaky() {
    Verdict v = FlakyBaseline.combine(List.of(ok("T", Outcome.PASSED, "U", Outcome.PASSED), ok("T", Outcome.FAILED, "U", Outcome.PASSED)));
    assertTrue(v.green);
    assertEquals(List.of("T"), v.flaky);
  }

  @Test
  void aTestInOnlyOneRunIsFlaky() {
    Verdict v = FlakyBaseline.combine(List.of(ok("T", Outcome.PASSED), ok("T", Outcome.PASSED, "U", Outcome.PASSED)));
    assertEquals(List.of("U"), v.flaky);
  }

  @Test
  void notRunInOneRunAndRunInTheOtherIsFlaky() {
    assertEquals(List.of("T"), FlakyBaseline.combine(List.of(ok("T", Outcome.NOT_RUN), ok("T", Outcome.PASSED))).flaky);
  }

  @Test
  void aTestSkippedInEveryRunIsNotFlaky() {
    assertTrue(FlakyBaseline.combine(List.of(ok("T", Outcome.NOT_RUN), ok("T", Outcome.NOT_RUN))).flaky.isEmpty());
  }

  @Test
  void aTestFailingInEveryRunIsARedBaselineNotFlakiness() {
    Verdict v = FlakyBaseline.combine(List.of(ok("T", Outcome.FAILED, "U", Outcome.PASSED), ok("T", Outcome.FAILED, "U", Outcome.PASSED)));
    assertFalse(v.green);
    assertEquals(List.of("T"), v.failures);
    assertTrue(v.flaky.isEmpty());
  }

  @Test
  void withThreeRunsRedMeansFailedInAllOfThem() {
    Verdict v = FlakyBaseline.combine(List.of(ok("T", Outcome.FAILED), ok("T", Outcome.PASSED), ok("T", Outcome.FAILED)));
    assertTrue(v.green);
    assertEquals(List.of("T"), v.flaky);
  }

  @Test
  void aCrashedRunIsDroppedWithAWarning() {
    Verdict v = FlakyBaseline.combine(List.of(new Run(1, null), ok("T", Outcome.PASSED), ok("T", Outcome.FAILED)));
    assertTrue(v.green);
    assertEquals(List.of("T"), v.flaky);
    assertEquals(1, v.warnings.size());
    assertTrue(v.warnings.get(0).contains("run 1 crashed"));
  }

  @Test
  void aNonZeroExitNamingNoFailingTestIsACrash() {
    assertTrue(run(1, "T", Outcome.PASSED).crashed());
    assertFalse(ok("T", Outcome.FAILED).crashed());
  }

  @Test
  void everyRunCrashedIsRedWithItsOwnReason() {
    Verdict v = FlakyBaseline.combine(List.of(new Run(1, null), new Run(1, null)));
    assertFalse(v.green);
    assertTrue(v.allCrashed);
    assertTrue(v.failures.isEmpty());
  }

  @Test
  void oneUsableRunWithAFailureIsRed() {
    Verdict v = FlakyBaseline.combine(List.of(new Run(1, null), ok("T", Outcome.FAILED)));
    assertFalse(v.green);
    assertEquals(List.of("T"), v.failures);
  }

  @Test
  void flakyNamesAreSortedAndUnique() {
    Verdict v = FlakyBaseline.combine(List.of(
        ok("B", Outcome.PASSED, "A", Outcome.PASSED), ok("B", Outcome.FAILED, "A", Outcome.FAILED), ok("B", Outcome.PASSED, "A", Outcome.PASSED)));
    assertEquals(List.of("A", "B"), v.flaky);
  }
}
