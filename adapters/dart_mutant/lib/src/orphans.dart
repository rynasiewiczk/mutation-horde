import 'dart:io';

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

/// Every pid under [root] in [parentOf] (pid -> parent pid), deepest first,
/// so killing in order never lets a child be reparented out of reach.
List<int> descendants(int root, Map<int, int> parentOf) {
  final children = <int, List<int>>{};
  parentOf.forEach((pid, parent) {
    if (pid != parent) (children[parent] ??= []).add(pid);
  });
  final out = <int>[];
  void walk(int pid) {
    for (final c in children[pid] ?? const <int>[]) {
      if (out.contains(c) || c == root) continue;
      walk(c);
      out.add(c);
    }
  }

  walk(root);
  return out;
}

/// Parses `ps -A -o pid=,ppid=` output into pid -> parent pid.
Map<int, int> parsePpids(String listing) => {
  for (final line in listing.split('\n'))
    if (line.trim().split(RegExp(r'\s+')) case [final pid, final parent])
      if ((int.tryParse(pid), int.tryParse(parent)) case (
        final int p,
        final int pp,
      ))
        p: pp,
};

/// Kills flutter_tester processes orphaned since [baseline]. Windows only:
/// the orphans and the DLL locks they hold were seen there.
void killOrphans(DateTime baseline, {String who = 'adapter'}) {
  if (!Platform.isWindows) return;
  final r = Process.runSync('powershell.exe', [
    '-NoProfile',
    '-Command',
    'Get-CimInstance Win32_Process | ForEach-Object { '
        '"{0} {1} {2} {3}" -f \$_.ProcessId, \$_.ParentProcessId, '
        '\$_.CreationDate.ToUniversalTime().ToString("o"), \$_.Name }',
  ]);
  for (final pid in orphans(parseProcs(r.stdout as String), baseline)) {
    Process.killPid(pid, ProcessSignal.sigkill);
    stderr.writeln('$who: killed orphaned flutter_tester $pid');
  }
}
