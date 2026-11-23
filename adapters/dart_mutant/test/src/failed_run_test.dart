import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

import '../../lib/src/failed_run.dart';

void main() {
  runFinishedTests();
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
      'protocolVersion': 2,
      'report': report.path,
      'error': 'cancelled',
      'partial': true,
      'partialReason': '2 files failed: cancelled',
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

void runFinishedTests() {
  group('runFinishedEvent', () {
    test('all files ok is not partial and has no reason', () {
      final e = runFinishedEvent(
        report: 'r.json',
        failedFiles: 0,
        failedShards: const [],
      );
      expect(e['partial'], isFalse);
      expect(e['protocolVersion'], 2);
      expect(e['type'], 'runFinished');
      expect(e.containsKey('partialReason'), isFalse);
    });

    test('an extra reason alone makes the run partial and is named', () {
      final e = runFinishedEvent(
        report: 'r.json',
        failedFiles: 0,
        failedShards: const [],
        extraPartialReasons: const ['mutation-ignore.json is malformed'],
      );
      expect(e['partial'], isTrue);
      expect(e['partialReason'], 'mutation-ignore.json is malformed');
    });

    test('one failed file is partial and the reason names the count', () {
      final e = runFinishedEvent(
        report: 'r.json',
        failedFiles: 1,
        failedShards: const [],
      );
      expect(e['partial'], isTrue);
      expect(e['partialReason'], contains('1 file'));
    });

    test('a red baseline or retired shard is partial and names the shards', () {
      final e = runFinishedEvent(
        report: 'r.json',
        failedFiles: 0,
        failedShards: const [2, 0, 2],
      );
      expect(e['partial'], isTrue);
      expect(e['partialReason'], contains('0,2'));
    });

    test('a baseline exception reaches the partialReason', () {
      final e = runFinishedEvent(
        report: 'r.json',
        failedFiles: 0,
        failedShards: const [1],
        baselineErrors: const {1: 'no flutter'},
      );
      expect(
        e['partialReason'],
        contains('shard 1 baseline threw: no flutter'),
      );
    });
  });
}
