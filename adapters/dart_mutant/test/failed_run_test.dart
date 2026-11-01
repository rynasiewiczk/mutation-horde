import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/failed_run.dart';

void main() {
  late Directory tmp;
  setUp(() => tmp = Directory.systemTemp.createTempSync('failed_run_'));
  tearDown(() => tmp.deleteSync(recursive: true));

  test('writes a report with every file failed, one history row and one '
      'runFinished carrying the error', () {
    final report = File('${tmp.path}/out/report.json');
    final events = '${tmp.path}/events.jsonl';
    final rows = <String>[];

    writeFailedRun(
      files: ['lib/a.dart', 'lib/b.dart'],
      outcome: 'cancelled',
      report: report,
      events: events,
      history: (merged, outcome) => rows.add(outcome),
    );

    final merged = jsonDecode(report.readAsStringSync()) as Map;
    expect(merged['failedFiles'], {
      'lib/a.dart': 'cancelled',
      'lib/b.dart': 'cancelled',
    });
    expect(merged['metrics']['partial'], isTrue);
    expect(rows, ['cancelled']);
    final lines = File(events).readAsLinesSync();
    expect(lines, hasLength(1));
    expect(jsonDecode(lines.single), {
      'type': 'runFinished',
      'report': report.path,
      'error': 'cancelled',
    });
  });

  test('a failing history write still emits runFinished', () {
    final events = '${tmp.path}/events.jsonl';
    expect(
      () => writeFailedRun(
        files: ['lib/a.dart'],
        outcome: 'failed:shards: boom',
        report: File('${tmp.path}/report.json'),
        events: events,
        history: (_, _) => throw StateError('disk full'),
      ),
      throwsStateError,
    );
    expect(
      jsonDecode(File(events).readAsLinesSync().single)['error'],
      'failed:shards: boom',
    );
  });
}
