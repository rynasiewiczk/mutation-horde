import 'dart:convert';
import 'dart:io';

import 'report_merge.dart';

/// The adapter protocol version the `runFinished` event is written for.
const protocolVersion = 2;

/// The `runFinished` event. A run is partial when any file failed or any
/// shard had a red baseline or was retired: it did not test everything it
/// claims, so the controller must not store it as a full run.
/// `failedFiles` in the report stays as the per-file detail.
Map<String, Object?> runFinishedEvent({
  required String report,
  required int failedFiles,
  required List<int> failedShards,
  String? error,
  Map<int, String> baselineErrors = const {},
  List<String> extraPartialReasons = const [],
}) {
  final shards = failedShards.toSet().toList()..sort();
  final reasons = [
    if (failedFiles > 0)
      '$failedFiles ${failedFiles == 1 ? 'file' : 'files'} failed',
    if (shards.isNotEmpty) 'shard ${shards.join(',')} failed or retired',
    for (final e in baselineErrors.entries)
      'shard ${e.key} baseline threw: ${e.value}',
    ...extraPartialReasons,
  ];
  return {
    'type': 'runFinished',
    'protocolVersion': protocolVersion,
    'report': report,
    if (error != null) 'error': error,
    'partial': reasons.isNotEmpty,
    if (reasons.isNotEmpty) 'partialReason': reasons.join('; '),
  };
}

/// Ends a run that produced no merged report: every target file is written
/// as failed with [outcome], one [history] row, and one `runFinished` event
/// carrying the error. The event is appended even when the report or history
/// write throws, so a live consumer never waits for nothing.
void writeFailedRun({
  required List<String> files,
  required String outcome,
  required File report,
  required String events,
  required void Function(Map<String, dynamic> merged, String outcome) history,
}) {
  final merged = mergeReports([
    for (final f in files)
      FileOutcome(shardRoot: '', file: f, failure: outcome),
  ]);
  try {
    report.parent.createSync(recursive: true);
    report.writeAsStringSync(
      const JsonEncoder.withIndent('  ').convert(merged),
    );
    history(merged, outcome);
  } finally {
    final event = runFinishedEvent(
      report: report.path,
      failedFiles: files.length,
      failedShards: const [],
      error: outcome,
    );
    event['partial'] = true;
    event['partialReason'] =
        '${event['partialReason'] ?? 'run failed'}: $outcome';
    File(
      events,
    ).writeAsStringSync('${jsonEncode(event)}\n', mode: FileMode.append);
  }
}
