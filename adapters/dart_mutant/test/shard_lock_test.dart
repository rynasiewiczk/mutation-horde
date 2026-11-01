import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/shard_lock.dart';

/// A child process running `test/support/lock_holder.dart`.
class Holder {
  Holder._(this.process, this._lines);

  final Process process;
  final StreamIterator<String> _lines;

  static Future<Holder> start(String root) async {
    final p = await Process.start(Platform.resolvedExecutable, [
      'run',
      'test/support/lock_holder.dart',
      root,
    ]);
    p.stderr.drain<void>();
    final lines = StreamIterator(
      p.stdout.transform(utf8.decoder).transform(const LineSplitter()),
    );
    return Holder._(p, lines);
  }

  /// The first line the child printed: `ACQUIRED <pid>` or `REFUSED <message>`.
  Future<String> outcome() async {
    final hasLine = await _lines.moveNext().timeout(
      const Duration(seconds: 60),
    );
    return hasLine ? _lines.current : 'EXITED';
  }

  Future<void> finish() async {
    try {
      process.stdin.writeln('done');
      await process.stdin.flush();
    } on Object {
      // Already exited.
    }
    await process.exitCode.timeout(
      const Duration(seconds: 30),
      onTimeout: () {
        process.kill(ProcessSignal.sigkill);
        return -1;
      },
    );
  }
}

void main() {
  late Directory tmp;

  setUp(() => tmp = Directory.systemTemp.createTempSync('shard_lock_'));
  tearDown(() => tmp.deleteSync(recursive: true));

  File lockFile() => File('${tmp.path}/${ShardLock.fileName}');

  test(
    'two child processes acquiring concurrently: exactly one succeeds',
    () async {
      final holders = await Future.wait([
        Holder.start(tmp.path),
        Holder.start(tmp.path),
      ]);
      final outcomes = await Future.wait(holders.map((h) => h.outcome()));
      final acquired = outcomes.where((o) => o.startsWith('ACQUIRED'));
      expect(acquired, hasLength(1));
      final refused = outcomes.singleWhere((o) => o.startsWith('REFUSED'));
      final winnerPid = acquired.single.split(' ').last;
      expect(refused, contains('pid $winnerPid'));
      await Future.wait(holders.map((h) => h.finish()));
    },
    timeout: const Timeout(Duration(minutes: 3)),
  );

  test(
    'a killed holder\'s lock is acquirable at once',
    () async {
      final holder = await Holder.start(tmp.path);
      expect(await holder.outcome(), startsWith('ACQUIRED'));
      holder.process.kill(ProcessSignal.sigkill);
      await holder.process.exitCode;
      final lock = ShardLock.acquire(tmp.path);
      lock.release();
    },
    timeout: const Timeout(Duration(minutes: 2)),
  );

  test(
    'an empty lock file held by a live process still refuses',
    () async {
      final holder = await Holder.start(tmp.path);
      expect(await holder.outcome(), startsWith('ACQUIRED'));
      // Simulate a holder that has not written its pid yet.
      lockFile().writeAsStringSync('');
      expect(
        () => ShardLock.acquire(tmp.path),
        throwsA(
          isA<ShardLockException>().having(
            (e) => e.message,
            'message',
            contains(tmp.path),
          ),
        ),
      );
      await holder.finish();
    },
    timeout: const Timeout(Duration(minutes: 2)),
  );

  test('a partially written lock file with no holder is acquired', () {
    lockFile().writeAsStringSync('12');
    final lock = ShardLock.acquire(tmp.path);
    expect(lockFile().readAsStringSync().trim(), '$pid');
    lock.release();
  });

  test('a second acquire in the same process fails fast', () {
    final lock = ShardLock.acquire(tmp.path);
    expect(
      () => ShardLock.acquire(tmp.path),
      throwsA(
        isA<ShardLockException>().having(
          (e) => e.message,
          'message',
          allOf(contains('$pid'), contains(tmp.path)),
        ),
      ),
    );
    lock.release();
  });

  test('release frees the lock and only its own', () {
    final lock = ShardLock.acquire(tmp.path);
    lock.release();
    lock.release();
    final again = ShardLock.acquire(tmp.path);
    lock.release();
    expect(
      () => ShardLock.acquire(tmp.path),
      throwsA(isA<ShardLockException>()),
    );
    again.release();
  });

  test('guard releases on normal exit', () async {
    expect(await ShardLock.guard(tmp.path, () async => 7), 7);
    ShardLock.acquire(tmp.path).release();
  });

  test('guard releases on exception', () async {
    await expectLater(
      ShardLock.guard(tmp.path, () async => throw StateError('boom')),
      throwsStateError,
    );
    ShardLock.acquire(tmp.path).release();
  });
}
