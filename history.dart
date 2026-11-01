// Parses the rows tool/mutation/run.sh appends to HISTORY.md.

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
    required this.score,
    required this.extraArgs,
    required this.outcome,
    this.shards,
    this.wallSeconds,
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

  /// Percent, or null when nothing was scored.
  final int? score;

  /// The args after `--`, or null when there were none.
  final String? extraArgs;
  final String outcome;

  /// Shard count and wall time; null on rows written before they existed.
  final int? shards;
  final int? wallSeconds;

  bool get sampled => extraArgs?.contains('--sample') ?? false;
  bool get failed => outcome != 'ok';
}

final _dateRe = RegExp(r'^(\d{4})-(\d\d)-(\d\d) (\d\d):(\d\d)$');

/// Every well-formed data row in [markdown]; anything else is skipped.
List<HistoryRow> parseHistory(String markdown) => [
  for (final line in markdown.split('\n')) ?_parseRow(line.trim()),
];

/// The newest row per folder; on equal dates the later line wins.
Map<String, HistoryRow> latestPerFolder(Iterable<HistoryRow> rows) {
  final latest = <String, HistoryRow>{};
  for (final row in rows) {
    final seen = latest[row.folder];
    if (seen == null || !row.date.isBefore(seen.date)) latest[row.folder] = row;
  }
  return latest;
}

HistoryRow? _parseRow(String line) {
  if (!line.startsWith('|') || !line.endsWith('|')) return null;
  final cells = line
      .substring(1, line.length - 1)
      .split('|')
      .map((c) => c.trim())
      .toList();
  if (cells.length != 13 && cells.length != 15) return null;
  final date = _dateRe.firstMatch(cells[0]);
  final ints = [for (final c in cells.sublist(4, 10)) int.tryParse(c)];
  if (date == null || ints.contains(null)) return null;
  final folder = cells[1].replaceAll('`', '');
  final commit = cells[3];
  final score = cells[10];
  return HistoryRow(
    date: DateTime.utc(
      int.parse(date[1]!),
      int.parse(date[2]!),
      int.parse(date[3]!),
      int.parse(date[4]!),
      int.parse(date[5]!),
    ),
    folder: folder,
    nested: cells[2] == 'yes',
    commit: commit.replaceFirst('+dirty', ''),
    dirty: commit.endsWith('+dirty'),
    tests: ints[0]!,
    mutants: ints[1]!,
    killed: ints[2]!,
    survived: ints[3]!,
    timeout: ints[4]!,
    errors: ints[5]!,
    score: score.endsWith('%')
        ? int.tryParse(score.substring(0, score.length - 1))
        : null,
    extraArgs: cells[11] == '-' ? null : cells[11],
    outcome: cells[12],
    shards: cells.length == 15 ? int.tryParse(cells[13]) : null,
    wallSeconds: cells.length == 15 ? int.tryParse(cells[14]) : null,
  );
}
