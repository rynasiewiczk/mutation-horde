import 'package:test/test.dart';

import '../lib/src/classify.dart';
import '../lib/src/dart_mutant_worker.dart';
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
}
