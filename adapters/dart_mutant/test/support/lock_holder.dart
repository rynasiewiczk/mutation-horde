import 'dart:convert';
import 'dart:io';

import '../../lib/src/shard_lock.dart';

/// Child process for the shard lock tests: tries to lock `args[0]`, prints
/// `ACQUIRED <pid>` or `REFUSED <message>`, then holds the lock until a line arrives
/// on stdin (or the process is killed).
Future<void> main(List<String> args) async {
  final ShardLock lock;
  try {
    lock = ShardLock.acquire(args[0]);
  } on ShardLockException catch (e) {
    stdout.writeln('REFUSED ${e.message}');
    await stdout.flush();
    exit(1);
  }
  stdout.writeln('ACQUIRED $pid');
  await stdout.flush();
  await stdin.transform(utf8.decoder).transform(const LineSplitter()).first;
  lock.release();
  exit(0);
}
