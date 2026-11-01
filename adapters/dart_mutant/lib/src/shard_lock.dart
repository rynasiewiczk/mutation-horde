import 'dart:io' as io;
import 'dart:io' show Directory, File, FileSystemException, Platform, Process;

class ShardLockException implements Exception {
  ShardLockException(this.message);

  final String message;

  @override
  String toString() => 'ShardLockException: $message';
}

/// Exclusive lock on a shard root: shards are reset at the start of every
/// run, so two runs sharing them would wipe each other's mutants.
///
/// The lock file holds the holder's pid. A second run fails fast naming that
/// pid; a lock left by a process that no longer exists is reclaimed.
class ShardLock {
  ShardLock._(this._file, this.pid);

  static const fileName = '.mutation-shards.lock';

  final File _file;
  final int pid;

  static ShardLock acquire(
    String root, {
    int? pid,
    bool Function(int pid) isAlive = processAlive,
  }) {
    final me = pid ?? io.pid;
    Directory(root).createSync(recursive: true);
    final file = File('$root/$fileName');
    for (var attempt = 0; attempt < 2; attempt++) {
      try {
        file.createSync(exclusive: true);
        file.writeAsStringSync('$me');
        return ShardLock._(file, me);
      } on FileSystemException {
        final holder = int.tryParse(_readOrEmpty(file).trim());
        if (holder != null && isAlive(holder)) {
          throw ShardLockException(
            'shard root $root is locked by pid $holder (another mutation run); '
            'wait for it to finish or cancel it',
          );
        }
        _deleteIfPresent(file);
      }
    }
    throw ShardLockException('could not lock shard root $root');
  }

  /// Runs [body] holding the lock on [root], releasing it however [body]
  /// ends.
  static Future<T> guard<T>(
    String root,
    Future<T> Function() body, {
    int? pid,
    bool Function(int pid) isAlive = processAlive,
  }) async {
    final lock = acquire(root, pid: pid, isAlive: isAlive);
    try {
      return await body();
    } finally {
      lock.release();
    }
  }

  void release() => _deleteIfPresent(_file);
}

/// Whether a process with [pid] exists.
bool processAlive(int pid) {
  if (Platform.isWindows) {
    final r = Process.runSync('tasklist', [
      '/FI',
      'PID eq $pid',
      '/NH',
      '/FO',
      'CSV',
    ]);
    return (r.stdout as String).contains('"$pid"');
  }
  return Process.runSync('kill', ['-0', '$pid']).exitCode == 0;
}

String _readOrEmpty(File f) {
  try {
    return f.readAsStringSync();
  } on FileSystemException {
    return '';
  }
}

void _deleteIfPresent(File f) {
  try {
    f.deleteSync();
  } on FileSystemException {
    // Already gone.
  }
}
