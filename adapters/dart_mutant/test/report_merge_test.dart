import 'package:test/test.dart';

import '../lib/src/report_merge.dart';

Map<String, dynamic> _mutant(String id, String status) => {
  'id': id,
  'mutatorName': 'm',
  'status': status,
  'location': {
    'start': {'line': 1, 'column': 1},
    'end': {'line': 1, 'column': 2},
  },
};

Map<String, dynamic> _report(
  Map<String, List<Map<String, dynamic>>> files, {
  String schemaVersion = '1',
}) => {
  'schemaVersion': schemaVersion,
  'thresholds': {'high': 80, 'low': 60},
  'files': {
    for (final e in files.entries)
      e.key: {'language': 'dart', 'source': '', 'mutants': e.value},
  },
};

void main() {
  test('disjoint shard reports merge keyed real-root-relative', () {
    final merged = mergeReports([
      ShardReport(
        shardRoot: r'C:\mshards\s0\mobile\app',
        files: const ['lib/a.dart'],
        report: _report({
          r'C:\mshards\s0\mobile\app\lib\a.dart': [_mutant('a1', 'Killed')],
        }),
      ),
      ShardReport(
        shardRoot: 'C:/mshards/s1/mobile/app',
        files: const ['lib/b.dart'],
        report: _report({
          'lib/b.dart': [_mutant('b1', 'Survived')],
        }),
      ),
    ]);
    expect((merged['files'] as Map).keys, ['lib/a.dart', 'lib/b.dart']);
  });

  test('metrics are recomputed from the merged mutants', () {
    Map<String, dynamic> run(String bStatus) => mergeReports([
      ShardReport(
        shardRoot: 's0',
        files: const ['lib/a.dart'],
        report: _report({
          'lib/a.dart': [_mutant('a1', 'Killed'), _mutant('a2', 'Killed')],
        }),
      ),
      ShardReport(
        shardRoot: 's1',
        files: const ['lib/b.dart'],
        report: _report({
          'lib/b.dart': [_mutant('b1', bStatus)],
        }),
      ),
    ]);
    final all = run('Killed')['metrics'] as Map;
    final one = run('Survived')['metrics'] as Map;
    expect(all['mutationScore'], 100);
    expect(one['mutationScore'], closeTo(66.67, 0.01));
    expect(one['survived'], 1);
    expect(one['killed'], 2);
  });

  test('unequal schemaVersion throws', () {
    expect(
      () => mergeReports([
        ShardReport(shardRoot: 's0', files: const [], report: _report({})),
        ShardReport(
          shardRoot: 's1',
          files: const [],
          report: _report({}, schemaVersion: '2'),
        ),
      ]),
      throwsA(isA<ReportMergeException>()),
    );
  });

  test("a crashed shard's files appear with a failed status", () {
    final merged = mergeReports([
      ShardReport(
        shardRoot: 's0',
        files: const ['lib/a.dart'],
        report: _report({
          'lib/a.dart': [_mutant('a1', 'Killed')],
        }),
      ),
      ShardReport(
        shardRoot: 's1',
        files: const ['lib/b.dart', 'lib/c.dart'],
        report: null,
        failure: 'shard 1 crashed',
      ),
    ]);
    final files = merged['files'] as Map;
    for (final f in ['lib/b.dart', 'lib/c.dart']) {
      expect(files[f]['status'], 'failed');
      expect(files[f]['statusReason'], 'shard 1 crashed');
    }
    expect(merged['failedFiles'], ['lib/b.dart', 'lib/c.dart']);
  });
}
