class Proc {
  Proc(this.pid, this.parentPid, this.name, this.created);

  final int pid;
  final int parentPid;
  final String name;
  final DateTime created;
}

/// dart_mutant kills only the shim on a per-mutant timeout. The flutter tool
/// under it dies too, but its flutter_tester runs on with no living ancestor
/// and (on Windows) holds native DLLs open, so `taskkill /T` cannot reach it.
/// These are the pids to kill before the next mutant: flutter_tester processes
/// started after the run's [baseline] whose parent is gone.
List<int> orphans(List<Proc> all, DateTime baseline) {
  final alive = {for (final p in all) p.pid};
  return [
    for (final p in all)
      if ((p.name == 'flutter_tester.exe' || p.name == 'flutter_tester') &&
          !alive.contains(p.parentPid) &&
          p.created.isAfter(baseline))
        p.pid,
  ];
}
