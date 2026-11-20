// Applies one mutant to a source text and tests it in place.
import 'dart:convert';
import 'dart:io';

import 'classify.dart';
import 'diff.dart' show Edit;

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

/// Puts back the file a crashed run left mutated, from its backup. Returns
/// whether a backup was found. Safe to call when there is none.
bool recoverBackup(String filePath) {
  final backup = File(backupPathOf(filePath));
  if (!backup.existsSync()) return false;
  File(filePath).writeAsBytesSync(backup.readAsBytesSync(), flush: true);
  backup.deleteSync();
  return true;
}

/// Tests [edit] (whose [Edit.original] is the text its span must hold) in
/// the file at [filePath] with the [tests] and returns its `mutantTested`
/// event.
///
/// The file is backed up beside itself, mutated, and restored byte for byte
/// in a `finally`; a backup left by a crashed run is restored first.
/// [run] runs the tests. A Survived result carries the number of tests
/// selected, since it says less than a whole-suite Survived.
Future<Map<String, Object?>> runSingleMutant({
  required Edit edit,
  required String filePath,
  required List<String> tests,
  required Future<TestRun> Function(List<String> tests) run,
  required void Function(Map<String, Object?> event) emit,
  Duration? timeout,
}) async {
  if (tests.isEmpty) {
    throw const FormatException(
      'the mutant has no coveredBy tests, nothing to run '
      '(never falls back to the whole suite)',
    );
  }
  recoverBackup(filePath);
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
  final started = DateTime.now();
  final TestRun result;
  File(backupPathOf(filePath)).writeAsBytesSync(bytes, flush: true);
  try {
    file.writeAsBytesSync(utf8.encode(mutated), flush: true);
    result = await run(tests);
  } finally {
    recoverBackup(filePath);
  }
  final classified = classifyRun(
    stillApplied: true,
    elapsed: DateTime.now().difference(started),
    timeout: timeout,
    exitCode: result.exitCode,
    output: result.output,
    stdoutOnly: result.stdoutOnly,
    shimTimedOut: result.timedOut,
  );
  final reason =
      classified.reason ??
      (classified.status == 'Survived'
          ? 'not killed by the ${tests.length} tests selected'
          : null);
  final mutant = {
    ...edit.mutant(text, classified.status),
    if (reason != null) 'statusReason': reason,
  };
  final event = {'type': 'mutantTested', 'file': edit.file, 'mutant': mutant};
  emit(event);
  return event;
}
