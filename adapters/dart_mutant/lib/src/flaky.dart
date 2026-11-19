/// Outcome of one test in a baseline run.
enum TestOutcome { passed, failed }

/// Result of comparing two baseline runs.
class FlakyReport {
  const FlakyReport({required this.flaky, required this.baselineFailures});

  /// Tests whose outcome differs between the runs, or that ran in only one.
  final Set<String> flaky;

  /// Tests that failed in both runs: a red baseline, not flakiness.
  final Set<String> baselineFailures;

  bool get isFlaky => flaky.isNotEmpty;
}

/// Compares two baseline outcome sets (test id to outcome). Pure.
FlakyReport detectFlaky(
  Map<String, TestOutcome> first,
  Map<String, TestOutcome> second,
) {
  final flaky = <String>{};
  final failures = <String>{};
  for (final id in {...first.keys, ...second.keys}) {
    final a = first[id];
    final b = second[id];
    if (a == null || b == null || a != b) {
      flaky.add(id);
    } else if (a == TestOutcome.failed) {
      failures.add(id);
    }
  }
  return FlakyReport(flaky: flaky, baselineFailures: failures);
}
