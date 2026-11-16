package pl.rynasiewicz.mutationtesting.pit;

import java.util.Collection;
import java.util.Locale;
import org.pitest.mutationtest.DetectionStatus;

/** PIT's statuses in the report schema's vocabulary (spec.md, PIT status mapping). */
final class Statuses {
  private Statuses() {}

  static String reportStatus(DetectionStatus s) {
    switch (s) {
      case KILLED: return "Killed";
      case SURVIVED: return "Survived";
      case NO_COVERAGE: return "NoCoverage";
      case TIMED_OUT: return "Timeout";
      case NON_VIABLE: return "CompileError";
      case EQUIVALENT: return "Ignored";
      // MEMORY_ERROR and RUN_ERROR; NOT_STARTED and STARTED mean the run did not finish.
      default: return "RuntimeError";
    }
  }

  /** False when any mutant is still NOT_STARTED or STARTED: the run did not finish. */
  static boolean allFinished(Collection<DetectionStatus> statuses) {
    return statuses.stream().noneMatch(s -> s == DetectionStatus.NOT_STARTED
        || s == DetectionStatus.STARTED);
  }

  /**
   * PIT's own score line. PIT counts NON_VIABLE, MEMORY_ERROR, RUN_ERROR and EQUIVALENT as
   * detected; the report-schema score does not, so the two can differ.
   */
  static String pitScoreLine(Collection<DetectionStatus> statuses) {
    long detected = statuses.stream().filter(DetectionStatus::isDetected).count();
    String score = statuses.isEmpty() ? "none"
        : String.format(Locale.ROOT, "%.1f%%", 100.0 * detected / statuses.size());
    return "PIT mutation score: " + score + " (" + detected + " of " + statuses.size()
        + " detected; PIT counts NON_VIABLE, MEMORY_ERROR, RUN_ERROR and EQUIVALENT as detected,"
        + " the report-schema score does not)";
  }
}
