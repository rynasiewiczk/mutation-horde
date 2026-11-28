import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

import '../../lib/src/classify.dart';
import '../../lib/src/shim_args.dart';

const _frontEnd =
    "lib/a.dart:3:10: Error: A value of type 'int' can't be assigned.\n";
const _banner =
    'Failed to load "test/a_test.dart": Compilation failed for testPath=x\n';
const _runtime =
    'Expected: <1>\n  Actual: <2>\nStateError: Bad state: Error: boom\n'
    '#0      f (package:app/a.dart:3:10)\n';

String _status({
  bool stillApplied = true,
  Duration elapsed = const Duration(seconds: 1),
  Duration? timeout = const Duration(seconds: 120),
  int exitCode = 1,
  String output = '',
  bool shimTimedOut = false,
}) => classify(
  stillApplied: stillApplied,
  elapsed: elapsed,
  timeout: timeout,
  exitCode: exitCode,
  output: output,
  shimTimedOut: shimTimedOut,
);

String _ev(Map<String, Object?> m) => '${jsonEncode(m)}\n';
String _start(int id, String name) => _ev({
  'type': 'testStart',
  'test': {'id': id, 'name': name},
});
String _done(int id, String result, {bool hidden = false}) =>
    _ev({'type': 'testDone', 'testID': id, 'result': result, 'hidden': hidden});

final _failed =
    _start(1, 'loading t') +
    _done(1, 'success', hidden: true) +
    _start(2, 'adds') +
    _done(2, 'failure');

String _suite(int id, String path) => _ev({
  'type': 'suite',
  'suite': {'id': id, 'path': path},
});
String _startIn(int id, int suite, String name) => _ev({
  'type': 'testStart',
  'test': {'id': id, 'name': name, 'suiteID': suite},
});

Classified _run({
  int exitCode = 1,
  String output = '',
  bool shimTimedOut = false,
  String? root,
}) => classifyRun(
  root: root,
  stillApplied: true,
  elapsed: const Duration(seconds: 1),
  timeout: const Duration(seconds: 120),
  exitCode: exitCode,
  output: output,
  shimTimedOut: shimTimedOut,
);

void main() {
  group('classifyRun', () {
    test('a failed test is Killed', () {
      expect(_run(output: _failed).status, 'Killed');
    });
    test('a thrown error in a test is Killed', () {
      expect(_run(output: _start(2, 'x') + _done(2, 'error')).status, 'Killed');
    });
    group('killedBy', () {
      final one =
          _suite(0, 'C:/ws/s0/test/a_test.dart') +
          _startIn(1, 0, 'adds') +
          _done(1, 'failure');

      test('one failing test is named by its suite and name', () {
        final r = _run(output: one, root: 'C:/ws/s0');
        expect(r.killedBy, ['test/a_test.dart: adds']);
      });
      test('two failing tests are both named, once each', () {
        final out =
            one +
            _startIn(2, 0, 'g subtracts') +
            _done(2, 'error') +
            _startIn(3, 0, 'adds') +
            _done(3, 'failure');
        final r = _run(output: out, root: 'C:/ws/s0');
        expect(r.killedBy, [
          'test/a_test.dart: adds',
          'test/a_test.dart: g subtracts',
        ]);
      });
      test('a passing test is not named', () {
        final out = one + _startIn(2, 0, 'ok') + _done(2, 'success');
        expect(_run(output: out, root: 'C:/ws/s0').killedBy, hasLength(1));
      });
      test('shard roots s0 and s1 give the same id', () {
        String id(String shard) => _run(
          output:
              _suite(0, r'C:\ws\' + shard + r'\test\a_test.dart') +
              _startIn(1, 0, 'adds') +
              _done(1, 'failure'),
          root: 'C:/ws/$shard',
        ).killedBy.single;
        expect(id('s0'), id('s1'));
        expect(id('s0'), 'test/a_test.dart: adds');
      });
      test('a load failure names no test', () {
        final r = _run(output: _start(1, 'loading t') + _done(1, 'error'));
        expect(r.status, 'Killed');
        expect(r.killedBy, isEmpty);
      });
      test('Survived, Timeout, RuntimeError and CompileError name none', () {
        expect(_run(exitCode: 0, output: one).killedBy, isEmpty);
        expect(_run(output: one, shimTimedOut: true).killedBy, isEmpty);
        expect(_run(output: _frontEnd + one).killedBy, isEmpty);
        expect(_run().killedBy, isEmpty);
      });
    });
    test('exit 0 is Survived', () {
      expect(_run(exitCode: 0, output: _failed).status, 'Survived');
    });
    test('a load failure is Killed with a reason', () {
      final r = _run(output: _start(1, 'loading t') + _done(1, 'error'));
      expect(r.status, 'Killed');
      expect(r.reason, contains('failed to load'));
    });
    test('compile output stays CompileError despite failed tests', () {
      expect(_run(output: _failed + _frontEnd).status, 'CompileError');
    });
    test('no test events is RuntimeError with the last 20 lines', () {
      final out = [for (var i = 0; i < 30; i++) 'line $i'].join('\n');
      final r = _run(output: out);
      expect(r.status, 'RuntimeError');
      expect(r.reason!.split('\n'), hasLength(20));
      expect(r.reason, endsWith('line 29'));
    });
    test('empty output with a non-zero exit is RuntimeError', () {
      expect(_run().status, 'RuntimeError');
    });
    test('a missing asset error event is RuntimeError', () {
      final out =
          '$_failed{"type":"error","testID":1,"error":"Unable to load asset: a.png"}\n';
      expect(_run(output: out).status, 'RuntimeError');
    });
    test('the asset phrase outside an error event does not mask a kill', () {
      final out = '$_failed Unable to load asset: "a.png"\n';
      expect(_run(output: out).status, 'Killed');
    });
    test('events are read from stdoutOnly, so stderr cannot split a line', () {
      final r = classifyRun(
        stillApplied: true,
        elapsed: const Duration(seconds: 1),
        timeout: const Duration(seconds: 10),
        exitCode: 1,
        output: '{"type":"test warn\nDone"}\n',
        stdoutOnly: _failed,
      );
      expect(r.status, 'Killed');
    });
    test('a malformed testStart event is skipped, not a crash', () {
      final out = '{"type":"testStart","test":{"id":"x","name":"a"}}\n$_failed';
      expect(_run(output: out).status, 'Killed');
    });
    test('timeout stays Timeout with failing output', () {
      expect(_run(output: _failed, shimTimedOut: true).status, 'Timeout');
    });
  });

  group('isCompileError', () {
    test('matches the front end position line', () {
      expect(isCompileError(_frontEnd), isTrue);
    });
    test('matches the Compilation failed banner', () {
      expect(isCompileError(_banner), isTrue);
    });
    test('ignores a runtime message containing Error:', () {
      expect(isCompileError(_runtime), isFalse);
    });
  });

  group('classify', () {
    test('a failing run with compile output is CompileError', () {
      expect(_status(output: _frontEnd), 'CompileError');
    });
    test('a passing run is Survived', () {
      expect(_status(exitCode: 0), 'Survived');
    });
    test('a restored file after the timeout is Timeout', () {
      expect(
        _status(stillApplied: false, elapsed: const Duration(seconds: 121)),
        'Timeout',
      );
    });
    test('a file restored before the timeout raced a normal finish', () {
      expect(
        _status(stillApplied: false, exitCode: 1, output: _failed),
        'Killed',
      );
      expect(_status(stillApplied: false, exitCode: 0), 'Survived');
    });
    test('a run the shim stopped at its own timeout is Timeout', () {
      expect(_status(shimTimedOut: true), 'Timeout');
      expect(_status(shimTimedOut: true, output: _frontEnd), 'Timeout');
    });
    test('with no known timeout a restored file is Timeout', () {
      expect(_status(stillApplied: false, timeout: null), 'Timeout');
    });
  });

  group('shim argv to classification', () {
    final fixture = File(
      'test/support/json_reporter_fail.jsonl',
    ).readAsStringSync();

    // The shim runs flutter with this argv and classifies what it prints; only
    // an argv ending in the json reporter yields the fixture's event stream.
    String reporterOf(List<String> argv) {
      var reporter = 'compact';
      for (var i = 0; i < argv.length; i++) {
        final a = argv[i];
        if (a == '-r' || a == '--reporter') {
          reporter = argv[++i];
        } else if (a.startsWith('--reporter=')) {
          reporter = a.substring('--reporter='.length);
        }
      }
      return reporter;
    }

    Classified runShimArgv(int exitCode) {
      final argv = flutterTestArgs(
        ['test', '--reporter=compact', '-x', 'slow'],
        ['test/a_test.dart'],
        {},
      );
      final output = reporterOf(argv) == 'json'
          ? fixture
          : '00:01 +0 -1: adds [E]\n';
      return _run(exitCode: exitCode, output: output, root: 'C:/ws/s0');
    }

    test('--reporter=compact before -r json still yields a Killed mutant', () {
      final r = runShimArgv(1);
      expect(r.status, 'Killed');
      expect(r.killedBy, ['test/a_test.dart: adds']);
    });
    test('a non-zero exit with no test events is RuntimeError', () {
      final r = _run(
        exitCode: 1,
        output: '{"success":false,"type":"done","time":5}\n',
        root: 'C:/ws/s0',
      );
      expect(r.status, 'RuntimeError');
      expect(r.killedBy, isEmpty);
    });
  });
}
