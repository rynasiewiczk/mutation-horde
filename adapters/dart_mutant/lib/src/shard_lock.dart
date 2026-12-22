import 'dart:io' as io;
import 'dart:io'
    show
        Directory,
        File,
        FileLock,
        FileMode,
        FileSystemException,
        RandomAccessFile;

class ShardLockException implements Exception {
  ShardLockException(this.message);

  final String message;

  @override
  String toString() => 'ShardLockException: $message';
}

/// Exclusive lock on a shard root: shards are reset at the start of every
/// run, so two runs sharing them would wipe each other's mutants.
///
/// Exclusion is an OS file lock held on an open handle for the whole run, so
/// there is no check-then-act window and a killed holder's lock is freed by
/// the OS at once. The pid written into the file only names the holder in
/// the refusal message; its content never decides whether the lock is free.
class ShardLock {
  ShardLock._(this._handle, this._key, this.pid);

  static const fileName = '.mutation-shards.lock';

  /// The locked byte lies past any pid text, so readers of the pid never
  /// touch the locked range (Windows locks are mandatory).
  static const _lockOffset = 1 << 20;

  /// fcntl locks are per process on POSIX, so a second acquire from this
  /// process would succeed at the OS level; this set refuses it here.
  static final _heldHere = <String>{};

  final RandomAccessFile _handle;
  final String _key;
  final int pid;
  bool _released = false;

  static ShardLock acquire(String root, {int? pid}) {
    final me = pid ?? io.pid;
    Directory(root).createSync(recursive: true);
    final file = File('$root/$fileName');
    final key = file.absolute.path.toLowerCase();
    if (_heldHere.contains(key)) {
      throw _refusal(root, me);
    }
    final handle = file.openSync(mode: FileMode.append);
    try {
      handle.lockSync(FileLock.exclusive, _lockOffset, _lockOffset + 1);
    } on FileSystemException {
      handle.closeSync();
      throw _refusal(root, int.tryParse(_readOrEmpty(file).trim()));
    }
    handle
      ..truncateSync(0)
      // Opened in append mode, so the position is still the old end: without
      // this, POSIX pads the gap with NUL bytes before the pid.
      ..setPositionSync(0)
      ..writeStringSync('$me')
      ..flushSync();
    _heldHere.add(key);
    return ShardLock._(handle, key, me);
  }

  /// Runs [body] holding the lock on [root], releasing it however [body]
  /// ends.
  static Future<T> guard<T>(
    String root,
    Future<T> Function() body, {
    int? pid,
  }) async {
    final lock = acquire(root, pid: pid);
    try {
      return await body();
    } finally {
      lock.release();
    }
  }

  /// Drops this lock; a second call, or a call on a lock already superseded,
  /// does nothing. The file is kept: deleting it would let a later run lock
  /// a fresh file while another still holds the unlinked one.
  void release() {
    if (_released) return;
    _released = true;
    _heldHere.remove(_key);
    try {
      _handle.unlockSync(_lockOffset, _lockOffset + 1);
    } on FileSystemException {
      // Closing below releases it anyway.
    }
    _handle.closeSync();
  }
}

ShardLockException _refusal(String root, int? holder) => ShardLockException(
  'shard root $root is locked by '
  '${holder == null ? 'another process (pid not yet written)' : 'pid $holder'}'
  ' (another mutation run); wait for it to finish or cancel it',
);

String _readOrEmpty(File f) {
  try {
    return f.readAsStringSync();
  } on FileSystemException {
    return '';
  }
}
