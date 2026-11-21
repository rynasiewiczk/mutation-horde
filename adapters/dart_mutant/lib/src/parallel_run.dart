import 'dart:async';
import 'dart:io';

import 'event_merge.dart';
import 'file_queue.dart';
import 'flaky.dart' show TestRegistry;
import 'report_merge.dart';

/// A finished parallel run: the queue's bookkeeping and the merged report.
/// [finish] drains the shard event files and emits the single `runFinished`;
/// call it after the report is written, so the line can point at it.
class ParallelRun {
  ParallelRun(this.queue, this.report, this._merge);

  final QueueResult queue;
  final Map<String, dynamic> report;
  final EventMerge _merge;

  void finish(String runFinishedLine, {List<String> warnings = const []}) =>
      _merge.finish(runFinishedLine, warnings: warnings);
}

/// Drives [workers] (one per shard, indexed like [shardPackageRoots] and
/// [eventPaths]) over [files] through one shared queue, forwarding every
/// shard's live events to [forward] as they arrive, then merges the per-file
/// reports into one keyed by package-relative paths.
Future<ParallelRun> runParallel({
  required List<String> files,
  required List<String> shardPackageRoots,
  required List<String> eventPaths,
  required List<ShardWorker> workers,
  required void Function(String line) forward,
  Map<String, Object> head = defaultReportHead,
  List<String> tests = const [],
  TestRegistry? testIds,
  bool abortOnFailure = false,
  Duration pumpEvery = const Duration(milliseconds: 250),
}) async {
  final merge = EventMerge(eventPaths, forward, shardRoots: shardPackageRoots);
  final timer = Timer.periodic(pumpEvery, (_) => merge.pump());
  final QueueResult queue;
  try {
    queue = await runFileQueue(files, workers, abortOnFailure: abortOnFailure);
  } finally {
    timer.cancel();
  }
  merge.pump();
  final report = mergeReports(
    outcomesOf(queue, shardPackageRoots),
    head: head,
    tests: tests,
    testIds: testIds?.ids ?? const [],
    testsComplete: testIds?.complete ?? true,
  );
  return ParallelRun(queue, report, merge);
}

/// Physical core count, which the per-shard test concurrency is split
/// over: hyperthreads add little to `flutter test` throughput. Falls back
/// to [logical] when the platform query fails or cannot be parsed.
int physicalCores({
  String? os,
  String Function(List<String> argv)? query,
  int? logical,
}) {
  os ??= Platform.operatingSystem;
  logical ??= Platform.numberOfProcessors;
  query ??= (argv) =>
      Process.runSync(argv.first, argv.sublist(1)).stdout as String;
  try {
    switch (os) {
      case 'windows':
        return _lastInt(
              query([
                'powershell.exe',
                '-NoProfile',
                '-Command',
                '(Get-CimInstance Win32_Processor | '
                    'Measure-Object NumberOfCores -Sum).Sum',
              ]),
            ) ??
            logical;
      case 'linux':
        final cores = {
          for (final line in query(['lscpu', '-p=Core,Socket']).split('\n'))
            if (line.trim().isNotEmpty && !line.startsWith('#')) line.trim(),
        };
        return cores.isEmpty ? logical : cores.length;
      case 'macos':
        return _lastInt(query(['sysctl', '-n', 'hw.physicalcpu'])) ?? logical;
    }
  } on Exception {
    return logical;
  }
  return logical;
}

int? _lastInt(String text) {
  int? last;
  for (final line in text.split('\n')) {
    last = int.tryParse(line.trim()) ?? last;
  }
  return last != null && last > 0 ? last : null;
}
