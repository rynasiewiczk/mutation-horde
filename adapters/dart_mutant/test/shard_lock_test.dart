import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/shard_lock.dart';

void main() {
  late Directory tmp;
  late Set<int> alive;

  setUp(() {
    tmp = Directory.systemTemp.createTempSync('shard_lock_');
    alive = {};
  });
  tearDown(() => tmp.deleteSync(recursive: true));

  ShardLock acquire(int pid) =>
      ShardLock.acquire(tmp.path, pid: pid, isAlive: alive.contains);

  test('a second acquire fails fast naming the holder pid', () {
    alive.add(111);
    acquire(111);
    expect(
      () => acquire(222),
      throwsA(
        isA<ShardLockException>().having(
          (e) => e.message,
          'message',
          allOf(contains('111'), contains(tmp.path)),
        ),
      ),
    );
  });

  test('a lock whose pid is dead is reclaimed', () {
    acquire(111);
    final lock = acquire(222);
    expect(lock.pid, 222);
  });

  test('release frees the lock', () {
    alive.add(111);
    acquire(111).release();
    expect(acquire(222).pid, 222);
  });

  test('guard releases on normal exit', () async {
    alive.addAll([111, 222]);
    expect(
      await ShardLock.guard(
        tmp.path,
        () async => 7,
        pid: 111,
        isAlive: alive.contains,
      ),
      7,
    );
    expect(acquire(222).pid, 222);
  });

  test('guard releases on exception', () async {
    alive.addAll([111, 222]);
    await expectLater(
      ShardLock.guard(
        tmp.path,
        () async => throw StateError('boom'),
        pid: 111,
        isAlive: alive.contains,
      ),
      throwsStateError,
    );
    expect(acquire(222).pid, 222);
  });

  test('the default liveness check sees this process alive', () {
    expect(processAlive(pid), isTrue);
  });
}
