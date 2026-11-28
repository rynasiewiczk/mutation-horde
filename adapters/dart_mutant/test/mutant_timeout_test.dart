import 'dart:convert';

import 'package:test/test.dart';

import '../lib/src/classify.dart';
import '../lib/src/dart_mutant_worker.dart';
import '../lib/src/event_merge.dart' show flakyTestsEvent;
import '../lib/src/flaky.dart';
import '../lib/src/mutant_timeout.dart';
import '../lib/src/options.dart';
import '../lib/src/shard_cancel.dart';

void main() {
  const ceiling = Duration(seconds: 120);

  test('is factor x baseline + constant', () {
    expect(
      mutantTimeout(baseline: const Duration(seconds: 10), ceiling: ceiling),
      const Duration(seconds: 20),
    );
  });

  test('is capped at the configured timeout', () {
    expect(
      mutantTimeout(baseline: const Duration(seconds: 100), ceiling: ceiling),
      ceiling,
    );
  });

  test('falls back to the configured timeout without a baseline', () {
    expect(mutantTimeout(baseline: null, ceiling: ceiling), ceiling);
  });

  test('whole seconds round up, never below the derived value', () {
    expect(
      mutantTimeoutSeconds(
        baseline: const Duration(milliseconds: 3001),
        ceilingSeconds: 120,
      ),
      10,
    );
  });

  test('classify treats a restore after the derived timeout as Timeout', () {
    final derived = mutantTimeout(
      baseline: const Duration(seconds: 10),
      ceiling: ceiling,
    );
    String at(int s) => classify(
      stillApplied: false,
      elapsed: Duration(seconds: s),
      timeout: derived,
      exitCode: 0,
      output: '',
    );
    expect(at(20), 'Timeout');
    expect(at(19), 'Survived');
  });

  group('DartMutantWorker.timeoutSeconds', () {
    DartMutantWorker worker([SharedBaseline? shared]) => DartMutantWorker(
      index: 0,
      packageRoot: '.',
      eventsPath: 'e.jsonl',
      scratch: '.',
      options: Options.parse([
        '--lib', 'lib', '--test-dir', 'test', '--package', 'p', //
        '--target', 'lib/a.dart', '--tests', 't.dart', '--report', 'r.json',
        '--timeout', '60',
      ]),
      excludes: const [],
      shimDir: '.',
      testConcurrency: 1,
      resync: () async {},
      processes: ShardProcesses(sweep: () async {}),
      baselines: shared,
    );

    test('is the configured timeout before a baseline is measured', () {
      expect(worker().timeoutSeconds, 60);
    });

    test('derives from the measured baseline', () {
      final w = worker()..measuredBaseline = const Duration(seconds: 4);
      expect(w.timeoutSeconds, 11);
    });

    test('shards sharing a baseline all use the slowest one', () {
      final shared = SharedBaseline();
      final fast = worker(shared)
        ..measuredBaseline = const Duration(seconds: 4);
      final slow = worker(shared)
        ..measuredBaseline = const Duration(seconds: 40);
      expect(fast.timeoutSeconds, 60);
      expect(slow.timeoutSeconds, 60);
      final mid = worker(SharedBaseline())
        ..measuredBaseline = const Duration(seconds: 10);
      expect(mid.timeoutSeconds, 20);
    });

    test('two baselines of one shard derive from the slower', () {
      final w = worker()
        ..measuredBaseline = const Duration(seconds: 4)
        ..measuredBaseline = const Duration(seconds: 10)
        ..measuredBaseline = const Duration(seconds: 6);
      expect(w.timeoutSeconds, 20);
    });

    test('dart_mutant gets the configured ceiling, not the derived value', () {
      final w = worker()..measuredBaseline = const Duration(seconds: 4);
      expect(w.dartMutantTimeoutSeconds, 60);
    });
  });

  group('SharedBaseline', () {
    test('keeps the slowest recorded baseline', () {
      final b = SharedBaseline()
        ..record(const Duration(seconds: 14))
        ..record(const Duration(seconds: 61))
        ..record(const Duration(seconds: 57));
      expect(b.value, const Duration(seconds: 61));
    });

    test('is null until a baseline is recorded', () {
      expect(SharedBaseline().value, isNull);
    });
  });

  group('parseTestOutcomes', () {
    String start(int id, String name) =>
        '{"type":"testStart","test":{"id":$id,"name":"$name"}}\n';
    String done(
      int id,
      String result, {
      bool hidden = false,
      bool skipped = false,
    }) =>
        '{"type":"testDone","testID":$id,"result":"$result",'
        '"hidden":$hidden,"skipped":$skipped}\n';

    test('maps names to outcomes, ignoring hidden and skipped entries', () {
      final out = parseTestOutcomes(
        start(1, 'loading x') +
            done(1, 'success', hidden: true) +
            start(2, 'a') +
            done(2, 'success') +
            start(3, 'b') +
            done(3, 'error') +
            start(4, 'c') +
            done(4, 'success', skipped: true) +
            'not json\n',
      );
      expect(out, {'a': TestOutcome.passed, 'b': TestOutcome.failed});
    });

    test('the suite path keys a test, so same-named tests stay apart', () {
      String suite(int id, String path) =>
          '{"type":"suite","suite":{"id":$id,"path":"$path"}}\n';
      String startIn(int id, int suiteId, String name) =>
          '{"type":"testStart","test":{"id":$id,"suiteID":$suiteId,'
          '"name":"$name"}}\n';
      final out = parseTestOutcomes(
        suite(0, 'a_test.dart') +
            suite(1, 'b_test.dart') +
            startIn(1, 0, 'same') +
            done(1, 'success') +
            startIn(2, 1, 'same') +
            done(2, 'error'),
      );
      expect(out, {
        'a_test.dart: same': TestOutcome.passed,
        'b_test.dart: same': TestOutcome.failed,
      });
    });
  });

  group('combineBaselines', () {
    const pass = TestOutcome.passed;
    const fail = TestOutcome.failed;
    BaselineRun ok(Map<String, TestOutcome> o) =>
        BaselineRun(exitCode: 0, outcomes: o);
    BaselineRun red(Map<String, TestOutcome> o) =>
        BaselineRun(exitCode: 1, outcomes: o);

    test('a test red in one run and green in the other is flaky, not red', () {
      final v = combineBaselines([
        red({'t': fail, 'u': pass}),
        ok({'t': pass, 'u': pass}),
      ], reported: true);
      expect(v.green, isTrue);
      expect(v.flaky, ['t']);
    });

    test('an alternating test yields one flakyTests event naming it', () {
      final v = combineBaselines([
        ok({'t': pass, 'u': pass}),
        red({'t': fail, 'u': pass}),
      ], reported: true);
      expect(jsonDecode(flakyTestsEvent(v.flaky)!), {
        'type': 'flakyTests',
        'names': ['t'],
      });
    });

    test(
      'two shards finding the same flaky test send one event between them',
      () {
        final registry = FlakyRegistry();
        final first = newlyFlakyReport(registry, ['t', 'u']);
        final second = newlyFlakyReport(registry, ['u', 't']);
        expect(jsonDecode(first.event!)['names'], ['t', 'u']);
        expect(first.names, ['t', 'u']);
        expect(second.names, isEmpty);
        expect(second.event, isNull);
        final third = newlyFlakyReport(registry, ['t', 'v']);
        expect(jsonDecode(third.event!)['names'], ['v']);
      },
    );

    test(
      'a test red in both runs is a red baseline with no flakyTests event',
      () {
        final v = combineBaselines([
          red({'t': fail}),
          red({'t': fail}),
        ], reported: true);
        expect(v.green, isFalse);
        expect(flakyTestsEvent(v.flaky), isNull);
      },
    );

    test('one baseline run flags nothing, so no flakyTests event', () {
      final v = combineBaselines([
        red({'t': fail, 'u': pass}),
      ], reported: true);
      expect(v.flaky, isEmpty);
      expect(flakyTestsEvent(v.flaky), isNull);
    });

    test('a test red in both runs makes the baseline red', () {
      final v = combineBaselines([
        red({'t': fail}),
        red({'t': fail}),
      ], reported: true);
      expect(v.green, isFalse);
      expect(v.failures, ['t']);
      expect(v.flaky, isEmpty);
    });

    test('a crashed run is dropped with a warning, not red', () {
      final v = combineBaselines([
        const BaselineRun(exitCode: 1),
        ok({'t': pass}),
      ], reported: true);
      expect(v.green, isTrue);
      expect(v.flaky, isEmpty);
      expect(v.warnings.single, contains('run 1 crashed'));
      final v2 = combineBaselines([
        ok({'t': pass}),
        red({}),
      ], reported: true);
      expect(v2.green, isTrue);
      expect(v2.warnings.single, contains('run 2 crashed'));
    });

    test('every run crashing is red', () {
      final v = combineBaselines([
        const BaselineRun(exitCode: 1),
        red({'t': pass}),
      ], reported: true);
      expect(v.green, isFalse);
      expect(v.warnings, hasLength(2));
    });

    test('one usable run that names a failure is red', () {
      final v = combineBaselines([
        const BaselineRun(exitCode: 1),
        red({'t': fail, 'u': pass}),
      ], reported: true);
      expect(v.green, isFalse);
      expect(v.failures, ['t']);
    });

    test('a crashed run does not hide a flaky test among the others', () {
      final v = combineBaselines([
        ok({'t': pass}),
        const BaselineRun(exitCode: 1),
        red({'t': fail}),
      ], reported: true);
      expect(v.green, isTrue);
      expect(v.flaky, ['t']);
      expect(v.warnings.single, contains('run 2 crashed'));
    });

    test('two clean runs report nothing', () {
      final v = combineBaselines([
        ok({'t': pass}),
        ok({'t': pass}),
      ], reported: true);
      expect(v.green, isTrue);
      expect(v.flaky, isEmpty);
      expect(v.warnings, isEmpty);
    });

    test('a missing report on a green run warns and detects nothing', () {
      final v = combineBaselines([
        ok({'t': pass}),
        const BaselineRun(exitCode: 0),
      ], reported: true);
      expect(v.green, isTrue);
      expect(v.flaky, isEmpty);
      expect(v.warnings.single, contains('run 2'));
    });

    test('one run, no reports: the exit code decides', () {
      expect(
        combineBaselines([const BaselineRun(exitCode: 0)], reported: false),
        isA<BaselineVerdict>().having((v) => v.green, 'green', isTrue),
      );
      final v = combineBaselines([
        const BaselineRun(exitCode: 1),
      ], reported: false);
      expect(v.green, isFalse);
      expect(v.flaky, isEmpty);
    });

    test('three runs: failing in all of them is red, in some is flaky', () {
      final v = combineBaselines([
        red({'a': fail, 'b': fail}),
        red({'a': fail, 'b': pass}),
        ok({'a': fail, 'b': pass}),
      ], reported: true);
      expect(v.green, isFalse);
      expect(v.failures, ['a']);
    });
  });

  group('baselineRunsFrom', () {
    test('defaults to 2 and reads the environment', () {
      expect(baselineRunsFrom({}), 2);
      expect(baselineRunsFrom({baselineRunsEnv: '1'}), 1);
      expect(baselineRunsFrom({baselineRunsEnv: '3'}), 3);
    });

    test('rejects values below 1 or not a number', () {
      for (final bad in ['0', '-1', 'two']) {
        expect(
          () => baselineRunsFrom({baselineRunsEnv: bad}),
          throwsFormatException,
        );
      }
    });
  });

  group('DartMutantWorker', () {
    test('rejects baselineRuns below 1', () {
      expect(() => _worker(0), throwsA(isA<AssertionError>()));
      expect(() => _worker(1), returnsNormally);
    });
  });
}

DartMutantWorker _worker(int runs) => DartMutantWorker(
  index: 0,
  packageRoot: '.',
  eventsPath: 'e.ndjson',
  scratch: 's',
  options: Options.parse([
    '--lib',
    'lib',
    '--test-dir',
    'test',
    '--package',
    'p',
    '--target',
    'lib/a.dart',
    '--tests',
    'test/a_test.dart',
    '--report',
    'r.json',
  ]),
  excludes: const [],
  shimDir: 'shim',
  testConcurrency: 1,
  resync: () async {},
  processes: ShardProcesses(sweep: () async {}),
  baselineRuns: runs,
);
