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
        'Survived | Timeout | Errors | Score | Extra args | Outcome |',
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
    );
    expect(
      row,
      '| 2026-10-31 09:05 | `lib/navigation` | no | abc1234+dirty | 2 | 6 | 2 | 2 | 1 | 1 | 60% | - | ok |',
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
    );
    expect(row, contains('| 0 | 0 | 0 | 0 | 0 | - | --sample 1 | ok |'));
  });
}
