package pl.rynasiewicz.mutationtesting.pit;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import pl.rynasiewicz.mutationtesting.pit.JUnitXml.Outcome;

/**
 * Compares Unmutated test runs with the policy of dart_mutant's `combineBaselines`: a test whose outcome
 * differs between runs, or that ran in only one, is flaky; a test that failed in every usable run makes
 * the baseline red; a crashed run is dropped with a warning.
 */
final class FlakyBaseline {
  private FlakyBaseline() {}

  /** One run: the test task's exit code and the outcomes it wrote, null when it wrote none. */
  static final class Run {
    final int exitCode;
    final Map<String, Outcome> outcomes;

    Run(int exitCode, Map<String, Outcome> outcomes) {
      this.exitCode = exitCode;
      this.outcomes = outcomes;
    }

    /** Exited non-zero without naming a failing test: its outcomes do not describe the tests. */
    boolean crashed() {
      return exitCode != 0 && (outcomes == null || !outcomes.containsValue(Outcome.FAILED));
    }
  }

  static final class Verdict {
    final boolean green;
    final List<String> flaky;
    final List<String> warnings;
    final List<String> failures;
    final boolean allCrashed;

    Verdict(boolean green, List<String> flaky, List<String> warnings, List<String> failures, boolean allCrashed) {
      this.green = green;
      this.flaky = flaky;
      this.warnings = warnings;
      this.failures = failures;
      this.allCrashed = allCrashed;
    }
  }

  static Verdict combine(List<Run> runs) {
    List<String> warnings = new ArrayList<>();
    List<Run> usable = new ArrayList<>();
    for (int i = 0; i < runs.size(); i++) {
      Run r = runs.get(i);
      if (r.crashed()) {
        warnings.add("Unmutated test run " + (i + 1) + " crashed (exit code " + r.exitCode
            + ", no failing test named); dropped from the flaky comparison");
      } else {
        usable.add(r);
      }
    }
    if (usable.isEmpty()) return new Verdict(false, List.of(), warnings, List.of(), true);
    if (usable.size() == 1) {
      Run only = usable.get(0);
      return only.exitCode != 0
          ? new Verdict(false, List.of(), warnings, failed(only), false)
          : new Verdict(true, List.of(), warnings, List.of(), false);
    }
    boolean unreadable = false;
    for (int i = 0; i < runs.size(); i++) {
      if (!runs.get(i).crashed() && runs.get(i).outcomes == null) {
        warnings.add("Unmutated test run " + (i + 1) + " wrote no readable test report; flaky test detection is off");
        unreadable = true;
      }
    }
    if (unreadable) return new Verdict(true, List.of(), warnings, List.of(), false);
    Map<String, Outcome> first = usable.get(0).outcomes;
    Set<String> flaky = new TreeSet<>();
    Set<String> failures = null;
    for (Run run : usable.subList(1, usable.size())) {
      Set<String> failed = new HashSet<>();
      Set<String> names = new HashSet<>(first.keySet());
      names.addAll(run.outcomes.keySet());
      for (String name : names) {
        Outcome a = first.getOrDefault(name, Outcome.NOT_RUN);
        Outcome b = run.outcomes.getOrDefault(name, Outcome.NOT_RUN);
        if (a != b) flaky.add(name);
        else if (a == Outcome.FAILED) failed.add(name);
      }
      if (failures == null) failures = failed;
      else failures.retainAll(failed);
    }
    if (!failures.isEmpty()) return new Verdict(false, List.of(), warnings, new ArrayList<>(new TreeSet<>(failures)), false);
    return new Verdict(true, new ArrayList<>(flaky), warnings, List.of(), false);
  }

  private static List<String> failed(Run run) {
    Set<String> names = new TreeSet<>();
    run.outcomes.forEach((k, v) -> {
      if (v == Outcome.FAILED) names.add(k);
    });
    return new ArrayList<>(names);
  }
}
