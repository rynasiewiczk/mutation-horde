import 'dart:convert';

/// flutter test's compile-failure output: its banner, or a `file.dart:L:C:
/// Error:` line from the front end. A runtime message containing `Error:`
/// has no such position prefix at the start of a line.
final _compileError = RegExp(
  r'Compilation failed|^\S[^\n]*\.dart:\d+:\d+: Error: ',
  multiLine: true,
);

bool isCompileError(String output) => _compileError.hasMatch(output);

/// A mutant's status and, when the status needs explaining, why.
typedef Classified = ({String status, String? reason});

final _infraSignature = RegExp(r'Unable to load asset');

/// Whether a json-reporter `error` event (a failing test's own error) reports
/// a missing asset. Matching only these events keeps a test that merely
/// prints the phrase from being taken for an infrastructure failure.
bool _infraInEvents(String jsonOutput) {
  for (final line in const LineSplitter().convert(jsonOutput)) {
    if (!line.startsWith('{')) continue;
    final Object? event;
    try {
      event = jsonDecode(line);
    } on FormatException {
      continue;
    }
    if (event is Map<String, dynamic> && event['type'] == 'error') {
      final error = event['error'];
      if (error is String && _infraSignature.hasMatch(error)) return true;
    }
  }
  return false;
}

/// Whether the `flutter test --reporter json` [output] shows a non-hidden
/// test that failed or errored. With [loadFailure] the test must be a
/// `loading <path>` step (the file failed to load); without it, a real test.
bool _sawFailedTest(String output, {required bool loadFailure}) {
  final names = <int, String>{};
  for (final line in const LineSplitter().convert(output)) {
    if (!line.startsWith('{')) continue;
    final Object? event;
    try {
      event = jsonDecode(line);
    } on FormatException {
      continue;
    }
    if (event is! Map<String, dynamic>) continue;
    if (event['type'] == 'testStart') {
      final test = event['test'];
      if (test is Map<String, dynamic>) {
        final id = test['id'];
        final name = test['name'];
        if (id is int) names[id] = name is String ? name : '';
      }
    } else if (event['type'] == 'testDone') {
      final result = event['result'];
      if (result != 'failure' && result != 'error') continue;
      if (event['hidden'] == true) continue;
      final isLoad = (names[event['testID']] ?? '').startsWith('loading ');
      if (isLoad == loadFailure) return true;
    }
  }
  return false;
}

String _tail(String output) {
  final lines = const LineSplitter().convert(output);
  return lines.sublist(lines.length > 20 ? lines.length - 20 : 0).join('\n');
}

/// The live status of one mutant's test run.
///
/// dart_mutant restores the file and moves on after its timeout without
/// waiting for the tests, so a restored file means Timeout only once the
/// run has lasted [timeout]; a file restored sooner raced a normal finish,
/// and the exit code decides. A run the shim itself stopped at the
/// per-mutant timeout ([shimTimedOut]) is Timeout whatever its output.
///
/// A non-zero exit is Killed only when the json reporter shows a test that
/// failed or errored; anything else (no test events, a missing asset) is
/// RuntimeError carrying the last 20 output lines.
Classified classifyRun({
  required bool stillApplied,
  required Duration elapsed,
  required Duration? timeout,
  required int exitCode,
  required String output,
  String? stdoutOnly,
  bool shimTimedOut = false,
}) {
  final events = stdoutOnly ?? output;
  if (shimTimedOut) return (status: 'Timeout', reason: null);
  if (!stillApplied && (timeout == null || elapsed >= timeout)) {
    return (status: 'Timeout', reason: null);
  }
  if (exitCode == 0) return (status: 'Survived', reason: null);
  if (isCompileError(output)) return (status: 'CompileError', reason: null);
  if (!_infraInEvents(events)) {
    if (_sawFailedTest(events, loadFailure: false)) {
      return (status: 'Killed', reason: null);
    }
    if (_sawFailedTest(events, loadFailure: true)) {
      return (
        status: 'Killed',
        reason: 'the test file failed to load with the mutant applied',
      );
    }
  }
  return (status: 'RuntimeError', reason: _tail(output));
}

String classify({
  required bool stillApplied,
  required Duration elapsed,
  required Duration? timeout,
  required int exitCode,
  required String output,
  bool shimTimedOut = false,
}) => classifyRun(
  stillApplied: stillApplied,
  elapsed: elapsed,
  timeout: timeout,
  exitCode: exitCode,
  output: output,
  shimTimedOut: shimTimedOut,
).status;
