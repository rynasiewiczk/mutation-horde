/// flutter test's compile-failure output: its banner, or a `file.dart:L:C:
/// Error:` line from the front end. A runtime message containing `Error:`
/// has no such position prefix at the start of a line.
final _compileError = RegExp(
  r'Compilation failed|^\S[^\n]*\.dart:\d+:\d+: Error: ',
  multiLine: true,
);

bool isCompileError(String output) => _compileError.hasMatch(output);

/// The live status of one mutant's test run.
///
/// dart_mutant restores the file and moves on after its timeout without
/// waiting for the tests, so a restored file means Timeout only once the
/// run has lasted [timeout]; a file restored sooner raced a normal finish,
/// and the exit code decides. A run the shim itself stopped at the
/// per-mutant timeout ([shimTimedOut]) is Timeout whatever its output.
String classify({
  required bool stillApplied,
  required Duration elapsed,
  required Duration? timeout,
  required int exitCode,
  required String output,
  bool shimTimedOut = false,
}) {
  if (shimTimedOut) return 'Timeout';
  if (!stillApplied && (timeout == null || elapsed >= timeout)) {
    return 'Timeout';
  }
  if (exitCode == 0) return 'Survived';
  return isCompileError(output) ? 'CompileError' : 'Killed';
}
