/// One shard as the queue sees it.
abstract interface class ShardWorker {
  /// Runs the shard's green baseline; false when it is red.
  Future<bool> baseline();

  /// Mutates and tests one target file and returns its reconciled report;
  /// throws when the shard fails on it.
  Future<Map<String, dynamic>> run(String file);
}

class QueueResult {
  QueueResult(
    this.done,
    this.failed,
    this.notRun,
    this.redBaselines,
    this.aborted, {
    this.reports = const {},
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
}

/// Runs every worker's baseline, then lets each worker take the next file
/// from one shared queue until it is empty, so a fast shard never waits on a
/// slow one. Any red baseline fails the run before a mutant starts. A failed
/// file is recorded; with [abortOnFailure] no further file is handed out.
Future<QueueResult> runFileQueue(
  List<String> files,
  List<ShardWorker> workers, {
  bool abortOnFailure = false,
}) async {
  final green = await Future.wait([for (final w in workers) w.baseline()]);
  final red = [
    for (var k = 0; k < workers.length; k++)
      if (!green[k]) k,
  ];
  if (red.isNotEmpty) return QueueResult({}, {}, [...files], red, false);

  var next = 0;
  var aborted = false;
  final done = <String, int>{};
  final failed = <String, String>{};
  final reports = <String, Map<String, dynamic>>{};
  Future<void> loop(int k) async {
    while (!aborted && next < files.length) {
      final file = files[next++];
      try {
        reports[file] = await workers[k].run(file);
        done[file] = k;
      } catch (e) {
        failed[file] = 'shard $k: $e';
        if (abortOnFailure) aborted = true;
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
  );
}
