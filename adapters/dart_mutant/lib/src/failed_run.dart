import 'dart:convert';
import 'dart:io';

import 'report_merge.dart';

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
    File(events).writeAsStringSync(
      '${jsonEncode({'type': 'runFinished', 'report': report.path, 'error': outcome})}\n',
      mode: FileMode.append,
    );
  }
}
