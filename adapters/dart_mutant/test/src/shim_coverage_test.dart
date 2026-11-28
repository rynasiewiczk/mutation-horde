import 'dart:io';

import 'package:test/test.dart';

import '../../lib/src/dart_mutant_worker.dart';
import '../../lib/src/diff.dart';
import '../../lib/src/lcov.dart';
import '../../lib/src/reconcile.dart';
import '../../lib/src/shim_coverage.dart';
import '../../lib/src/shim_ignore.dart';

const _src = 'a\nb\nc\nd\n';

Edit _edit(int start, int end) => Edit('lib/a.dart', start, end, '', 'x');

LcovCoverage _lcov(String das) =>
    parseLcov('SF:lib/a.dart\n$das\nend_of_record\n', workspace: '/w');

/// Stands in for the shim's per-mutant step: records the mutants whose tests
/// would run.
class _FakeRunner {
  final calls = <String>[];

  Map<String, Object?>? run(Edit e, LcovCoverage? c) {
    final event = noCoverageEvent(e, _src, c);
    if (event == null) calls.add(e.id);
    return event;
  }
}

void main() {
  test('a mutant on an unhit line is NoCoverage and its tests never run', () {
    final runner = _FakeRunner();
    final event = runner.run(_edit(2, 3), _lcov('DA:2,0\nDA:3,4'));
    expect(runner.calls, isEmpty);
    final mutant = event!['mutant'] as Map;
    expect(mutant['status'], 'NoCoverage');
    expect(mutant['statusReason'], 'not reached by the selected tests');
    expect(event.containsKey('coveredBy'), isFalse);
    expect(mutant.containsKey('killedBy'), isFalse);
  });

  test('a mutant on a hit line is tested', () {
    final runner = _FakeRunner();
    expect(runner.run(_edit(4, 5), _lcov('DA:2,0\nDA:3,4')), isNull);
    expect(runner.calls, hasLength(1));
  });

  test('a mutant spanning a hit line and a non-executable one is covered', () {
    final runner = _FakeRunner();
    // Line 2 is hit; line 3 has no DA record.
    expect(runner.run(_edit(2, 5), _lcov('DA:2,1\nDA:4,0')), isNull);
    expect(runner.calls, hasLength(1));
  });

  test(
    'a mutant spanning an unhit line and an unrecorded one is unreached',
    () {
      // Deliberate exception to "no DA record = unknown": a zero-hit line with
      // only unrecorded neighbours proves the mutant cannot run (lcov.dart).
      expect(noCoverageEvent(_edit(2, 5), _src, _lcov('DA:2,0')), isNotNull);
    },
  );

  group('skipEvent', () {
    const lines = 'a\n// mutation-ignore next-line : log only\nb\nc\n';
    final ignores = loadShimIgnores({
      ignoreFileEnv: '/abs/i.json',
    }, read: (_) => '{}')!;

    Edit on(String ch) {
      final at = lines.indexOf(ch);
      return Edit('lib/a.dart', at, at + 1, ch, 'x');
    }

    test('an ignored mutant on an unhit line stays Ignored', () {
      final event = skipEvent(
        on('b'),
        lines,
        ignores: ignores,
        coverage: _lcov('DA:3,0'),
      )!;
      expect((event['mutant'] as Map)['status'], 'Ignored');
    });

    test('an unignored mutant on an unhit line is NoCoverage', () {
      final event = skipEvent(
        on('c'),
        lines,
        ignores: ignores,
        coverage: _lcov('DA:4,0'),
      )!;
      expect((event['mutant'] as Map)['status'], 'NoCoverage');
    });

    test('a mutant on a hit line is not skipped', () {
      expect(
        skipEvent(on('c'), lines, ignores: ignores, coverage: _lcov('DA:4,1')),
        isNull,
      );
    });
  });

  test('deleteStaleLcov removes the old report and tolerates none', () {
    final dir = Directory.systemTemp.createTempSync('lcov_stale');
    addTearDown(() => dir.deleteSync(recursive: true));
    deleteStaleLcov(dir.path);
    Directory('${dir.path}/coverage').createSync();
    final f = File('${dir.path}/coverage/lcov.info')..writeAsStringSync('x');
    deleteStaleLcov(dir.path);
    expect(f.existsSync(), isFalse);
  });

  group('stashLcov', () {
    late Directory dir;
    setUp(() => dir = Directory.systemTemp.createTempSync('lcov_stash'));
    tearDown(() => dir.deleteSync(recursive: true));

    void writeLcov(String text) {
      Directory('${dir.path}/coverage').createSync();
      File('${dir.path}/coverage/lcov.info').writeAsStringSync(text);
    }

    test(
      'creates a missing scratch dir, moves the report, returns its text',
      () {
        writeLcov('DA:1,1');
        final to = '${dir.path}/scratch/shard0/baseline_0.0.lcov';
        expect(stashLcov(dir.path, to), 'DA:1,1');
        expect(File(to).readAsStringSync(), 'DA:1,1');
        expect(File('${dir.path}/coverage/lcov.info').existsSync(), isFalse);
      },
    );

    test('returns null and writes nothing when the run left no report', () {
      final to = '${dir.path}/scratch/shard0/baseline_0.0.lcov';
      expect(stashLcov(dir.path, to), isNull);
      expect(File(to).existsSync(), isFalse);
    });
  });

  test('a multi-line mutant is covered if any of its lines is hit', () {
    expect(noCoverageEvent(_edit(0, 7), _src, _lcov('DA:1,0\nDA:3,2')), isNull);
    expect(
      noCoverageEvent(_edit(0, 7), _src, _lcov('DA:1,0\nDA:3,0')),
      isNotNull,
    );
  });

  test('no coverage tests every mutant', () {
    expect(noCoverageEvent(_edit(2, 3), _src, null), isNull);
  });

  group('loadCoverage', () {
    test('a missing report is unavailable with a warning', () {
      final l = loadCoverage(null, workspace: '/w');
      expect(l.unavailable, isTrue);
      expect(l.warning, contains('coverage unavailable'));
    });

    test('a truncated report is unavailable', () {
      final l = loadCoverage('SF:lib/a.dart\nDA:1,0\n', workspace: '/w');
      expect(l.unavailable, isTrue);
      expect(l.warning, contains('truncated'));
    });

    test('a whole report is available', () {
      final l = loadCoverage(
        'SF:lib/a.dart\nDA:1,0\nend_of_record\n',
        workspace: '/w',
      );
      expect(l.unavailable, isFalse);
      expect(l.coverage!.isUnhit('lib/a.dart', 1), isTrue);
    });
  });

  test('reconcile turns a NoCoverage event into NoCoverage', () {
    final edit = _edit(2, 3);
    final event = noCoverageEvent(edit, _src, _lcov('DA:2,0'))!;
    final r = reconcile(
      report: {
        'files': {
          'lib/a.dart': {
            'mutants': [
              {
                'id': 'dm',
                'mutatorName': 'm',
                'replacement': 'x',
                'status': 'Killed',
                'location': {
                  'start': {'line': 2, 'column': 1},
                  'end': {'line': 2, 'column': 2},
                },
              },
            ],
          },
        },
      },
      events: [event],
      workspaceRoot: '/w',
      readSource: (_) => _src,
    );
    final m =
        ((r.report['files'] as Map)['lib/a.dart'] as Map)['mutants'] as List;
    expect((m.single as Map)['status'], 'NoCoverage');
    expect((m.single as Map)['statusReason'], notReachedReason);
  });

  group('shardEnvironment lcov', () {
    Map<String, String> env({String? lcov, bool audit = false}) =>
        shardEnvironment(
          path: '/usr/bin',
          shimDir: '/shim',
          tests: const ['test/a_test.dart'],
          eventsPath: '/tmp/s.ndjson',
          lib: 'lib',
          timeoutSeconds: 30,
          testConcurrency: 1,
          ignoreFile: null,
          audit: audit,
          lcovPath: lcov,
        );

    test('carries the shard lcov path', () {
      expect(
        env(lcov: '/s0/coverage/lcov.info')[lcovEnv],
        '/s0/coverage/lcov.info',
      );
    });

    test('is absent without coverage and in an audit run', () {
      expect(env().containsKey(lcovEnv), isFalse);
      expect(env(lcov: '/x', audit: true).containsKey(lcovEnv), isFalse);
    });
  });
}
