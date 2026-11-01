import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/shard_cancel.dart';
import '../lib/src/shard_lock.dart';

void main() {
  test(
    'cancel kills every live shard pid, then sweeps, then unlocks',
    () async {
      final log = <String>[];
      final shards =
          ShardProcesses(
              kill: (pid) async => log.add('kill $pid'),
              sweep: () async => log.add('sweep'),
            )
            ..started(11)
            ..started(12)
            ..started(13)
            ..exited(12);
      final dir = Directory.systemTemp.createTempSync('shard_cancel');
      addTearDown(() => dir.deleteSync(recursive: true));
      final lock = ShardLock.acquire(dir.path);
      await shards.cancel(lock);
      expect(log, ['kill 11', 'kill 13', 'sweep']);
      ShardLock.acquire(dir.path).release();
    },
  );

  test('the lock is released even when a kill fails', () async {
    final dir = Directory.systemTemp.createTempSync('shard_cancel');
    addTearDown(() => dir.deleteSync(recursive: true));
    final lock = ShardLock.acquire(dir.path);
    final shards = ShardProcesses(
      kill: (pid) async => throw ProcessException('taskkill', []),
      sweep: () async {},
    )..started(5);
    await expectLater(shards.cancel(lock), throwsA(isA<ProcessException>()));
    ShardLock.acquire(dir.path).release();
  });

  test('the Windows killer is taskkill /T /F on the pid', () {
    expect(treeKillCommand(42, windows: true), [
      'taskkill',
      '/T',
      '/F',
      '/PID',
      '42',
    ]);
    expect(treeKillCommand(42, windows: false), ['kill', '-9', '42']);
  });
}
