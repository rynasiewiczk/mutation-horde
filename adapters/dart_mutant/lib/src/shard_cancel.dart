import 'dart:io';

import 'shard_lock.dart';

/// The argv that kills [pid] and, on Windows, its whole process tree. POSIX
/// kills only the shard process; its children are left to the orphan sweep.
List<String> treeKillCommand(int pid, {bool? windows}) =>
    (windows ?? Platform.isWindows)
    ? ['taskkill', '/T', '/F', '/PID', '$pid']
    : ['kill', '-9', '$pid'];

/// Kills [pid]'s process tree with [treeKillCommand].
Future<void> killTree(int pid) async {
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
