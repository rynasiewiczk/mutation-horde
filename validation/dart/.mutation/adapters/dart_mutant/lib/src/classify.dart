import 'dart:convert';

import 'flaky.dart' show relativeTestId;

/// flutter test's compile-failure output: its banner, or a `file.dart:L:C:
/// Error:` line from the front end. A runtime message containing `Error:`
/// has no such position prefix at the start of a line.
final _compileError = RegExp(
  r'Compilation failed|^\S[^\n]*\.dart:\d+:\d+: Error: ',
  multiLine: true,
);

bool isCompileError(String output) => _compileError.hasMatch(output);

/// A mutant's status and, when the status needs explaining, why. [killedBy]
/// names the failing tests (`<root-relative suite>: <name>`) of a Killed run.
typedef Classified = ({String status, String? reason, List<String> killedBy});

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

/// The ids (`<suite path>: <name>`, suite root-relative when [root] is given)
/// of the non-hidden tests the `flutter test --reporter json` [output] shows
/// failed or errored, in first-failure order without duplicates. With
/// [loadFailure] the tests must be `loading <path>` steps (the file failed to
/// load); without it, real tests.
List<String> _failedTests(
  String output, {
  required bool loadFailure,
  String? root,
}) {
  final suites = <int, String>{};
  final names = <int, String>{};
  final ids = <int, String>{};
  final failed = <String>{};
  for (final line in const LineSplitter().convert(output)) {
    if (!line.startsWith('{')) continue;
    final Object? event;
    try {
      event = jsonDecode(line);
    } on FormatException {
      continue;
    }
    if (event is! Map<String, dynamic>) continue;
    if (event['type'] == 'suite') {
      final suite = event['suite'];
      if (suite is Map<String, dynamic> &&
          suite['id'] is int &&
          suite['path'] is String) {
        suites[suite['id'] as int] = suite['path'] as String;
      }
    } else if (event['type'] == 'testStart') {
      final test = event['test'];
      if (test is Map<String, dynamic>) {
        final id = test['id'];
        final name = test['name'];
        if (id is int) {
          final n = name is String ? name : '';
          names[id] = n;
          final suite = suites[test['suiteID']];
          final full = suite == null ? n : '$suite: $n';
          ids[id] = root == null ? full : relativeTestId(full, root);
        }
      }
    } else if (event['type'] == 'testDone') {
      final result = event['result'];
      if (result != 'failure' && result != 'error') continue;
      if (event['hidden'] == true) continue;
      final isLoad = (names[event['testID']] ?? '').startsWith('loading ');
      final id = ids[event['testID']];
      if (isLoad == loadFailure && id != null) failed.add(id);
    }
  }
  return failed.toList();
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
/// RuntimeError carrying the last 20 output lines. A Killed run names the
/// failing tests in `killedBy`, their suite paths made relative to [root].
Classified classifyRun({
  required bool stillApplied,
  required Duration elapsed,
  required Duration? timeout,
  required int exitCode,
  required String output,
  String? stdoutOnly,
  bool shimTimedOut = false,
  String? root,
}) {
  final events = stdoutOnly ?? output;
  if (shimTimedOut)
    return (status: 'Timeout', reason: null, killedBy: const []);
  if (!stillApplied && (timeout == null || elapsed >= timeout)) {
    return (status: 'Timeout', reason: null, killedBy: const []);
  }
  if (exitCode == 0)
    return (status: 'Survived', reason: null, killedBy: const []);
  if (isCompileError(output))
    return (status: 'CompileError', reason: null, killedBy: const []);
  if (!_infraInEvents(events)) {
    final failing = _failedTests(events, loadFailure: false, root: root);
    if (failing.isNotEmpty) {
      return (status: 'Killed', reason: null, killedBy: failing);
    }
    if (_failedTests(events, loadFailure: true).isNotEmpty) {
      return (
        status: 'Killed',
        reason: 'the test file failed to load with the mutant applied',
        killedBy: const [],
      );
    }
  }
  return (status: 'RuntimeError', reason: _tail(output), killedBy: const []);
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
