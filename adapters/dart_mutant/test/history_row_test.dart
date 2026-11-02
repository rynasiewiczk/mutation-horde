import 'package:test/test.dart';

import '../lib/src/history_row.dart';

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
        'Survived | Timeout | Errors | Score | Extra args | Outcome | '
        'Shards | Wall (s) |',
      ),
    );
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
      ]),
      extra: '',
      outcome: 'ok',
      shards: 4,
      wall: const Duration(seconds: 312, milliseconds: 600),
    );
    expect(
      row,
      '| 2026-10-31 09:05 | `lib/navigation` | no | abc1234+dirty | 2 | 6 | 2 | 2 | 1 | 1 | 60% | - | ok | 4 | 312 |',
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
      contains('| 0 | 0 | 0 | 0 | 0 | - | --sample 1 | ok | 1 | 0 |'),
    );
  });

  group('runOutcome', () {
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
}
