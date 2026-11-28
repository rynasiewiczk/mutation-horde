import 'dart:async';
import 'dart:io';

import 'orphans.dart';
import 'shard_lock.dart';

/// The argv that kills [pid] alone (POSIX) or with its whole tree (Windows).
/// On POSIX [killTree] kills the descendants itself first.
List<String> treeKillCommand(int pid, {bool? windows}) =>
    (windows ?? Platform.isWindows)
    ? ['taskkill', '/T', '/F', '/PID', '$pid']
    : ['kill', '-9', '$pid'];

/// Kills [pid]'s process tree with [treeKillCommand].
Future<void> killTree(int pid) async {
  if (!Platform.isWindows) {
    final ps = await Process.run('ps', ['-A', '-o', 'pid=,ppid=']);
    for (final child in descendants(pid, parsePpids(ps.stdout as String))) {
      Process.killPid(child, ProcessSignal.sigkill);
    }
  }
  final cmd = treeKillCommand(pid);
  await Process.run(cmd.first, cmd.sublist(1));
}

/// The live dart_mutant process of every shard, so a cancel can kill them
/// all: killing the adapter alone leaves shard trees holding DLL locks and
/// mutated shard files.
class ShardProcesses {
  ShardProcesses({this.kill = killTree, required this.sweep});

  final Future<void> Function(int pid) kill;

  /// The orphan sweep, for testers that outlived their shard process.
  final Future<void> Function() sweep;
  final _live = <int>{};

  void started(int pid) => _live.add(pid);
  void exited(int pid) => _live.remove(pid);

  /// Kills every live shard tree, sweeps orphans, and always releases [lock].
  Future<void> cancel(ShardLock lock) async {
    try {
      for (final pid in [..._live]) {
        await kill(pid);
        _live.remove(pid);
      }
      await sweep();
    } finally {
      lock.release();
    }
  }
}

/// The signals a cancel can arrive as: Ctrl+C everywhere, SIGTERM and SIGHUP
/// where the platform lets Dart watch them (Windows maps console close to
/// SIGHUP and rejects SIGTERM).
List<Stream<ProcessSignal>> cancelSignals() => [
  for (final s in [
    ProcessSignal.sigint,
    ProcessSignal.sigterm,
    ProcessSignal.sighup,
  ])
    if (!(Platform.isWindows && s == ProcessSignal.sigterm)) s.watch(),
];

/// On the first event of any of [signals], kills every shard tree in
/// [processes] and releases the lock (when [lock] has one yet), then calls
/// [onCancelled] exactly once, even when the kill throws. Later signals are
/// ignored. Cancel the returned subscriptions when the run ends normally.
List<StreamSubscription<Object?>> cancelOn(
  List<Stream<Object?>> signals, {
  required ShardProcesses processes,
  required ShardLock? Function() lock,
  required Future<void> Function() onCancelled,
}) {
  var fired = false;
  Future<void> fire(Object? _) async {
    if (fired) return;
    fired = true;
    try {
      final held = lock();
      if (held != null) await processes.cancel(held);
    } finally {
      await onCancelled();
    }
  }

  return [for (final s in signals) s.listen(fire)];
}
