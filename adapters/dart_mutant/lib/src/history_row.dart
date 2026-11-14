/// The HISTORY.md preamble and table header; `tool/mutation/history.dart` reads these columns.
const historyHeader = '''
# Mutation testing history

Appended by the dart_mutant adapter, one row per run. Survived includes NoCoverage. Score = (killed + timeout) /
(killed + survived + timeout). Commit gets `+dirty` when the folder had uncommitted changes.

| Date (UTC) | Folder | Nested | Commit | Tests | Mutants | Killed | Survived | Timeout | Errors | Score | Extra args | Outcome | Shards | Wall (s) |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
''';

/// One HISTORY.md row for a reconciled [report]. Errors are CompileError and RuntimeError.
String historyRow({
  required DateTime at,
  required String folder,
  required bool nested,
  required String commit,
  required int tests,
  required Map<String, Object?> report,
  required String extra,
  required String outcome,
  required int shards,
  required Duration wall,
}) {
  final counts = <String, int>{};
  for (final file in (report['files'] as Map).values) {
    for (final m in (file as Map)['mutants'] as List) {
      counts.update(
        (m as Map)['status'] as String,
        (n) => n + 1,
        ifAbsent: () => 1,
      );
    }
  }
  int n(String status) => counts[status] ?? 0;
  final total = counts.values.fold(0, (a, b) => a + b);
  final killed = n('Killed'),
      survived = n('Survived') + n('NoCoverage'),
      timeout = n('Timeout');
  final scored = killed + survived + timeout;
  final score = scored == 0 ? '-' : '${(killed + timeout) * 100 ~/ scored}%';
  String two(int v) => v.toString().padLeft(2, '0');
  final date =
      '${at.year}-${two(at.month)}-${two(at.day)} ${two(at.hour)}:${two(at.minute)}';
  final cells = [
    date,
    '`$folder`',
    nested ? 'yes' : 'no',
    commit,
    tests,
    total,
    killed,
    survived,
    timeout,
    n('CompileError') + n('RuntimeError'),
    score,
    extra.isEmpty ? '-' : extra,
    outcome,
    shards,
    wall.inSeconds,
  ];
  return '| ${cells.join(' | ')} |';
}

/// A run's outcome: any failed shard (red baseline or retired) fails the
/// whole run, so a partial score is never labelled ok.
String runOutcome({
  required List<int> failedShards,
  required int failedFiles,
  int ignoreGuardTripped = 0,
}) {
  if (failedShards.isNotEmpty) {
    final ids = failedShards.toSet().toList()..sort();
    return 'failed:shard ${ids.join(',')}';
  }
  if (failedFiles > 0) return 'failed:$failedFiles files';
  return ignoreGuardTripped > 0
      ? 'failed:$ignoreGuardTripped ignored mutants tested'
      : 'ok';
}
