import 'dart:io';

import 'package:dart_mutant_adapter/src/dart_mutant_worker.dart';
import 'package:dart_mutant_adapter/src/flaky.dart';
import 'package:test/test.dart';

void main() {
  group('flaky list file', () {
    late Directory dir;
    setUp(() => dir = Directory.systemTemp.createTempSync('flaky_list'));
    tearDown(() => dir.deleteSync(recursive: true));

    test('the returned path exists, is clean and reads back as written', () {
      final ids = ['test/a_test.dart: x', 'test/b_test.dart: y'];
      final path = writeFlakyList(File('${dir.path}/b.flaky.json'), ids)!;
      expect(File(path).existsSync(), isTrue);
      expect(path, isNot(contains('//')));
      expect(path, endsWith('/b.flaky.json'));
      expect(path, isNot(contains(r'\')));
      expect(readFlakySet(path), ids.toSet());
    });

    test('an empty list writes no file and returns null', () {
      final f = File('${dir.path}/none.json');
      expect(writeFlakyList(f, const []), isNull);
      expect(f.existsSync(), isFalse);
    });

    test('slashPath converts backslashes only', () {
      expect(slashPath(r'C:\Users\a b\x.json'), 'C:/Users/a b/x.json');
      expect(slashPath('/tmp/x.json'), '/tmp/x.json');
    });

    test('readFlakySet is empty for null, missing or malformed input', () {
      expect(readFlakySet(null), isEmpty);
      expect(readFlakySet('${dir.path}/missing.json'), isEmpty);
      File('${dir.path}/bad.json').writeAsStringSync('{');
      expect(readFlakySet('${dir.path}/bad.json'), isEmpty);
    });
  });

  flakyRegistryTests();
  relativeTestIdTests();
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

void relativeTestIdTests() {
  group('relativeTestId', () {
    const s0 = 'C:/mshards/r/s0/mobile/app';
    const s1 = 'C:/mshards/r/s1/mobile/app';

    test('the same test in two shards de-duplicates to one warning', () {
      final r = FlakyRegistry();
      final a = relativeTestId('$s0/test/a_test.dart: t', s0);
      final b = relativeTestId('$s1/test/a_test.dart: t', s1);
      expect(a, 'test/a_test.dart: t');
      expect(r.unseen([a]), ['test/a_test.dart: t']);
      expect(r.unseen([b]), isEmpty);
    });

    test('a path outside the shard root is kept as is', () {
      expect(
        relativeTestId('D:/other/test/a_test.dart: t', s0),
        'D:/other/test/a_test.dart: t',
      );
      expect(relativeTestId('plain name', s0), 'plain name');
    });

    test('forward and back slashes normalise the same', () {
      const back = r'C:\mshards\r\s0\mobile\app';
      expect(
        relativeTestId(r'C:\mshards\r\s0\mobile\app\test\a_test.dart: t', s0),
        'test/a_test.dart: t',
      );
      expect(
        relativeTestId('$s0/test/a_test.dart: t', back),
        'test/a_test.dart: t',
      );
    });

    test('parseTestOutcomes keys suites by root-relative path', () {
      const root = 'C:/mshards/r/s0/mobile/app';
      final out = parseTestOutcomes(
        '{"type":"suite","suite":{"id":0,"path":"$root/test/a_test.dart"}}\n'
        '{"type":"testStart","test":{"id":1,"suiteID":0,"name":"t"}}\n'
        '{"type":"testDone","testID":1,"result":"success"}\n',
        root: root,
      );
      expect(out.keys, ['test/a_test.dart: t']);
    });
  });

  group('baselineExitCode', () {
    const f = TestOutcome.failed;
    const p = TestOutcome.passed;
    test('a failure only in the flaky set exits 0', () {
      expect(baselineExitCode(1, {'a': f, 'b': p}, {'a'}), 0);
    });
    test('a non-flaky failure keeps the exit code', () {
      expect(baselineExitCode(1, {'a': f, 'b': f}, {'a'}), 1);
    });
    test('a crash with no named failure keeps the exit code', () {
      expect(baselineExitCode(65, {'a': p}, {'a'}), 65);
      expect(baselineExitCode(1, {}, {'a'}), 1);
    });
    test('no flaky set keeps the exit code', () {
      expect(baselineExitCode(1, {'a': f}, {}), 1);
    });
    test('a green run stays 0', () {
      expect(baselineExitCode(0, {'a': p}, {'a'}), 0);
    });
  });

  group('flakyKillReason', () {
    test('Killed only by flaky tests names them', () {
      expect(
        flakyKillReason('Killed', ['a', 'b'], {'a', 'b', 'c'}),
        'killed only by flaky test(s): a, b',
      );
    });
    test('Killed by a flaky and a non-flaky test has no reason', () {
      expect(flakyKillReason('Killed', ['a', 'b'], {'a'}), isNull);
    });
    test('Killed with no named test has no reason', () {
      expect(flakyKillReason('Killed', const [], {'a'}), isNull);
    });
    test('no flaky set has no reason', () {
      expect(flakyKillReason('Killed', ['a'], const {}), isNull);
    });
    test('every other status is unchanged by flakiness', () {
      for (final status in [
        'Survived',
        'Timeout',
        'CompileError',
        'RuntimeError',
        'NoCoverage',
        'Ignored',
      ]) {
        expect(flakyKillReason(status, ['a'], {'a'}), isNull, reason: status);
      }
    });
  });
}
