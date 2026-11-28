import 'dart:io';

/// One shard as the queue sees it.
abstract interface class ShardWorker {
  /// Runs the shard's green baseline; false when it is red.
  Future<bool> baseline();

  /// Mutates and tests one target file and returns its reconciled report;
  /// throws when the shard fails on it.
  Future<Map<String, dynamic>> run(String file);

  /// Restores the shard to the real tree after a failed [run] (a killed
  /// dart_mutant can leave a mutant in its source); false when it cannot, and
  /// the worker is retired rather than testing later files against a stray
  /// mutant.
  Future<bool> recover();
}

class QueueResult {
  QueueResult(
    this.done,
    this.failed,
    this.notRun,
    this.redBaselines,
    this.aborted, {
    this.reports = const {},
    this.retired = const [],
    this.baselineErrors = const {},
  });

  /// File -> index of the worker that finished it.
  final Map<String, int> done;

  /// File -> why its worker failed on it.
  final Map<String, String> failed;

  /// Files never handed to a worker (red baseline or abort).
  final List<String> notRun;

  /// Indexes of workers whose baseline was red; non-empty means no mutant ran.
  final List<int> redBaselines;
  final bool aborted;

  /// File -> the report its worker returned, for every file in [done].
  final Map<String, Map<String, dynamic>> reports;

  /// Indexes of workers retired because they could not recover.
  final List<int> retired;

  /// Shard index -> the exception message of a baseline that threw (a baseline
  /// that returned false has no entry).
  final Map<int, String> baselineErrors;
}

/// Runs every worker's baseline, then lets each worker take the next file
/// from one shared queue until it is empty, so a fast shard never waits on a
/// slow one. Any red baseline fails the run before a mutant starts. A failed
/// file is recorded and its worker recovered, or retired when recovery
/// fails; with [abortOnFailure] no further file is handed out, and files
/// already in flight are still recorded. A baseline that throws counts as
/// red.
Future<QueueResult> runFileQueue(
  List<String> files,
  List<ShardWorker> workers, {
  bool abortOnFailure = false,
  StringSink? errSink,
}) async {
  final sink = errSink ?? stderr;
  final baselineErrors = <int, String>{};
  Future<bool> safeBaseline(int k) async {
    try {
      return await workers[k].baseline();
    } catch (e, st) {
      baselineErrors[k] = '$e';
      sink.writeln('adapter: shard $k baseline threw: $e\n$st');
      return false;
    }
  }

  final green = await Future.wait([
    for (var k = 0; k < workers.length; k++) safeBaseline(k),
  ]);
  final red = [
    for (var k = 0; k < workers.length; k++)
      if (!green[k]) k,
  ];
  if (red.isNotEmpty)
    return QueueResult(
      {},
      {},
      [...files],
      red,
      false,
      baselineErrors: baselineErrors,
    );

  var next = 0;
  var aborted = false;
  final done = <String, int>{};
  final failed = <String, String>{};
  final reports = <String, Map<String, dynamic>>{};
  final retired = <int>[];
  Future<void> loop(int k) async {
    while (!aborted && next < files.length) {
      final file = files[next++];
      try {
        reports[file] = await workers[k].run(file);
        done[file] = k;
      } catch (e) {
        failed[file] = 'shard $k: $e';
        if (abortOnFailure) aborted = true;
        var healthy = false;
        try {
          healthy = await workers[k].recover();
        } catch (_) {}
        if (!healthy) {
          retired.add(k);
          return;
        }
      }
    }
  }

  await Future.wait([for (var k = 0; k < workers.length; k++) loop(k)]);
  return QueueResult(
    done,
    failed,
    files.sublist(next),
    const [],
    aborted,
    reports: reports,
    retired: retired..sort(),
  );
}
