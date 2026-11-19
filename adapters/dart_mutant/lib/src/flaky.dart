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

/// One baseline run: its exit code and, when a report was requested and
/// could be read, the per-test outcomes. [outcomes] is null when no report
/// was requested or the report was missing or unreadable.
class BaselineRun {
  const BaselineRun({required this.exitCode, this.outcomes});

  final int exitCode;
  final Map<String, TestOutcome>? outcomes;
}

/// What a shard's baseline runs add up to.
class BaselineVerdict {
  const BaselineVerdict({
    required this.green,
    this.flaky = const [],
    this.warnings = const [],
    this.failures = const [],
  });

  /// False when the baseline is red: a test failed in every run, or a run
  /// failed without a report that names a failing test.
  final bool green;

  /// Sorted names of tests whose outcome differs between runs.
  final List<String> flaky;

  /// Problems that leave the verdict alone, such as an unreadable report.
  final List<String> warnings;

  /// Sorted names of tests that failed in every run; non-empty when red for
  /// that reason.
  final List<String> failures;
}

/// Combines a shard's baseline [runs]. A run that exits non-zero does not
/// make the baseline red on its own: a test that fails in one run and passes
/// in another is flaky. The baseline is red only when a test fails in every
/// run, or a run failed with no report naming a failing test (a crash).
/// With [reported] false no reports were requested, so exit codes decide.
/// Pure.
BaselineVerdict combineBaselines(
  List<BaselineRun> runs, {
  required bool reported,
}) {
  if (!reported || runs.length < 2) {
    return BaselineVerdict(green: runs.every((r) => r.exitCode == 0));
  }
  bool noFailureNamed(BaselineRun r) =>
      r.exitCode != 0 &&
      (r.outcomes == null || !r.outcomes!.containsValue(TestOutcome.failed));
  if (runs.any(noFailureNamed)) return const BaselineVerdict(green: false);
  final unreadable = [
    for (var i = 0; i < runs.length; i++)
      if (runs[i].outcomes == null) i + 1,
  ];
  if (unreadable.isNotEmpty) {
    return BaselineVerdict(
      green: true,
      warnings: [
        'baseline run ${unreadable.join(', ')} wrote no readable test report; '
            'flaky test detection is off',
      ],
    );
  }
  final first = runs.first.outcomes!;
  final flaky = <String>{};
  Set<String>? failures;
  for (final r in runs.skip(1)) {
    final report = detectFlaky(first, r.outcomes!);
    flaky.addAll(report.flaky);
    failures = failures == null
        ? report.baselineFailures
        : failures.intersection(report.baselineFailures);
  }
  if (failures!.isNotEmpty) {
    return BaselineVerdict(green: false, failures: failures.toList()..sort());
  }
  return BaselineVerdict(green: true, flaky: flaky.toList()..sort());
}
