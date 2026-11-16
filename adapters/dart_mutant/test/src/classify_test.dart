import 'dart:convert';

import 'package:test/test.dart';

import '../../lib/src/classify.dart';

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

Classified _run({
  int exitCode = 1,
  String output = '',
  bool shimTimedOut = false,
}) => classifyRun(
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
}
