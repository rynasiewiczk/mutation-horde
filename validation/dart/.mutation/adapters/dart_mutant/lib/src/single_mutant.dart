// Applies one mutant to a source text and tests it in place.
import 'dart:convert';
import 'dart:io';

import 'classify.dart';
import 'dart_mutant_worker.dart' show parseTestOutcomes;
import 'diff.dart' show Edit;
import 'flaky.dart' show baselineExitCode, flakyKillReason;
import 'mutant_timeout.dart';

/// A mutant's span in a source file.
///
/// [start] and [end] are UTF-16 code unit offsets (Dart string indices) into
/// the text with any leading byte order mark removed; `\r\n` counts as two
/// units. [original] is the text the span must still hold.
class MutantLocation {
  const MutantLocation({
    required this.start,
    required this.end,
    required this.original,
  });

  final int start;
  final int end;
  final String original;
}

/// Thrown when a mutant cannot be applied to the given source.
class MutantApplyException implements Exception {
  const MutantApplyException(this.message);

  final String message;

  @override
  String toString() => 'MutantApplyException: $message';
}

const _bom = '﻿';

/// Returns [source] with [location]'s span replaced by [replacement].
///
/// A leading BOM is preserved and not counted in the offsets. Throws
/// [MutantApplyException] when the span is out of range or the text there is
/// not [MutantLocation.original]; nothing is applied in either case.
String applyMutant(String source, MutantLocation location, String replacement) {
  final hasBom = source.startsWith(_bom);
  final text = hasBom ? source.substring(1) : source;
  final MutantLocation(:start, :end) = location;
  if (start < 0 || end < start || end > text.length) {
    throw MutantApplyException(
      'location $start-$end is out of range for a source of '
      '${text.length} UTF-16 code units',
    );
  }
  if (text.substring(start, end) != location.original) {
    throw const MutantApplyException('source changed since run');
  }
  final mutated = text.substring(0, start) + replacement + text.substring(end);
  return hasBom ? '$_bom$mutated' : mutated;
}

/// The outcome of one test run: what [runSingleMutant] needs to classify it.
typedef TestRun = ({
  int exitCode,
  String output,
  String stdoutOnly,
  bool timedOut,
});

/// Where the pre-mutation bytes of [filePath] are kept while a mutant is
/// applied.
String backupPathOf(String filePath) => '$filePath.mutant-backup';

String _appliedPathOf(String filePath) => '${backupPathOf(filePath)}.applied';

String _tmpPathOf(String path) => '$path.tmp';

/// Writes [bytes] to [path] so that a kill leaves either nothing or all of
/// them there: a truncated backup would later be restored over the source.
void _writeWhole(String path, List<int> bytes) {
  final tmp = File(_tmpPathOf(path));
  tmp.writeAsBytesSync(bytes, flush: true);
  tmp.renameSync(path);
}

void _deleteIfExists(String path) {
  try {
    File(path).deleteSync();
  } on FileSystemException {
    // Already gone: a cancel and the run's own cleanup can race.
  }
}

/// Puts back the file a crashed run left mutated, from its backup. Returns
/// whether the file was restored. Safe to call when there is no backup.
///
/// With [onlyIfApplied] (a backup found at start, whose writer is gone) the
/// file is restored only while it still holds the mutated bytes the run
/// recorded: a source edited since is the user's and is kept. Without it
/// (this process's own cleanup) the backup always wins.
bool recoverBackup(String filePath, {bool onlyIfApplied = false}) {
  final backup = File(backupPathOf(filePath));
  final applied = File(_appliedPathOf(filePath));
  // A backup still being written when the run was killed.
  _deleteIfExists(_tmpPathOf(backup.path));
  _deleteIfExists(_tmpPathOf(applied.path));
  var restored = false;
  if (backup.existsSync()) {
    final file = File(filePath);
    final stillMutated =
        applied.existsSync() &&
        file.existsSync() &&
        _sameBytes(file.readAsBytesSync(), applied.readAsBytesSync());
    if (!onlyIfApplied || stillMutated) {
      file.writeAsBytesSync(backup.readAsBytesSync(), flush: true);
      restored = true;
    }
  }
  _deleteIfExists(backup.path);
  _deleteIfExists(applied.path);
  return restored;
}

bool _sameBytes(List<int> a, List<int> b) {
  if (a.length != b.length) return false;
  for (var i = 0; i < a.length; i++) {
    if (a[i] != b[i]) return false;
  }
  return true;
}

/// Tests [edit] (whose [Edit.original] is the text its span must hold) in
/// the file at [filePath] with the [tests] and returns its `mutantTested`
/// event.
///
/// The selected tests run unmutated first, bounded by [timeout]. When any
/// fails (other than only tests in [flaky]) the result is a RuntimeError with
/// statusReason `baseline red` and the mutant is never applied. The mutant's
/// own limit is [mutantTimeout] of that baseline's wall time, capped by
/// [timeout]; [now] is the clock for it.
///
/// The file is backed up beside itself, mutated, and restored byte for byte
/// in a `finally`; a backup left by a crashed run is restored first, unless
/// the source was edited since.
///
/// [run] runs the tests under the limit it is given. A Survived result carries
/// the number of tests selected, since it says less than a whole-suite
/// Survived. A Killed result carries the failing test ids in `killedBy`, their
/// suite paths made relative to [root].
Future<Map<String, Object?>> runSingleMutant({
  required Edit edit,
  required String filePath,
  required List<String> tests,
  required Future<TestRun> Function(List<String> tests, Duration? limit) run,
  required void Function(Map<String, Object?> event) emit,
  Duration? timeout,
  String? root,
  Set<String> flaky = const {},
  DateTime Function() now = DateTime.now,
}) async {
  if (tests.isEmpty) {
    throw const FormatException(
      'the mutant has no coveredBy tests, nothing to run '
      '(never falls back to the whole suite)',
    );
  }
  recoverBackup(filePath, onlyIfApplied: true);
  final file = File(filePath);
  final bytes = file.readAsBytesSync();
  final source = utf8.decode(bytes);
  final text = source.startsWith(_bom) ? source.substring(1) : source;
  final mutated = applyMutant(
    source,
    MutantLocation(start: edit.start, end: edit.end, original: edit.original),
    edit.replacement,
  );
  emit({'type': 'mutantStarted', 'id': edit.id});
  final baselineStarted = now();
  final baseline = await run(tests, timeout);
  final baselineElapsed = now().difference(baselineStarted);
  final baselineCode = baseline.timedOut
      ? 1
      : baselineExitCode(
          baseline.exitCode,
          parseTestOutcomes(baseline.stdoutOnly, root: root),
          flaky,
        );
  if (baselineCode != 0) {
    final event = {
      'type': 'mutantTested',
      'file': edit.file,
      'mutant': {
        ...edit.mutant(text, 'RuntimeError'),
        'statusReason': 'baseline red',
      },
    };
    emit(event);
    return event;
  }
  final limit = timeout == null
      ? null
      : mutantTimeout(baseline: baselineElapsed, ceiling: timeout);
  final started = now();
  final TestRun result;
  final mutatedBytes = utf8.encode(mutated);
  try {
    _writeWhole(backupPathOf(filePath), bytes);
    _writeWhole(_appliedPathOf(filePath), mutatedBytes);
    file.writeAsBytesSync(mutatedBytes, flush: true);
    result = await run(tests, limit);
  } finally {
    recoverBackup(filePath);
  }
  final classified = classifyRun(
    stillApplied: true,
    elapsed: now().difference(started),
    timeout: limit,
    exitCode: result.exitCode,
    output: result.output,
    stdoutOnly: result.stdoutOnly,
    shimTimedOut: result.timedOut,
    root: root,
  );
  final reason =
      classified.reason ??
      flakyKillReason(classified.status, classified.killedBy, flaky) ??
      (classified.status == 'Survived'
          ? 'not killed by the ${tests.length} tests selected'
          : null);
  final mutant = {
    ...edit.mutant(text, classified.status),
    if (reason != null) 'statusReason': reason,
    if (classified.killedBy.isNotEmpty) 'killedBy': classified.killedBy,
  };
  final event = {'type': 'mutantTested', 'file': edit.file, 'mutant': mutant};
  emit(event);
  return event;
}

/// The report mutant for a `mutantTested` [event]: the event's mutant, with
/// `killedBy` naming the failing tests when it was Killed. `coveredBy` is
/// omitted: the tests run were selected, not shown to cover the mutant.
Map<String, Object?> reportMutant(Map<String, Object?> event) =>
    event['mutant']! as Map<String, Object?>;
