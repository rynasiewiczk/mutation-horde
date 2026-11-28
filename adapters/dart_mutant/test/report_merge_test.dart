import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/file_queue.dart';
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
      FileOutcome(
        shardRoot: r'C:\mshards\s0\mobile\app',
        file: 'lib/a.dart',
        report: _report({
          r'C:\mshards\s0\mobile\app\lib\a.dart': [_mutant('a1', 'Killed')],
        }),
      ),
      FileOutcome(
        shardRoot: 'C:/mshards/s1/mobile/app',
        file: 'lib/b.dart',
        report: _report({
          'lib/b.dart': [_mutant('b1', 'Survived')],
        }),
      ),
    ]);
    expect((merged['files'] as Map).keys, ['lib/a.dart', 'lib/b.dart']);
  });

  test('metrics are recomputed from the merged mutants', () {
    Map<String, dynamic> run(String bStatus) => mergeReports([
      FileOutcome(
        shardRoot: 's0',
        file: 'lib/a.dart',
        report: _report({
          'lib/a.dart': [_mutant('a1', 'Killed'), _mutant('a2', 'Killed')],
        }),
      ),
      FileOutcome(
        shardRoot: 's1',
        file: 'lib/b.dart',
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

  test('unequal schemaVersion fails that file only, keeping the rest', () {
    final merged = mergeReports([
      FileOutcome(
        shardRoot: 's0',
        file: 'lib/a.dart',
        report: _report({
          'lib/a.dart': [_mutant('a1', 'Killed')],
        }),
      ),
      FileOutcome(
        shardRoot: 's1',
        file: 'lib/b.dart',
        report: _report({
          'lib/b.dart': [_mutant('b1', 'Killed')],
        }, schemaVersion: '2'),
      ),
    ]);
    expect((merged['files'] as Map).keys, ['lib/a.dart']);
    expect(merged['failedFiles']['lib/b.dart'], contains('schemaVersion'));
    expect(merged['metrics']['partial'], isTrue);
    expect(merged['schemaVersion'], '1');
  });

  test('a path reported twice fails the second file, keeps the first', () {
    final merged = mergeReports([
      FileOutcome(
        shardRoot: 's0',
        file: 'lib/a.dart',
        report: _report({
          'lib/a.dart': [_mutant('a1', 'Killed')],
        }),
      ),
      FileOutcome(
        shardRoot: 's1',
        file: 'lib/b.dart',
        report: _report({
          'lib/b.dart': [_mutant('b1', 'Killed')],
          'lib/a.dart': [_mutant('a2', 'Survived')],
        }),
      ),
    ]);
    expect((merged['files'] as Map).keys, ['lib/a.dart']);
    expect(merged['failedFiles']['lib/b.dart'], contains('reported twice'));
    expect(merged['metrics']['killed'], 1);
    expect(merged['metrics']['survived'], 0);
  });

  test("a crashed shard's files are listed as failed, outside files", () {
    final merged = mergeReports([
      FileOutcome(
        shardRoot: 's0',
        file: 'lib/a.dart',
        report: _report({
          'lib/a.dart': [_mutant('a1', 'Killed')],
        }),
      ),
      FileOutcome(
        shardRoot: 's1',
        file: 'lib/b.dart',
        failure: 'shard 1 crashed',
      ),
      FileOutcome(
        shardRoot: 's1',
        file: 'lib/c.dart',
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
      FileOutcome(
        shardRoot: 's0',
        file: 'lib/a.dart',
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
      FileOutcome(
        shardRoot: 's0',
        file: 'lib/a.dart',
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
      [FileOutcome(shardRoot: 's0', file: 'lib/a.dart', failure: 'boom')],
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

  test('outcomesOf lists every target file exactly once', () {
    final result = QueueResult(
      {'lib/a.dart': 0},
      {'lib/b.dart': 'shard 1: boom'},
      ['lib/c.dart'],
      const [],
      true,
      reports: {
        'lib/a.dart': _report({
          'lib/a.dart': [_mutant('a1', 'Killed')],
        }),
      },
    );
    final outcomes = outcomesOf(result, const ['s0', 's1']);
    expect(outcomes.map((o) => o.file).toList()..sort(), [
      'lib/a.dart',
      'lib/b.dart',
      'lib/c.dart',
    ]);
    final merged = mergeReports(outcomes);
    expect((merged['files'] as Map).keys, ['lib/a.dart']);
    expect((merged['failedFiles'] as Map).keys.toSet(), {
      'lib/b.dart',
      'lib/c.dart',
    });
    expect(merged['failedFiles']['lib/b.dart'], 'shard 1: boom');
    expect(merged['failedFiles']['lib/c.dart'], contains('aborted'));
  });

  test('a done file without a report is failed, not dropped', () {
    final result = QueueResult({'lib/a.dart': 0}, {}, [], const [], false);
    final merged = mergeReports(outcomesOf(result, const ['s0']));
    expect(merged['files'], isEmpty);
    expect((merged['failedFiles'] as Map).keys, ['lib/a.dart']);
  });

  test('notRun files after a red baseline name the red shard', () {
    final result = QueueResult({}, {}, ['lib/a.dart'], const [1], false);
    final merged = mergeReports(outcomesOf(result, const ['s0', 's1']));
    expect(merged['failedFiles']['lib/a.dart'], contains('red baseline'));
  });

  test('an absolute key outside the shard root fails that file', () {
    final merged = mergeReports([
      FileOutcome(
        shardRoot: 'C:/mshards/s0/mobile/app',
        file: 'lib/a.dart',
        report: _report({
          'C:/elsewhere/lib/a.dart': [_mutant('a1', 'Killed')],
        }),
      ),
    ]);
    expect(merged['files'], isEmpty);
    expect(merged['failedFiles']['lib/a.dart'], contains('not under'));
  });

  test('one file merged from two shard roots yields identical ids', () {
    List<Object?> ids(String root) {
      final merged = mergeReports([
        FileOutcome(
          shardRoot: root,
          file: 'lib/a.dart',
          report: _report({
            '$root/lib/a.dart': [
              _mutant('$root/lib/a.dart:10:12:Kw==', 'Killed'),
              _mutant('lib/a.dart:20:22:LQ==', 'Survived'),
            ],
          }),
        ),
      ]);
      final file = (merged['files'] as Map)['lib/a.dart'] as Map;
      return [for (final m in file['mutants'] as List) (m as Map)['id']];
    }

    final a = ids('C:/mshards/s0/mobile/app');
    expect(a, ['lib/a.dart:10:12:Kw==', 'lib/a.dart:20:22:LQ==']);
    expect(ids(r'D:\other\s3\mobilepp'), a);
  });

  test('an id whose absolute file is outside the shard root throws', () {
    expect(
      () => rebaseId('C:/elsewhere/lib/a.dart:1:2:Kw==', 'C:/mshards/s0'),
      throwsA(isA<ReportMergeException>()),
    );
  });

  test('metricsOf counts ignored mutants apart from the score', () {
    Map<String, Object?> files(List<String> statuses) => {
      'lib/a.dart': {
        'mutants': [
          for (final st in statuses) {'status': st},
        ],
      },
    };
    final with_ = metricsOf(files(['Killed', 'Survived', 'Ignored']));
    final without = metricsOf(files(['Killed', 'Survived']));
    expect(with_['ignored'], 1);
    expect(with_['totalMutants'], 3);
    expect(with_['mutationScore'], without['mutationScore']);
  });

  group('testFiles', () {
    Map<String, dynamic> killed(List<String> ids) => {
      ..._mutant('k', 'Killed'),
      if (ids.isNotEmpty) 'killedBy': ids,
    };

    Map<String, dynamic> merged(Map<String, dynamic> k) => mergeReports(
      [
        FileOutcome(
          shardRoot: 's0',
          file: 'lib/a.dart',
          report: _report({
            'lib/a.dart': [
              k,
              _mutant('s', 'Survived'),
              _mutant('n', 'NoCoverage'),
              _mutant('i', 'Ignored'),
            ],
          }),
        ),
      ],
      tests: ['test/a_test.dart'],
    );

    Map<String, dynamic> byId(Map<String, dynamic> r) => {
      for (final m in (r['files']['lib/a.dart']['mutants'] as List))
        m['id'] as String: m,
    };

    test('a Killed mutant keeps the test ids the shim recorded', () {
      final ids = ['test/a_test.dart: adds', 'test/b_test.dart: g: subtracts'];
      expect(byId(merged(killed(ids)))['k']['killedBy'], ids);
    });

    test('no mutant carries coveredBy', () {
      final m = byId(merged(killed(['test/a_test.dart: adds'])));
      for (final mutant in m.values) {
        expect(mutant.containsKey('coveredBy'), isFalse);
      }
    });

    test('a mutant without killedBy gets none from the selected tests', () {
      final m = byId(merged(killed([])));
      expect(m['k'].containsKey('killedBy'), isFalse);
      expect(m['s'].containsKey('killedBy'), isFalse);
    });

    test('testFiles resolves every killedBy id under its suite', () {
      final r = merged(
        killed([
          'test/a_test.dart: adds',
          'test/a_test.dart: g: subtracts',
          'test/b_test.dart: adds',
        ]),
      );
      expect(r['testFiles'], {
        'test/a_test.dart': {
          'tests': [
            {'id': 'test/a_test.dart: adds', 'name': 'adds'},
            {'id': 'test/a_test.dart: g: subtracts', 'name': 'g: subtracts'},
          ],
        },
        'test/b_test.dart': {
          'tests': [
            {'id': 'test/b_test.dart: adds', 'name': 'adds'},
          ],
        },
      });
    });

    test('no killedBy anywhere adds no testFiles', () {
      expect(merged(killed([])).containsKey('testFiles'), isFalse);
    });
  });

  test('merged report equals the fixture the controller learns links from', () {
    final merged = mergeReports(
      [
        FileOutcome(
          shardRoot: 's0',
          file: 'lib/a.dart',
          report: _report({
            'lib/a.dart': [
              {
                ..._mutant('m0', 'Killed'),
                'killedBy': ['test/a_test.dart: adds'],
              },
              _mutant('m1', 'NoCoverage'),
            ],
          }),
        ),
      ],
      tests: ['test/a_test.dart'],
    );
    final fixture = File(
      '../../core/src/test/resources/merged-report/report.json',
    );
    if (Platform.environment['UPDATE_FIXTURE'] != null) {
      fixture.createSync(recursive: true);
      fixture.writeAsStringSync(
        const JsonEncoder.withIndent('  ').convert(merged),
      );
    }
    expect(
      jsonDecode(fixture.readAsStringSync()),
      jsonDecode(jsonEncode(merged)),
    );
  });

  group('coverage', () {
    Map<String, dynamic> merge(List<FileOutcome> o) =>
        mergeReports(o, tests: ['test/a_test.dart']);

    test('NoCoverage mutants stay and no mutant carries coveredBy', () {
      final merged = merge([
        FileOutcome(
          shardRoot: '/s0',
          file: 'lib/a.dart',
          report: _report({
            'lib/a.dart': [
              _mutant('a1', 'NoCoverage'),
              _mutant('a2', 'Killed'),
            ],
          }),
        ),
      ]);
      final mutants =
          ((merged['files'] as Map)['lib/a.dart'] as Map)['mutants'] as List;
      expect(mutants[0]['status'], 'NoCoverage');
      expect((mutants[0] as Map).containsKey('coveredBy'), isFalse);
      expect((mutants[1] as Map).containsKey('coveredBy'), isFalse);
    });

    test('coverageUnavailable on any file report marks the merged report', () {
      final merged = merge([
        FileOutcome(
          shardRoot: '/s0',
          file: 'lib/a.dart',
          report: _report({
            'lib/a.dart': [_mutant('a1', 'Killed')],
          }),
        ),
        FileOutcome(
          shardRoot: '/s1',
          file: 'lib/b.dart',
          report: {
            ..._report({
              'lib/b.dart': [_mutant('b1', 'Killed')],
            }),
            'coverageUnavailable': true,
          },
        ),
      ]);
      expect(merged['coverageUnavailable'], isTrue);
    });

    test('every selected test is listed, killers or not', () {
      final merged = mergeReports(
        [
          FileOutcome(
            shardRoot: '/s0',
            file: 'lib/a.dart',
            report: _report({
              'lib/a.dart': [
                {
                  ..._mutant('a1', 'Killed'),
                  'killedBy': ['test/a_test.dart: kills'],
                },
              ],
            }),
          ),
        ],
        testIds: [
          'test/a_test.dart: kills',
          'test/a_test.dart: idle',
          'test/b_test.dart: also idle',
        ],
      );
      final suites = merged['testFiles'] as Map;
      expect(
        suites.keys,
        containsAll(['test/a_test.dart', 'test/b_test.dart']),
      );
      expect(
        [
          for (final t in (suites['test/a_test.dart'] as Map)['tests'] as List)
            (t as Map)['id'],
        ],
        ['test/a_test.dart: kills', 'test/a_test.dart: idle'],
      );
      expect(merged.containsKey('testFilesIncomplete'), isFalse);
    });

    test('a run whose baselines did not list every test says so', () {
      final merged = mergeReports([
        FileOutcome(
          shardRoot: '/s0',
          file: 'lib/a.dart',
          report: _report({
            'lib/a.dart': [_mutant('a1', 'Survived')],
          }),
        ),
      ], testsComplete: false);
      expect(merged['testFilesIncomplete'], isTrue);
    });

    test('a run with coverage has no coverageUnavailable key', () {
      final merged = merge([
        FileOutcome(
          shardRoot: '/s0',
          file: 'lib/a.dart',
          report: _report({
            'lib/a.dart': [_mutant('a1', 'Killed')],
          }),
        ),
      ]);
      expect(merged.containsKey('coverageUnavailable'), isFalse);
    });
  });
}
