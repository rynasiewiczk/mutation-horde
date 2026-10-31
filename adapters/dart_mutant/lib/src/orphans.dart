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
///
/// A parent pid held by a process started after the child is a reused pid
/// (common on Windows), so the real parent is gone.
List<int> orphans(List<Proc> all, DateTime baseline) {
  final byPid = {for (final p in all) p.pid: p};
  return [
    for (final p in all)
      if ((p.name == 'flutter_tester.exe' || p.name == 'flutter_tester') &&
          p.created.isAfter(baseline) &&
          !(byPid[p.parentPid]?.created.isAfter(p.created) == false))
        p.pid,
  ];
}

/// Parses `pid parentPid createdIso name...` lines; a line that does not
/// parse (a header, a process with no creation date) is skipped, never thrown.
List<Proc> parseProcs(String listing) => [
  for (final line in listing.split('\n'))
    if (line.trim().split(RegExp(r'\s+')) case [
      final pid,
      final parent,
      final created,
      final first,
      ...final rest,
    ])
      if ((int.tryParse(pid), int.tryParse(parent), DateTime.tryParse(created))
          case (final int p, final int pp, final DateTime c))
        Proc(p, pp, [first, ...rest].join(' '), c),
];
