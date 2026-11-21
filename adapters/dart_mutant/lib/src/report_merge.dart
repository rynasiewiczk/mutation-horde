import 'file_queue.dart';

/// One target file's result: its report, or a [failure] reason when no
/// report exists for it (worker failure, red baseline, abort).
class FileOutcome {
  FileOutcome({
    required this.shardRoot,
    required this.file,
    this.report,
    this.failure,
  });

  /// Root the report's keys are relative to; empty when the file never ran.
  final String shardRoot;

  /// Real-root-relative `/` path.
  final String file;
  final Map<String, dynamic>? report;
  final String? failure;
}

/// One [FileOutcome] per target file of [result], so no file can go missing
/// from the merged report. [shardRoots] is indexed like the queue's workers.
List<FileOutcome> outcomesOf(QueueResult result, List<String> shardRoots) {
  final notRunReason = result.redBaselines.isNotEmpty
      ? 'not run: red baseline in shard ${result.redBaselines.join(', ')}'
      : result.aborted
      ? 'not run: run aborted'
      : 'not run: no healthy shard left';
  return [
    for (final MapEntry(key: file, value: k) in result.done.entries)
      FileOutcome(
        shardRoot: shardRoots[k],
        file: file,
        report: result.reports[file],
        failure: result.reports[file] == null
            ? 'shard $k returned no report'
            : null,
      ),
    for (final MapEntry(key: file, value: why) in result.failed.entries)
      FileOutcome(shardRoot: '', file: file, failure: why),
    for (final file in result.notRun)
      FileOutcome(shardRoot: '', file: file, failure: notRunReason),
  ];
}

class ReportMergeException implements Exception {
  ReportMergeException(this.message);
  final String message;
  @override
  String toString() => 'ReportMergeException: $message';
}

/// Report head used when no shard produced a report, so the merged report
/// stays valid against the Stryker schema.
const defaultReportHead = <String, Object>{
  'schemaVersion': '1',
  'thresholds': {'high': 80, 'low': 60},
};

/// [report]'s files rebased and checked against [first] and the [merged]
/// files so far; throws [ReportMergeException] on any conflict, committing
/// nothing.
Map<String, Object?> _stage(
  FileOutcome outcome,
  Map<String, dynamic> report,
  Map<String, dynamic>? first,
  Map<String, Object?> merged,
) {
  if (first != null) {
    for (final key in ['schemaVersion', 'thresholds']) {
      if (!_equal(first[key], report[key])) {
        throw ReportMergeException(
          '${outcome.file} has $key ${report[key]}, expected ${first[key]}',
        );
      }
    }
  }
  final staged = <String, Object?>{};
  for (final MapEntry(:key, :value)
      in (report['files'] as Map<String, dynamic>).entries) {
    final path = rebase(key, outcome.shardRoot);
    if (merged.containsKey(path) || staged.containsKey(path)) {
      throw ReportMergeException('$path is reported twice');
    }
    final file = Map<String, dynamic>.of(value as Map<String, dynamic>);
    file['mutants'] = [
      for (final m in file['mutants'] as List)
        {
          ...(m as Map<String, dynamic>),
          if (m['id'] is String)
            'id': rebaseId(m['id'] as String, outcome.shardRoot),
        },
    ];
    staged[path] = file;
  }
  return staged;
}

/// Merges disjoint per-file reports into one report keyed by real-root-relative
/// paths. Metrics are recomputed from the merged mutants, never summed.
/// Files without a report go to `failedFiles` (path -> reason),
/// not into `files`, whose entries must stay schema FileResults; `metrics`
/// then marks the score as partial, so a crash is never mistaken for a file
/// with no mutants. A file whose report conflicts (schemaVersion/thresholds,
/// a path reported twice, a key outside its shard) is failed the same way,
/// never thrown, so one bad file cannot discard the whole run. Each mutant
/// that was Killed keeps the `killedBy` test ids (`<suite>: <name>`) the shim
/// recorded; `coveredBy` is never emitted, since the selected test files all
/// run against every mutant and may not cover it. The report-level `testFiles`
/// map (suite -> `{tests: [{id, name}]}`) resolves every `killedBy` id and is
/// absent when none exists; it also lists every id in [testIds], and a run
/// whose [testsComplete] is false is marked `testFilesIncomplete`. [tests] is
/// accepted for callers but no longer produces links. A file report marked `coverageUnavailable` (its shard's
/// baseline left no usable lcov, so every mutant was tested) marks the merged
/// report the same way.
Map<String, dynamic> mergeReports(
  List<FileOutcome> outcomes, {
  Map<String, Object> head = defaultReportHead,
  List<String> tests = const [],
  Iterable<String> testIds = const [],
  bool testsComplete = true,
}) {
  Map<String, dynamic>? first;
  final files = <String, Object?>{};
  final failed = <String, String>{};
  var coverageUnavailable = false;
  for (final outcome in outcomes) {
    final report = outcome.report;
    if (report == null) {
      failed[outcome.file] = outcome.failure ?? 'no report';
      continue;
    }
    coverageUnavailable |= report['coverageUnavailable'] == true;
    // A conflict fails this file only: every other file's results survive.
    try {
      final staged = _stage(outcome, report, first, files);
      first ??= report;
      files.addAll(staged);
    } on ReportMergeException catch (e) {
      failed[outcome.file] = 'merge: ${e.message}';
    }
  }
  final testFiles = _testFilesOf(files, testIds);
  return {
    ...head,
    ...?first,
    if (coverageUnavailable) 'coverageUnavailable': true,
    'files': files,
    if (testFiles.isNotEmpty) 'testFiles': testFiles,
    if (!testsComplete) 'testFilesIncomplete': true,
    'metrics': {
      ...metricsOf(files),
      'failedFiles': failed.length,
      'partial': failed.isNotEmpty,
    },
    'failedFiles': failed,
  };
}

/// The `testFiles` map resolving every `killedBy` id in [files] and every id
/// in [testIds] (the tests the run selected): each id (`<suite>: <name>`)
/// listed once under its suite.
Map<String, Object?> _testFilesOf(
  Map<String, Object?> files,
  Iterable<String> testIds,
) {
  final byId = <String, ({String suite, String name})>{};
  void add(String id) {
    final at = id.indexOf(': ');
    byId[id] = at < 0
        ? (suite: id, name: id)
        : (suite: id.substring(0, at), name: id.substring(at + 2));
  }

  testIds.forEach(add);
  for (final file in files.values) {
    for (final m in (file as Map)['mutants'] as List) {
      for (final id in (m as Map)['killedBy'] as List? ?? const []) {
        add(id as String);
      }
    }
  }
  final suites = <String, List<Object?>>{};
  for (final MapEntry(:key, :value) in byId.entries) {
    (suites[value.suite] ??= []).add({'id': key, 'name': value.name});
  }
  return {
    for (final MapEntry(:key, :value) in suites.entries) key: {'tests': value},
  };
}

/// [key] as a `/` path relative to [shardRoot]. A relative key is taken
/// as already root-relative; an absolute key outside [shardRoot] throws, so
/// a root mismatch never leaks a shard path into the merged report.
String rebase(String key, String shardRoot) {
  final path = key.replaceAll(r'\', '/');
  final root = shardRoot.replaceAll(r'\', '/');
  final prefix = root.endsWith('/') ? root : '$root/';
  if (path.toLowerCase().startsWith(prefix.toLowerCase())) {
    return path.substring(prefix.length);
  }
  if (_isAbsolute(path)) {
    throw ReportMergeException('$key is not under $shardRoot');
  }
  return path;
}

/// [id] (`<file>:<rest>`) with its file part rebased like [rebase], so one
/// mutant has one id whichever shard tested it.
String rebaseId(String id, String shardRoot) {
  final from = RegExp(r'^[A-Za-z]:').hasMatch(id) ? 2 : 0;
  final colon = id.indexOf(':', from);
  if (colon < 0) return id;
  return '${rebase(id.substring(0, colon), shardRoot)}${id.substring(colon)}';
}

bool _isAbsolute(String path) =>
    path.startsWith('/') || RegExp(r'^[A-Za-z]:/').hasMatch(path);

/// Status counts and the mutation score over [files]. Score =
/// (killed + timeout) / (killed + survived + timeout), Survived including
/// NoCoverage, as in HISTORY.md.
Map<String, Object?> metricsOf(Map<String, Object?> files) {
  final counts = <String, int>{};
  for (final file in files.values) {
    for (final m in (file as Map)['mutants'] as List) {
      counts.update(
        (m as Map)['status'] as String,
        (n) => n + 1,
        ifAbsent: () => 1,
      );
    }
  }
  int n(String s) => counts[s] ?? 0;
  final killed = n('Killed'),
      survived = n('Survived') + n('NoCoverage'),
      timeout = n('Timeout');
  final scored = killed + survived + timeout;
  return {
    'killed': killed,
    'survived': survived,
    'timeout': timeout,
    'compileErrors': n('CompileError'),
    'runtimeErrors': n('RuntimeError'),
    // Counted in totalMutants, never in the score.
    'ignored': n('Ignored'),
    'totalMutants': counts.values.fold<int>(0, (a, b) => a + b),
    // Null, not NaN: jsonEncode rejects NaN, and no score exists here.
    'mutationScore': scored == 0 ? null : (killed + timeout) * 100 / scored,
  };
}

bool _equal(Object? a, Object? b) {
  if (a is Map && b is Map) {
    return a.length == b.length &&
        a.keys.every((k) => b.containsKey(k) && _equal(a[k], b[k]));
  }
  return a == b;
}
