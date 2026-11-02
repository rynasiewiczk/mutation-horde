import 'package:test/test.dart';

import '../lib/src/classify.dart';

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

void main() {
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
    test('a failing run whose output mentions Error: is Killed', () {
      expect(_status(output: _runtime), 'Killed');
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
      expect(_status(stillApplied: false, exitCode: 1), 'Killed');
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
