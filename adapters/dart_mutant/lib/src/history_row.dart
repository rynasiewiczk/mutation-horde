/// The HISTORY.md table header row and its separator; `tool/mutation/history.dart`
/// reads the columns by these names.
const historyHeaderRow =
    '| Date (UTC) | Folder | Nested | Commit | Tests | Mutants | Killed | Survived | Timeout | '
    'Ignored | Errors | Score | Extra args | Outcome | Shards | Wall (s) | Timeout (s) | Sample | NoCoverage | Audit |\n'
    '|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|';

/// The sentence of the preamble that defines Ignored; its presence marks a
/// migrated file.
const _ignoredProse = 'Ignored counts in Mutants but not in the score.';

/// The HISTORY.md preamble and table header.
const historyHeader =
    '''
# Mutation testing history

Appended by the dart_mutant adapter, one row per run. Survived excludes NoCoverage (mutants on lines the selected tests never reach, never run). Score =
(killed + timeout) / (killed + survived + noCoverage + timeout). $_ignoredProse Commit gets `+dirty` when the folder had uncommitted changes.
Timeout (s) is the `--timeout` cap on a mutant's run time (each mutant's own limit is derived from the baseline and
capped by it) and Sample the `--sample` size per file, `-` when unset or unknown (rows written before these columns
existed). Scores of runs with different values are not comparable.

$historyHeaderRow
''';

/// [text] (a HISTORY.md) with its table header row replaced by
/// [historyHeaderRow] and the Ignored sentence added to its preamble. Data
/// rows are kept as written: history.dart reads older widths by position.
String migrateHistory(String text) {
  final lines = text.split('\n');
  final at = lines.indexWhere((l) => l.startsWith('| Date (UTC) |'));
  if (at < 0) return text;
  final header = historyHeaderRow.split('\n');
  final hasSeparator =
      at + 1 < lines.length && lines[at + 1].startsWith('|---');
  lines.replaceRange(at, hasSeparator ? at + 2 : at + 1, header);
  var out = lines.join('\n');
  if (!out.contains(_ignoredProse)) {
    const anchor = '(killed + survived + timeout).';
    out = out.contains(anchor)
        ? out.replaceFirst(anchor, '$anchor $_ignoredProse')
        : out;
  }
  return out;
}

/// The Audit cell of an audit run's row; `history.dart` skips such rows when
/// it picks a folder's latest run. Other runs leave the cell empty. Rows
/// written before the column carry an `[audit]` prefix in Extra args.
const auditCell = 'yes';

/// The Extra args cell's mark on a diff run's row (only the changed lines were
/// mutated); `history.dart` skips such rows like audit rows, because the score
/// covers those lines alone and is never a folder's result.
const diffMark = '[diff]';

/// One HISTORY.md row for a reconciled [report]. Errors are CompileError and
/// RuntimeError. [timeoutSeconds] is the run's `--timeout` cap and [sampleSize] its `--sample` per file.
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
  int? timeoutSeconds,
  int? sampleSize,
  bool audit = false,
  bool diff = false,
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
  final killed = n('Killed'), survived = n('Survived'), timeout = n('Timeout');
  final scored = killed + survived + n('NoCoverage') + timeout;
  final score = scored == 0 ? '-' : '${(killed + timeout) * 100 ~/ scored}%';
  final unavailable = report['coverageUnavailable'] == true
      ? '[coverage unavailable]'
      : null;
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
    n('Ignored'),
    n('CompileError') + n('RuntimeError'),
    score,
    [
      if (diff) diffMark,
      if (extra.isNotEmpty) extra,
      ?unavailable,
    ].join(' ').ifEmpty('-'),
    outcome,
    shards,
    wall.inSeconds,
    timeoutSeconds ?? '-',
    sampleSize ?? '-',
    n('NoCoverage'),
    audit ? auditCell : '',
  ];
  return '| ${cells.join(' | ')} |';
}

/// A run's outcome: any failed shard (red baseline or retired) fails the
/// whole run, so a partial score is never labelled ok.
String runOutcome({
  required List<int> failedShards,
  required int failedFiles,
  int ignoreGuardTripped = 0,
  int unapplied = 0,
}) {
  if (failedShards.isNotEmpty) {
    final ids = failedShards.toSet().toList()..sort();
    return 'failed:shard ${ids.join(',')}';
  }
  if (failedFiles > 0) return 'failed:$failedFiles files';
  if (unapplied > 0) return 'failed:$unapplied unreached mutants not applied';
  return ignoreGuardTripped > 0
      ? 'failed:$ignoreGuardTripped ignored mutants tested'
      : 'ok';
}

extension on String {
  String ifEmpty(String other) => isEmpty ? other : this;
}
