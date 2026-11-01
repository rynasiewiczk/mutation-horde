import 'dart:convert';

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

  test("a crashed shard's files are listed as failed, outside files", () {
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
    expect((merged['files'] as Map).keys, ['lib/a.dart']);
    expect(merged['failedFiles'], {
      'lib/b.dart': 'shard 1 crashed',
      'lib/c.dart': 'shard 1 crashed',
    });
    final metrics = merged['metrics'] as Map;
    expect(metrics['failedFiles'], 2);
    expect(metrics['partial'], isTrue);
  });

  test('a run with no failed file is not partial', () {
    final merged = mergeReports([
      ShardReport(
        shardRoot: 's0',
        files: const ['lib/a.dart'],
        report: _report({
          'lib/a.dart': [_mutant('a1', 'Killed')],
        }),
      ),
    ]);
    final metrics = merged['metrics'] as Map;
    expect(metrics['partial'], isFalse);
    expect(metrics['failedFiles'], 0);
  });

  test('zero scored mutants gives a null score that jsonEncode accepts', () {
    final merged = mergeReports([
      ShardReport(
        shardRoot: 's0',
        files: const ['lib/a.dart'],
        report: _report({
          'lib/a.dart': [_mutant('a1', 'CompileError')],
        }),
      ),
    ]);
    expect((merged['metrics'] as Map)['mutationScore'], isNull);
    expect(() => jsonEncode(merged), returnsNormally);
  });

  test('every shard crashed still yields schemaVersion and thresholds', () {
    final merged = mergeReports(
      [
        ShardReport(
          shardRoot: 's0',
          files: const ['lib/a.dart'],
          report: null,
          failure: 'boom',
        ),
      ],
      head: const {
        'schemaVersion': '1',
        'thresholds': {'high': 70, 'low': 50},
      },
    );
    expect(merged['schemaVersion'], '1');
    expect(merged['thresholds'], {'high': 70, 'low': 50});
    expect(merged['files'], isEmpty);
    expect(() => jsonEncode(merged), returnsNormally);
  });
}
