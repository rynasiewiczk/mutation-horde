import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/shard_lock.dart';
import '../lib/src/shard_session.dart';

void main() {
  late Directory repo;

  setUp(() {
    repo = Directory.systemTemp.createTempSync('shard_session');
    Process.runSync('git', ['init', '-q'], workingDirectory: repo.path);
  });
  tearDown(() => repo.deleteSync(recursive: true));

  Future<List<String>> open(
    List<String> log, {
    String? root,
    Future<void> Function()? body,
  }) => withShards(
    realRoot: repo.path,
    shardRoot: root,
    count: 2,
    ensure: ({required realRoot, required count, root}) {
      log.add('ensure ${root ?? '-'}');
      return [for (var i = 0; i < count; i++) 's$i'];
    },
    sync: (shard) async => log.add('sync $shard'),
    acquire: (dir) {
      log.add('lock');
      return ShardLock.acquire(dir);
    },
    body: (shards) async {
      log.add('body ${shards.join(',')}');
      await body?.call();
      return shards;
    },
  );

  test('steps run lock, ensure, sync, body', () async {
    final log = <String>[];
    await open(log, root: 'r1');
    expect(log, ['lock', 'ensure r1', 'sync s0', 'sync s1', 'body s0,s1']);
  });

  test('with the lock held, no worktree add or sync runs', () async {
    final held = ShardLock.acquire(shardLockDir(repo.path));
    addTearDown(held.release);
    final log = <String>[];
    await expectLater(open(log), throwsA(isA<ShardLockException>()));
    expect(log, ['lock']);
  });

  test('two configured roots for the same repo share one lock', () async {
    final log = <String>[];
    final inner = <String>[];
    await open(
      log,
      root: 'r1',
      body: () => expectLater(
        open(inner, root: 'r2'),
        throwsA(isA<ShardLockException>()),
      ),
    );
    expect(inner, ['lock']);
  });

  test('the lock is released after the body, also on failure', () async {
    await expectLater(
      open([], body: () async => throw StateError('x')),
      throwsStateError,
    );
    ShardLock.acquire(shardLockDir(repo.path)).release();
  });

  test('the lock lives in the repo git dir, independent of the shard root', () {
    expect(
      Directory(shardLockDir(repo.path)).absolute.path.replaceAll(r'\', '/'),
      endsWith('/.git'),
    );
  });

  test('onLocked receives the held lock before ensure', () async {
    final log = <String>[];
    ShardLock? seen;
    await withShards(
      realRoot: repo.path,
      count: 1,
      ensure: ({required realRoot, required count, root}) {
        log.add(seen == null ? 'ensure unlocked' : 'ensure locked');
        return ['s0'];
      },
      sync: (_) async {},
      onLocked: (lock) => seen = lock,
      body: (_) async {},
    );
    expect(log, ['ensure locked']);
    // Released by withShards: re-acquiring succeeds.
    ShardLock.acquire(shardLockDir(repo.path)).release();
  });
}
