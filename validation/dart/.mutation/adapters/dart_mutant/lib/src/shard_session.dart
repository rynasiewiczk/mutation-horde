import 'dart:io';

import 'shard_lock.dart';
import 'shards.dart';

typedef EnsureShards =
    List<String> Function({
      required String realRoot,
      required int count,
      String? root,
    });

/// Where a repo's shard lock lives: its git common dir, so every run on the
/// same repo excludes the others whatever shard root each one configures.
String shardLockDir(String realRoot) {
  final r = Process.runSync('git', [
    'rev-parse',
    '--path-format=absolute',
    '--git-common-dir',
  ], workingDirectory: realRoot);
  if (r.exitCode != 0) {
    throw ShardSyncException('$realRoot is not a git repository: ${r.stderr}');
  }
  return (r.stdout as String).trim();
}

/// Runs [body] on [count] synced shards of [realRoot]. The lock is taken
/// before any worktree is created or reset, so a refused run never touches
/// shards another run is using; it is released however [body] ends.
/// [onLocked] receives the lock as soon as it is held, so a cancel can
/// release it.
Future<T> withShards<T>({
  required String realRoot,
  required int count,
  required Future<void> Function(String shard) sync,
  required Future<T> Function(List<String> shards) body,
  String? shardRoot,
  EnsureShards ensure = ensureShards,
  ShardLock Function(String dir) acquire = ShardLock.acquire,
  void Function(ShardLock lock)? onLocked,
}) async {
  final lock = acquire(shardLockDir(realRoot));
  onLocked?.call(lock);
  try {
    final shards = ensure(realRoot: realRoot, count: count, root: shardRoot);
    for (final shard in shards) {
      await sync(shard);
    }
    return await body(shards);
  } finally {
    lock.release();
  }
}
