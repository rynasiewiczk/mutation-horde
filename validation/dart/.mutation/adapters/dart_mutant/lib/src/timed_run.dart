import 'dart:async';

/// Waits for a test run's [exitCode]; past [limit] it kills the run's tree
/// via [kill] and reports it timed out. dart_mutant's own `-t` stays at the
/// configured ceiling because it also bounds dart_mutant's baseline check,
/// so the shim enforces the shorter per-mutant timeout here.
Future<({int exitCode, bool timedOut})> timedRun({
  required int pid,
  required Future<int> exitCode,
  required Duration? limit,
  required Future<void> Function(int pid) kill,
}) async {
  var timedOut = false;
  final timer = limit == null
      ? null
      : Timer(limit, () {
          timedOut = true;
          kill(pid);
        });
  final code = await exitCode;
  timer?.cancel();
  return (exitCode: code, timedOut: timedOut);
}

/// One tab-separated line of the shim's timings sidecar: which run, how long
/// it took, its limit and its status, so a Timeout can be told apart from a
/// load spike after the fact.
String timingLine({
  required String id,
  required Duration elapsed,
  required Duration? limit,
  required String status,
}) => [
  id,
  '${elapsed.inMilliseconds}',
  limit == null ? '-' : '${limit.inMilliseconds}',
  status,
].join('\t');
