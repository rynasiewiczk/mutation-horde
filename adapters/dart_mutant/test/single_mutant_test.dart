import 'dart:convert';
import 'dart:io';

import 'package:dart_mutant_adapter/src/diff.dart' show Edit;
import 'package:dart_mutant_adapter/src/single_mutant.dart';
import 'package:test/test.dart';

void main() {
  MutantLocation loc(int s, int e, String o) =>
      MutantLocation(start: s, end: e, original: o);

  test('replaces a span on a single line', () {
    expect(applyMutant('a = b + c;', loc(6, 7, '+'), '-'), 'a = b - c;');
  });

  test('replaces a range spanning several lines', () {
    const src = 'if (a &&\n    b) {}';
    expect(applyMutant(src, loc(4, 14, 'a &&\n    b'), 'true'), 'if (true) {}');
  });

  test('counts CRLF as two units and keeps it intact', () {
    const src = 'x;\r\ny + 1;\r\n';
    expect(applyMutant(src, loc(6, 7, '+'), '-'), 'x;\r\ny - 1;\r\n');
  });

  test('does not count a BOM in offsets and preserves it', () {
    const src = '﻿a + b';
    expect(applyMutant(src, loc(2, 3, '+'), '*'), '﻿a * b');
  });

  test('offsets are UTF-16 code units after a surrogate pair', () {
    const src = "'\u{1F600}' + 1";
    // The emoji is two code units: quote(0) emoji(1,2) quote(3) space(4) +(5).
    expect(applyMutant(src, loc(5, 6, '+'), '-'), "'\u{1F600}' - 1");
  });

  test('rejects a changed original text', () {
    expect(
      () => applyMutant('a - b', loc(2, 3, '+'), '*'),
      throwsA(
        isA<MutantApplyException>().having(
          (e) => e.message,
          'message',
          'source changed since run',
        ),
      ),
    );
  });

  test('rejects out-of-range locations', () {
    expect(
      () => applyMutant('ab', loc(1, 5, 'b'), 'c'),
      throwsA(isA<MutantApplyException>()),
    );
    expect(
      () => applyMutant('ab', loc(-1, 1, 'a'), 'c'),
      throwsA(isA<MutantApplyException>()),
    );
    expect(
      () => applyMutant('ab', loc(2, 1, ''), 'c'),
      throwsA(isA<MutantApplyException>()),
    );
  });

  group('runSingleMutant', () {
    const original = 'int f(int a) => a + 1;\r\n';
    late Directory dir;
    late String path;
    late List<Map<String, Object?>> events;
    late List<List<String>> ran;
    late String seenDuringRun;
    late List<Duration?> limits;
    late DateTime clock;

    setUp(() {
      dir = Directory.systemTemp.createTempSync('single_mutant_test');
      path = '${dir.path}/a.dart';
      File(path).writeAsStringSync(original);
      events = [];
      ran = [];
      seenDuringRun = '';
      limits = [];
      clock = DateTime(2026);
    });
    tearDown(() => dir.deleteSync(recursive: true));

    Edit edit() => Edit('lib/a.dart', 18, 19, '+', '-');

    TestRun finished(int code, {String out = '', bool timedOut = false}) =>
        (exitCode: code, output: out, stdoutOnly: out, timedOut: timedOut);

    final failureJson = [
      jsonEncode({
        'type': 'suite',
        'suite': {'id': 0, 'path': '/ws/pkg/t/a_test.dart'},
      }),
      jsonEncode({
        'type': 'testStart',
        'test': {'id': 1, 'suiteID': 0, 'name': 'adds'},
      }),
      jsonEncode({
        'type': 'testDone',
        'testID': 1,
        'result': 'failure',
        'hidden': false,
      }),
    ].join('\n');

    // The first run is the unmutated baseline; later ones carry the mutant.
    Future<Map<String, Object?>> go(
      TestRun result, {
      List<String> tests = const ['t/a_test.dart', 't/b_test.dart'],
      TestRun? baseline,
      Duration baselineTime = Duration.zero,
      Set<String> flaky = const {},
    }) {
      var calls = 0;
      return runSingleMutant(
        edit: edit(),
        filePath: path,
        tests: tests,
        emit: events.add,
        timeout: const Duration(seconds: 60),
        root: '/ws/pkg',
        flaky: flaky,
        now: () => clock,
        run: (t, limit) async {
          limits.add(limit);
          if (calls++ == 0) {
            clock = clock.add(baselineTime);
            return baseline ?? finished(0);
          }
          ran.add(t);
          seenDuringRun = File(path).readAsStringSync();
          return result;
        },
      );
    }

    void expectRestored() {
      expect(File(path).readAsStringSync(), original);
      expect(File(backupPathOf(path)).existsSync(), isFalse);
    }

    Map<String, Object?> mutantOf(Map<String, Object?> e) =>
        e['mutant']! as Map<String, Object?>;

    test('Killed: mutated while the tests run, then restored', () async {
      final e = await go(finished(1, out: failureJson));
      expect(mutantOf(e)['status'], 'Killed');
      expect(mutantOf(e)['killedBy'], ['t/a_test.dart: adds']);
      expect(seenDuringRun, original.replaceFirst('+', '-'));
      expectRestored();
    });

    test('Survived names the subset and restores', () async {
      final e = await go(finished(0));
      expect(mutantOf(e)['status'], 'Survived');
      expect(mutantOf(e)['statusReason'], 'not killed by the 2 tests selected');
      expectRestored();
    });

    test('Timeout restores', () async {
      final e = await go(finished(1, timedOut: true));
      expect(mutantOf(e)['status'], 'Timeout');
      expectRestored();
    });

    test('RuntimeError restores', () async {
      final e = await go(finished(1, out: 'boom'));
      expect(mutantOf(e)['status'], 'RuntimeError');
      expectRestored();
    });

    test('CompileError restores', () async {
      final e = await go(
        finished(1, out: 'lib/a.dart:1:5: Error: Expected something.'),
      );
      expect(mutantOf(e)['status'], 'CompileError');
      expectRestored();
    });

    test('a green baseline derives the mutant timeout from its time', () async {
      await go(finished(0), baselineTime: const Duration(seconds: 2));
      expect(limits, [const Duration(seconds: 60), const Duration(seconds: 8)]);
    });

    test('a derived timeout above the ceiling is the ceiling', () async {
      await go(finished(0), baselineTime: const Duration(seconds: 50));
      expect(limits.last, const Duration(seconds: 60));
    });

    test(
      'a red baseline is a RuntimeError and the mutant never runs',
      () async {
        final e = await go(
          finished(0),
          baseline: finished(1, out: failureJson),
        );
        expect(mutantOf(e)['status'], 'RuntimeError');
        expect(mutantOf(e)['statusReason'], 'baseline red');
        expect(ran, isEmpty);
        expect(limits, hasLength(1));
        expectRestored();
      },
    );

    test('a timed-out baseline is red', () async {
      final e = await go(finished(0), baseline: finished(1, timedOut: true));
      expect(mutantOf(e)['statusReason'], 'baseline red');
      expect(ran, isEmpty);
    });

    test('Killed only by a flaky test is Killed with the reason', () async {
      final e = await go(
        finished(1, out: failureJson),
        flaky: {'t/a_test.dart: adds'},
      );
      expect(mutantOf(e)['status'], 'Killed');
      expect(
        mutantOf(e)['statusReason'],
        'killed only by flaky test(s): t/a_test.dart: adds',
      );
      expectRestored();
    });

    test('Killed by a non-flaky test has no reason', () async {
      final e = await go(
        finished(1, out: failureJson),
        flaky: {'t/other_test.dart: x'},
      );
      expect(mutantOf(e)['status'], 'Killed');
      expect(mutantOf(e).containsKey('statusReason'), isFalse);
    });

    test('a baseline failing only a flaky test proceeds', () async {
      final e = await go(
        finished(0),
        baseline: finished(1, out: failureJson),
        flaky: {'t/a_test.dart: adds'},
      );
      expect(mutantOf(e)['status'], 'Survived');
      expect(ran, hasLength(1));
    });

    test('a baseline failing a flaky and another test is red', () async {
      final e = await go(
        finished(0),
        baseline: finished(1, out: failureJson),
        flaky: {'t/other_test.dart: x'},
      );
      expect(mutantOf(e)['statusReason'], 'baseline red');
      expect(ran, isEmpty);
    });

    test('restores when the run throws', () async {
      await expectLater(
        runSingleMutant(
          edit: edit(),
          filePath: path,
          tests: ['t'],
          emit: events.add,
          run: (_, _) async {
            if (limits.isEmpty) {
              limits.add(null);
              return finished(0);
            }
            throw StateError('cancelled');
          },
        ),
        throwsStateError,
      );
      expectRestored();
      expect(events.map((e) => e['type']), ['mutantStarted']);
    });

    test('emits exactly one mutantTested', () async {
      await go(finished(0));
      expect(events.where((e) => e['type'] == 'mutantTested'), hasLength(1));
    });

    test('runs exactly the coveredBy tests', () async {
      await go(finished(0), tests: ['t/only_test.dart']);
      expect(ran, [
        ['t/only_test.dart'],
      ]);
    });

    test('no coveredBy is an error, not a whole-suite run', () async {
      await expectLater(
        go(finished(0), tests: const []),
        throwsFormatException,
      );
      expect(ran, isEmpty);
      expectRestored();
    });

    test('a changed source is refused and never written', () async {
      File(path).writeAsStringSync('int f(int a) => a * 1;\r\n');
      await expectLater(go(finished(0)), throwsA(isA<MutantApplyException>()));
      expect(File(path).readAsStringSync(), 'int f(int a) => a * 1;\r\n');
      expect(ran, isEmpty);
      expect(File(backupPathOf(path)).existsSync(), isFalse);
    });

    test('a backup left by a crash is recovered on the next start', () {
      File(backupPathOf(path)).writeAsStringSync(original);
      File(path).writeAsStringSync(original.replaceFirst('+', '-'));
      expect(recoverBackup(path), isTrue);
      expectRestored();
      expect(recoverBackup(path), isFalse);
    });

    test('a truncated backup from a kill mid-backup is never restored', () {
      File(path).writeAsStringSync(original);
      // The backup is written to a temp name first; a kill leaves only that.
      File('${backupPathOf(path)}.tmp').writeAsStringSync('int f(');
      expect(recoverBackup(path), isFalse);
      expect(File(path).readAsStringSync(), original);
      expect(File('${backupPathOf(path)}.tmp').existsSync(), isFalse);
    });

    test('a stale backup does not overwrite a source edited since', () async {
      const edited = 'int f(int a) => a + 2;\r\n';
      File(backupPathOf(path)).writeAsStringSync(original);
      File(
        '${backupPathOf(path)}.applied',
      ).writeAsStringSync(original.replaceFirst('+', '-'));
      File(path).writeAsStringSync(edited);
      expect(recoverBackup(path, onlyIfApplied: true), isFalse);
      expect(File(path).readAsStringSync(), edited);
      expect(File(backupPathOf(path)).existsSync(), isFalse);
      expect(File('${backupPathOf(path)}.applied').existsSync(), isFalse);
    });

    test('a stale backup of a still-mutated source is restored', () {
      File(backupPathOf(path)).writeAsStringSync(original);
      final mutated = original.replaceFirst('+', '-');
      File('${backupPathOf(path)}.applied').writeAsStringSync(mutated);
      File(path).writeAsStringSync(mutated);
      expect(recoverBackup(path, onlyIfApplied: true), isTrue);
      expectRestored();
    });

    test('a crashed run is recovered before the next mutant applies', () async {
      final mutated = original.replaceFirst('+', '-');
      File(backupPathOf(path)).writeAsStringSync(original);
      File('${backupPathOf(path)}.applied').writeAsStringSync(mutated);
      File(path).writeAsStringSync(mutated);
      await go(finished(0));
      expectRestored();
    });

    test('keeps a BOM and CRLF byte for byte', () async {
      const bomSource = '\u{FEFF}int f(int a) => a + 1;\r\n';
      File(path).writeAsBytesSync(utf8.encode(bomSource));
      await go(finished(0));
      expect(File(path).readAsBytesSync(), utf8.encode(bomSource));
    });
  });

  group('reportMutant', () {
    Map<String, Object?> event(String status, [List<String>? killedBy]) => {
      'type': 'mutantTested',
      'mutant': {
        'id': 'x',
        'status': status,
        if (killedBy != null) 'killedBy': killedBy,
      },
    };

    test('a Killed mutant carries the failing ids only', () {
      final m = reportMutant(event('Killed', ['t/a_test.dart: adds']));
      expect(m['killedBy'], ['t/a_test.dart: adds']);
      expect(m.containsKey('coveredBy'), isFalse);
    });

    test('a Survived mutant carries neither list', () {
      final m = reportMutant(event('Survived'));
      expect(m.containsKey('killedBy'), isFalse);
      expect(m.containsKey('coveredBy'), isFalse);
    });
  });
}
