// Parses the HISTORY.md rows the adapter appends (lib/src/history_row.dart).
// Test support: history_row_test.dart reads written rows back through it.

/// One folder run, as recorded in HISTORY.md.
class HistoryRow {
  const HistoryRow({
    required this.date,
    required this.folder,
    required this.nested,
    required this.commit,
    required this.dirty,
    required this.tests,
    required this.mutants,
    required this.killed,
    required this.survived,
    required this.timeout,
    required this.errors,
    this.ignored = 0,
    required this.score,
    required this.extraArgs,
    required this.outcome,
    this.shards,
    this.wallSeconds,
    this.timeoutSeconds,
    this.sampleSize,
    this.auditCell = false,
  });

  final DateTime date;
  final String folder;
  final bool nested;
  final String commit;

  /// The folder had uncommitted changes at run time.
  final bool dirty;
  final int tests;
  final int mutants;
  final int killed;
  final int survived;
  final int timeout;
  final int errors;

  /// Mutants an ignore rule or marker skipped; counted in [mutants], never
  /// in [score]. 0 on rows written before the column existed.
  final int ignored;

  /// Percent, or null when nothing was scored.
  final int? score;

  /// The args after `--`, or null when there were none.
  final String? extraArgs;
  final String outcome;

  /// Shard count and wall time; null on rows written before they existed.
  final int? shards;
  final int? wallSeconds;

  /// Per-mutant timeout and `--sample` size the run used; null when unset or
  /// on rows written before the columns existed.
  final int? timeoutSeconds;
  final int? sampleSize;

  /// The Audit cell says `yes`; false on rows written before the column.
  final bool auditCell;

  bool get sampled =>
      sampleSize != null || (extraArgs?.contains('--sample') ?? false);
  bool get failed => outcome != 'ok';

  /// An audit run (ignores tested, not skipped); its counts are not the
  /// folder's real result. The adapter marks it in the Audit column; older
  /// rows carry an `[audit]` prefix in Extra args instead.
  bool get audit => auditCell || (extraArgs?.startsWith('[audit]') ?? false);

  /// A diff run (only changed lines mutated); its counts cover those lines
  /// alone, so it is never a folder's result. The adapter marks it in Extra args.
  bool get diff => extraArgs?.contains('[diff]') ?? false;
}

final _dateRe = RegExp(r'^(\d{4})-(\d\d)-(\d\d) (\d\d):(\d\d)$');

const _base = [
  'Date (UTC)',
  'Folder',
  'Nested',
  'Commit',
  'Tests',
  'Mutants',
  'Killed',
  'Survived',
  'Timeout',
  'Errors',
  'Score',
  'Extra args',
  'Outcome',
];

/// Row layouts by width for rows whose width differs from the header above
/// them: a file keeps the rows written before a column was added.
final _legacy = <int, List<String>>{
  13: _base,
  15: [..._base, 'Shards', 'Wall (s)'],
  16: [
    ..._base.sublist(0, 9),
    'Ignored',
    ..._base.sublist(9),
    'Shards',
    'Wall (s)',
  ],
  18: [
    ..._base.sublist(0, 9),
    'Ignored',
    ..._base.sublist(9),
    'Shards',
    'Wall (s)',
    'Timeout (s)',
    'Sample',
  ],
  19: _current,
  20: [..._current, 'Audit'],
};

final _current = [
  ..._base.sublist(0, 9),
  'Ignored',
  ..._base.sublist(9),
  'Shards',
  'Wall (s)',
  'Timeout (s)',
  'Sample',
  'NoCoverage',
];

/// Every well-formed data row in [markdown]; anything else is skipped. A row
/// is read by the names of the header row above it when the widths agree,
/// otherwise by the known layout of its width.
List<HistoryRow> parseHistory(String markdown) {
  List<String>? header;
  final rows = <HistoryRow>[];
  for (final raw in markdown.split('\n')) {
    final cells = _cells(raw.trim());
    if (cells == null) continue;
    if (cells.first == 'Date (UTC)') {
      header = cells;
      continue;
    }
    final names = header != null && header.length == cells.length
        ? header
        : _legacy[cells.length];
    if (names == null) continue;
    final row = _parseRow({
      for (var i = 0; i < cells.length; i++) names[i]: cells[i],
    });
    if (row != null) rows.add(row);
  }
  return rows;
}

/// The newest row per folder; on equal dates the later line wins.
Map<String, HistoryRow> latestPerFolder(Iterable<HistoryRow> rows) {
  final latest = <String, HistoryRow>{};
  for (final row in rows) {
    if (row.audit || row.diff) continue;
    final seen = latest[row.folder];
    if (seen == null || !row.date.isBefore(seen.date)) latest[row.folder] = row;
  }
  return latest;
}

List<String>? _cells(String line) {
  if (!line.startsWith('|') || !line.endsWith('|')) return null;
  return line
      .substring(1, line.length - 1)
      .split('|')
      .map((c) => c.trim())
      .toList();
}

HistoryRow? _parseRow(Map<String, String> c) {
  final date = _dateRe.firstMatch(c['Date (UTC)'] ?? '');
  const counts = [
    'Tests',
    'Mutants',
    'Killed',
    'Survived',
    'Timeout',
    'Errors',
  ];
  final ints = {for (final k in counts) k: int.tryParse(c[k] ?? '')};
  if (date == null || ints.values.contains(null)) return null;
  final commit = c['Commit'] ?? '';
  final score = c['Score'] ?? '';
  final extra = c['Extra args'] ?? '-';
  return HistoryRow(
    date: DateTime.utc(
      int.parse(date[1]!),
      int.parse(date[2]!),
      int.parse(date[3]!),
      int.parse(date[4]!),
      int.parse(date[5]!),
    ),
    folder: (c['Folder'] ?? '').replaceAll('`', ''),
    nested: c['Nested'] == 'yes',
    commit: commit.replaceFirst('+dirty', ''),
    dirty: commit.endsWith('+dirty'),
    tests: ints['Tests']!,
    mutants: ints['Mutants']!,
    killed: ints['Killed']!,
    survived: ints['Survived']!,
    timeout: ints['Timeout']!,
    errors: ints['Errors']!,
    ignored: int.tryParse(c['Ignored'] ?? '') ?? 0,
    score: score.endsWith('%')
        ? int.tryParse(score.substring(0, score.length - 1))
        : null,
    extraArgs: extra == '-' ? null : extra,
    outcome: c['Outcome'] ?? '',
    shards: int.tryParse(c['Shards'] ?? ''),
    wallSeconds: int.tryParse(c['Wall (s)'] ?? ''),
    timeoutSeconds: int.tryParse(c['Timeout (s)'] ?? ''),
    sampleSize: int.tryParse(c['Sample'] ?? ''),
    auditCell: c['Audit'] == 'yes',
  );
}
