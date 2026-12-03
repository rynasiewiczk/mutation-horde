import 'package:test/test.dart';

import '../../../../history.dart';
import '../../lib/src/history_row.dart';

Map<String, Object?> _report(List<String> statuses) => {
  'files': {
    'lib/a.dart': {
      'mutants': [
        for (final s in statuses) {'status': s},
      ],
    },
  },
};

void main() {
  test('the header has the columns history.dart reads', () {
    expect(
      historyHeader,
      contains(
        '| Date (UTC) | Folder | Nested | Commit | Tests | Mutants | Killed | '
        'Survived | Timeout | Ignored | Errors | Score | Extra args | Outcome | '
        'Shards | Wall (s) |',
      ),
    );
  });

  test('the header prose says Ignored is excluded from the score', () {
    expect(
      historyHeader,
      contains('Ignored counts in Mutants but not in the score'),
    );
  });

  test('an ignored mutant leaves the score unchanged', () {
    String score(List<String> statuses) => historyRow(
      at: DateTime.utc(2026),
      folder: 'lib',
      nested: false,
      commit: 'c',
      tests: 1,
      report: _report(statuses),
      extra: '',
      outcome: 'ok',
      shards: 1,
      wall: Duration.zero,
    ).split(' | ')[11];
    expect(score(['Killed', 'Survived', 'Ignored']), '50%');
    expect(score(['Killed', 'Survived']), '50%');
  });

  group('migrateHistory', () {
    const old = '''\n# Mutation testing history\n\nAppended by `tool/mutation/run.sh`, one row per folder run. Score = (killed + timeout) /\n(killed + survived + timeout). Commit gets `+dirty` when the folder had uncommitted changes.\n\n| Date (UTC) | Folder | Nested | Commit | Tests | Mutants | Killed | Survived | Timeout | Errors | Score | Extra args | Outcome |\n|---|---|---|---|---|---|---|---|---|---|---|---|---|\n| 2026-10-26 21:05 | `lib/account` | yes | bdad2f5 | 4 | 50 | 40 | 10 | 0 | 0 | 80% | - | ok |\n''';

    test('replaces the header row and prose in place, keeping rows', () {
      final out = migrateHistory(old);
      expect(out, contains(historyHeaderRow));
      expect(out, contains('Ignored counts in Mutants but not in the score'));
      expect(
        out,
        contains(
          '| 2026-10-26 21:05 | `lib/account` | yes | bdad2f5 | 4 | 50 | 40 | 10 | 0 | 0 | 80% | - | ok |',
        ),
      );
      expect(
        out.split('\n').where((l) => l.startsWith('| Date (UTC)')),
        hasLength(1),
      );
    });

    test('is idempotent', () {
      final once = migrateHistory(old);
      expect(migrateHistory(once), once);
      expect(migrateHistory(historyHeader), historyHeader);
    });
  });

  test('an audit run marks the Audit cell, not Extra args', () {
    List<String> cells({required bool audit, String args = ''}) => historyRow(
      at: DateTime.utc(2026),
      folder: 'lib',
      nested: false,
      commit: 'c',
      tests: 1,
      report: _report(['Killed']),
      extra: args,
      outcome: 'ok',
      shards: 1,
      wall: Duration.zero,
      audit: audit,
    ).split('|').map((c) => c.trim()).toList();
    final names = historyHeaderRow.split('\n').first.split('|').map((c) => c.trim()).toList();
    final audit = names.indexOf('Audit'), extra = names.indexOf('Extra args');
    expect(audit, greaterThan(0));
    expect(cells(audit: true)[audit], auditCell);
    expect(cells(audit: true)[extra], '-');
    expect(cells(audit: true, args: '--sample 5')[extra], '--sample 5');
    expect(cells(audit: false)[audit], '');
  });

  test('a diff run is marked in Extra args and latestPerFolder skips it', () {
    String extra({bool diff = false, bool audit = false, String args = ''}) =>
        historyRow(
          at: DateTime.utc(2026, 10, 31, 9, 5),
          folder: 'lib',
          nested: false,
          commit: 'c',
          tests: 1,
          report: _report(['Killed']),
          extra: args,
          outcome: 'ok',
          shards: 1,
          wall: Duration.zero,
          audit: audit,
          diff: diff,
        ).split(' | ')[12];
    expect(extra(diff: true), diffMark);
    expect(extra(diff: true, args: '--sample 5'), '$diffMark --sample 5');
    expect(extra(diff: true, audit: true), diffMark);
    expect(extra(), '-');

    String row(DateTime at, {required bool diff}) => historyRow(
      at: at,
      folder: 'lib',
      nested: false,
      commit: 'c',
      tests: 1,
      report: _report(['Killed']),
      extra: '',
      outcome: 'ok',
      shards: 1,
      wall: Duration.zero,
      diff: diff,
    );
    final rows = parseHistory(
      '$historyHeader${row(DateTime.utc(2026, 10, 31, 9, 5), diff: false)}\n'
      '${row(DateTime.utc(2026, 11, 1, 9, 5), diff: true)}\n',
    );
    expect(rows.last.diff, isTrue);
    expect(latestPerFolder(rows)['lib']!.diff, isFalse);
  });

  test('a row counts statuses and scores (killed + timeout) / scored', () {
    final row = historyRow(
      at: DateTime.utc(2026, 10, 31, 9, 5),
      folder: 'lib/navigation',
      nested: false,
      commit: 'abc1234+dirty',
      tests: 2,
      report: _report([
        'Killed',
        'Killed',
        'Survived',
        'Timeout',
        'CompileError',
        'NoCoverage',
        'Ignored',
      ]),
      extra: '',
      outcome: 'ok',
      shards: 4,
      wall: const Duration(seconds: 312, milliseconds: 600),
      timeoutSeconds: 160,
      sampleSize: 20,
    );
    expect(
      row,
      '| 2026-10-31 09:05 | `lib/navigation` | no | abc1234+dirty | 2 | 7 | 2 | 1 | 1 | 1 | 1 | 60% | - | ok | 4 | 312 | 160 | 20 | 1 |  |',
    );
  });

  test('no scored mutant gives a dash score', () {
    final row = historyRow(
      at: DateTime.utc(2026),
      folder: 'lib',
      nested: true,
      commit: 'c',
      tests: 0,
      report: _report([]),
      extra: '--sample 1',
      outcome: 'ok',
      shards: 1,
      wall: Duration.zero,
    );
    expect(
      row,
      contains('| 0 | 0 | 0 | 0 | 0 | 0 | - | --sample 1 | ok | 1 | 0 |'),
    );
  });

  group('runOutcome', () {
    test('an unapplied NoCoverage mutant fails the run', () {
      expect(
        runOutcome(failedShards: [], failedFiles: 0, unapplied: 2),
        startsWith('failed:2'),
      );
    });

    test('every shard and file fine is ok', () {
      expect(runOutcome(failedShards: [], failedFiles: 0), 'ok');
    });

    test('one failed shard names it and is never ok', () {
      expect(runOutcome(failedShards: [2], failedFiles: 0), 'failed:shard 2');
    });

    test('several failed shards are listed in order, once each', () {
      expect(
        runOutcome(failedShards: [3, 1, 3], failedFiles: 5),
        'failed:shard 1,3',
      );
    });

    test('failed files without a failed shard count the files', () {
      expect(runOutcome(failedShards: [], failedFiles: 2), 'failed:2 files');
    });
  });

  group('run identity columns', () {
    String row({int? timeout, int? sample}) => historyRow(
      at: DateTime.utc(2026),
      folder: 'lib',
      nested: false,
      commit: 'c',
      tests: 1,
      report: _report(['Killed']),
      extra: '',
      outcome: 'ok',
      shards: 1,
      wall: Duration.zero,
      timeoutSeconds: timeout,
      sampleSize: sample,
    );

    test('timeout and sample are written, or - when unset', () {
      expect(row(timeout: 160, sample: 20), endsWith('| 160 | 20 | 0 |  |'));
      expect(row(), endsWith('| - | - | 0 |  |'));
    });

    test('the header and prose name both columns', () {
      expect(
        historyHeaderRow,
        contains('| Wall (s) | Timeout (s) | Sample | NoCoverage |'),
      );
      expect(historyHeader, contains('Timeout (s)'));
      expect(historyHeader, contains('Sample'));
    });

    test('an old header is migrated and old rows stay unknown', () {
      const old = '''\n# Mutation testing history\n\nScore = (killed + timeout) / (killed + survived + timeout).\n\n| Date (UTC) | Folder | Nested | Commit | Tests | Mutants | Killed | Survived | Timeout | Ignored | Errors | Score | Extra args | Outcome | Shards | Wall (s) |\n|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|\n| 2026-11-01 08:02 | `lib/a` | yes | abc | 3 | 4 | 3 | 1 | 0 | 0 | 0 | 75% | - | ok | 2 | 30 |\n''';
      final migrated = migrateHistory(old);
      expect(migrated, contains(historyHeaderRow));
      final appended =
          '$migrated${row(timeout: 160, sample: 20).replaceFirst('`lib`', '`lib/b`')}\n';
      final rows = parseHistory(appended);
      expect(rows, hasLength(2));
      expect(rows[0].timeoutSeconds, isNull);
      expect(rows[0].sampleSize, isNull);
      expect(rows[0].wallSeconds, 30);
      expect(rows[1].timeoutSeconds, 160);
      expect(rows[1].sampleSize, 20);
    });

    test('a 16-cell row under no header still parses', () {
      final rows = parseHistory(
        '| 2026-11-01 08:02 | `lib/a` | yes | abc | 3 | 4 | 3 | 1 | 0 | 0 | 0 | 75% | - | ok | 2 | 30 |',
      );
      expect(rows.single.timeoutSeconds, isNull);
    });
  });

  group('NoCoverage', () {
    String row(List<String> statuses, {bool unavailable = false}) => historyRow(
      at: DateTime.utc(2026),
      folder: 'lib',
      nested: false,
      commit: 'c',
      tests: 1,
      report: {..._report(statuses), 'coverageUnavailable': unavailable},
      extra: '',
      outcome: 'ok',
      shards: 1,
      wall: Duration.zero,
    );

    test('has its own column and the score still counts it', () {
      expect(historyHeader, contains('| Sample | NoCoverage |'));
      final cells = row(['Killed', 'Survived', 'NoCoverage']).split(' | ');
      expect(cells[7], '1'); // Survived excludes NoCoverage
      expect(cells[11], '33%');
      expect(cells[cells.length - 2], '1');
    });

    test('records unavailable coverage in Extra args', () {
      expect(
        row(['Killed'], unavailable: true),
        contains('[coverage unavailable]'),
      );
      expect(row(['Killed']), isNot(contains('coverage unavailable')));
    });
  });
}
