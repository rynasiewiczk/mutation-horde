import 'dart:async';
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

  group('cancelOn', () {
    late Directory dir;
    setUp(() => dir = Directory.systemTemp.createTempSync('cancel_on'));
    tearDown(() => dir.deleteSync(recursive: true));

    test('a signal kills every shard, unlocks, then reports once', () async {
      final log = <String>[];
      final sigA = StreamController<Object?>(),
          sigB = StreamController<Object?>();
      final lock = ShardLock.acquire(dir.path);
      final done = Completer<void>();
      final processes = ShardProcesses(
        kill: (pid) async => log.add('kill $pid'),
        sweep: () async => log.add('sweep'),
      )..started(7);
      final subs = cancelOn(
        [sigA.stream, sigB.stream],
        processes: processes,
        lock: () => lock,
        onCancelled: () async {
          log.add('cancelled');
          done.complete();
        },
      );
      sigA.add(null);
      sigB.add(null);
      await done.future;
      await Future<void>.delayed(Duration.zero);
      expect(log, ['kill 7', 'sweep', 'cancelled']);
      ShardLock.acquire(dir.path).release();
      for (final s in subs) {
        await s.cancel();
      }
    });

    test('a signal before the lock is held still reports', () async {
      final sig = StreamController<Object?>();
      final done = Completer<void>();
      cancelOn(
        [sig.stream],
        processes: ShardProcesses(
          kill: (_) async => fail('nothing to kill'),
          sweep: () async => fail('no sweep without a lock'),
        ),
        lock: () => null,
        onCancelled: () async => done.complete(),
      );
      sig.add(null);
      await done.future;
    });

    test('a failing kill still reports and unlocks', () async {
      final sig = StreamController<Object?>();
      final lock = ShardLock.acquire(dir.path);
      final done = Completer<void>();
      runZonedGuarded(() {
        cancelOn(
          [sig.stream],
          processes: ShardProcesses(
            kill: (_) async => throw ProcessException('kill', []),
            sweep: () async {},
          )..started(3),
          lock: () => lock,
          onCancelled: () async => done.complete(),
        );
      }, (_, _) {});
      sig.add(null);
      await done.future;
      ShardLock.acquire(dir.path).release();
    });
  });
}
