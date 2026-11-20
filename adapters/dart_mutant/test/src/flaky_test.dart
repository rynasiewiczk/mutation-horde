import 'package:dart_mutant_adapter/src/flaky.dart';
import 'package:test/test.dart';

void main() {
  flakyRegistryTests();
  const p = TestOutcome.passed;
  const f = TestOutcome.failed;

  test('identical runs have no flaky tests', () {
    final r = detectFlaky({'a': p, 'b': p}, {'a': p, 'b': p});
    expect(r.flaky, isEmpty);
    expect(r.baselineFailures, isEmpty);
    expect(r.isFlaky, isFalse);
  });

  test('a test that passes once and fails once is flaky', () {
    final r = detectFlaky({'a': p, 'b': p}, {'a': f, 'b': p});
    expect(r.flaky, {'a'});
    expect(r.baselineFailures, isEmpty);
    expect(r.isFlaky, isTrue);
  });

  test('a test missing from one run is flaky', () {
    final r = detectFlaky({'a': p}, {'a': p, 'b': p});
    expect(r.flaky, {'b'});
    expect(detectFlaky({'a': f}, {}).flaky, {'a'});
  });

  test('a test failing in both runs is a baseline failure, not flaky', () {
    final r = detectFlaky({'a': f, 'b': p}, {'a': f, 'b': p});
    expect(r.flaky, isEmpty);
    expect(r.baselineFailures, {'a'});
  });
}

void flakyRegistryTests() {
  group('FlakyRegistry', () {
    test('a test reported by two shards is new only the first time', () {
      final r = FlakyRegistry();
      expect(r.unseen(['a', 'b']), ['a', 'b']);
      expect(r.unseen(['b']), isEmpty);
    });

    test('distinct tests across shards are each new once', () {
      final r = FlakyRegistry();
      expect(r.unseen(['a']), ['a']);
      expect(r.unseen(['b', 'a']), ['b']);
    });

    test('no flaky tests yields nothing', () {
      expect(FlakyRegistry().unseen(const []), isEmpty);
    });
  });
}
