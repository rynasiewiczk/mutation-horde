import 'dart:convert';
import 'dart:io';

import 'event_merge.dart' show flakyTestsEvent;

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

  /// Exited non-zero with no failing test named: the run died, so neither its
  /// outcomes nor its coverage describe the tests.
  bool get crashed =>
      exitCode != 0 &&
      (outcomes == null || !outcomes!.containsValue(TestOutcome.failed));
}

/// What a shard's baseline runs add up to.
class BaselineVerdict {
  const BaselineVerdict({
    required this.green,
    this.flaky = const [],
    this.warnings = const [],
    this.failures = const [],
    this.allCrashed = false,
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

  /// Every run crashed: red for that reason, with no failing test to name.
  final bool allCrashed;
}

/// Combines a shard's baseline [runs]. A run that exits non-zero with a
/// named failing test does not make the baseline red on its own: a test that
/// fails in one run and passes in another is flaky. A run that exits non-zero
/// with no named failing test crashed ([BaselineRun.crashed]); it is dropped
/// from the comparison with a warning. The baseline is red when every run
/// crashed, when a test fails in every usable run, or when only one usable run
/// remains and it names a failure. With 3 or more usable runs each is compared
/// with the first usable run and the failure sets are intersected, so a test
/// is red only when it failed in all of them. The caller decides by exit code
/// alone when no report was requested. Pure.
BaselineVerdict combineBaselines(List<BaselineRun> runs) {
  final warnings = <String>[
    for (var i = 0; i < runs.length; i++)
      if (runs[i].crashed)
        'Unmutated test run ${i + 1} crashed (exit code ${runs[i].exitCode}, no '
            'failing test named); dropped from the flaky comparison',
  ];
  final usable = <(int, BaselineRun)>[
    for (var i = 0; i < runs.length; i++)
      if (!runs[i].crashed) (i + 1, runs[i]),
  ];
  if (usable.isEmpty) {
    return BaselineVerdict(green: false, warnings: warnings, allCrashed: true);
  }
  if (usable.length == 1) {
    final only = usable.single.$2;
    if (only.exitCode != 0) {
      return BaselineVerdict(
        green: false,
        warnings: warnings,
        failures: _failed(only.outcomes!),
      );
    }
    return BaselineVerdict(green: true, warnings: warnings);
  }
  final unreadable = [
    for (final (n, r) in usable)
      if (r.outcomes == null) n,
  ];
  if (unreadable.isNotEmpty) {
    return BaselineVerdict(
      green: true,
      warnings: [
        ...warnings,
        for (final n in unreadable)
          'Unmutated test run $n wrote no readable test report; '
              'flaky test detection is off',
      ],
    );
  }
  final first = usable.first.$2.outcomes!;
  final flaky = <String>{};
  Set<String>? failures;
  for (final (_, r) in usable.skip(1)) {
    final report = detectFlaky(first, r.outcomes!);
    flaky.addAll(report.flaky);
    failures = failures == null
        ? report.baselineFailures
        : failures.intersection(report.baselineFailures);
  }
  if (failures!.isNotEmpty) {
    return BaselineVerdict(
      green: false,
      warnings: warnings,
      failures: failures.toList()..sort(),
    );
  }
  return BaselineVerdict(
    green: true,
    flaky: flaky.toList()..sort(),
    warnings: warnings,
  );
}

List<String> _failed(Map<String, TestOutcome> outcomes) => [
  for (final e in outcomes.entries)
    if (e.value == TestOutcome.failed) e.key,
]..sort();

/// The flaky tests already reported by any shard of a run. Shards of one run
/// run the same test suite, so the same flaky test shows up in several; the
/// run summary should name and count it once.
class FlakyRegistry {
  final Set<String> _seen = {};

  /// The members of [names] no shard has reported yet, in order; marks them
  /// reported.
  List<String> unseen(Iterable<String> names) => [
    for (final n in names)
      if (_seen.add(n)) n,
  ];
}

/// What a shard reports for its baseline's flaky tests: [names], those no
/// shard of the run has reported yet, and the one `flakyTests` [event] line naming
/// them (null when [names] is empty). Marks them reported in [registry].
({List<String> names, String? event}) newlyFlakyReport(
  FlakyRegistry registry,
  Iterable<String> flaky,
) {
  final names = registry.unseen(flaky);
  return (names: names, event: flakyTestsEvent(names));
}

/// Every test id the baselines of a run's shards saw, so the report lists
/// tests that killed nothing too, not only the ones named by a `killedBy`.
class TestRegistry {
  final Set<String> _ids = {};
  bool _complete = true;

  /// Test ids (`<suite path>: <name>`) one baseline run reported.
  void record(Iterable<String> ids) => _ids.addAll(ids);

  /// A baseline that reported no per-test outcomes: the list is partial.
  void markIncomplete() => _complete = false;

  Set<String> get ids => _ids;

  /// Whether [ids] is every test the run selected: every baseline reported its tests.
  bool get complete => _complete && _ids.isNotEmpty;
}

/// Rewrites a test id (`<suite path>: <name>`) so a suite path under [root]
/// becomes root-relative with `/` separators. Shards run the same suite from
/// different roots; the relative id is the same in each. A path outside
/// [root] is kept as is. Pure.
String relativeTestId(String id, String root) {
  const back = r'\';
  final base = root.replaceAll(back, '/').replaceAll(RegExp(r'/+$'), '');
  final norm = id.replaceAll(back, '/');
  if (base.isEmpty) return id;
  final prefix = '$base/';
  if (norm.length > prefix.length &&
      norm.substring(0, prefix.length).toLowerCase() == prefix.toLowerCase()) {
    return norm.substring(prefix.length);
  }
  return id;
}

/// Env var naming the JSON file (a list of root-relative test ids) of a
/// shard's flaky tests, which the shim reads on dart_mutant's baseline run.
const flakyEnv = 'MUTATION_FLAKY';

/// The exit code dart_mutant's own baseline run should see: [exitCode] unless
/// it is non-zero and [outcomes] names at least one failing test, every one of
/// them in [flaky], in which case 0. A run that failed with no named failing
/// test (a crash) or with any non-flaky failure keeps [exitCode]. Pure.
int baselineExitCode(
  int exitCode,
  Map<String, TestOutcome> outcomes,
  Set<String> flaky,
) {
  if (exitCode == 0) return 0;
  final failed = [
    for (final e in outcomes.entries)
      if (e.value == TestOutcome.failed) e.key,
  ];
  if (failed.isEmpty || !failed.every(flaky.contains)) return exitCode;
  return 0;
}

/// The statusReason of a [status] Killed mutant whose failing tests
/// ([killedBy]) are all in [flaky]: a kill a flaky test may have caused. Null
/// for any other status, for a kill with no named test, and when any killer is
/// not flaky. The status itself never changes. Pure.
String? flakyKillReason(
  String status,
  List<String> killedBy,
  Set<String> flaky,
) {
  if (status != 'Killed' || killedBy.isEmpty) return null;
  if (!killedBy.every(flaky.contains)) return null;
  return 'killed only by flaky test(s): ${killedBy.join(', ')}';
}

/// [path] with `\` separators turned into `/`, nothing else changed. Pure.
String slashPath(String path) => path.replaceAll(r'\', '/');

/// Writes [flaky] as JSON to [file] and returns its absolute `/` path, the
/// form [flakyEnv] carries. Null, with no file written, when [flaky] is empty.
String? writeFlakyList(File file, List<String> flaky) {
  if (flaky.isEmpty) return null;
  file.writeAsStringSync(jsonEncode(flaky));
  return slashPath(file.absolute.path);
}

/// Reads the flaky test ids at [path]; empty when [path] is null, missing or
/// not a JSON list of strings.
Set<String> readFlakySet(String? path) {
  final f = File(path ?? '');
  if (path == null || !f.existsSync()) return const {};
  try {
    return (jsonDecode(f.readAsStringSync()) as List).cast<String>().toSet();
  } on Object {
    return const {};
  }
}
