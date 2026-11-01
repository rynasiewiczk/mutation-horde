import 'dart:convert';
import 'dart:io';

/// Tails N per-shard event files and forwards whole lines to one sink.
///
/// Reads by byte offset and splits on `\n` bytes before decoding, so neither
/// a line nor a multi-byte character is ever split. Each shard's own
/// `runFinished` is swallowed: the run finishes once, after every shard.
class EventMerge {
  EventMerge(this.paths, this.forward)
    : _offsets = List.filled(paths.length, 0),
      _pending = [for (final _ in paths) <int>[]];

  final List<String> paths;
  final void Function(String line) forward;
  final List<int> _offsets;
  final List<List<int>> _pending;

  /// Forwards every whole line appended since the last call.
  void pump() {
    for (var k = 0; k < paths.length; k++) {
      final file = File(paths[k]);
      if (!file.existsSync()) continue;
      final raf = file.openSync();
      try {
        final length = raf.lengthSync();
        if (length <= _offsets[k]) continue;
        raf.setPositionSync(_offsets[k]);
        final bytes = raf.readSync(length - _offsets[k]);
        _offsets[k] += bytes.length;
        final pending = _pending[k]..addAll(bytes);
        var start = 0;
        for (var i = 0; i < pending.length; i++) {
          if (pending[i] != 0x0A) continue;
          _emit(pending.sublist(start, i));
          start = i + 1;
        }
        pending.removeRange(0, start);
      } finally {
        raf.closeSync();
      }
    }
  }

  /// Drains every file, forwards an unterminated tail only when it is a
  /// complete JSON value, then emits [runFinishedLine] exactly once.
  void finish(String runFinishedLine) {
    pump();
    for (final pending in _pending) {
      if (pending.isEmpty) continue;
      final tail = utf8.decode(pending, allowMalformed: true);
      try {
        jsonDecode(tail);
        _emit(pending);
      } on FormatException {
        // A shard died mid-write; the half line is not an event.
      }
      pending.clear();
    }
    forward(runFinishedLine);
  }

  void _emit(List<int> bytes) {
    var line = utf8.decode(bytes, allowMalformed: true);
    if (line.endsWith('\r')) line = line.substring(0, line.length - 1);
    if (line.trim().isEmpty || _isRunFinished(line)) return;
    forward(line);
  }

  static bool _isRunFinished(String line) {
    if (!line.contains('runFinished')) return false;
    try {
      final decoded = jsonDecode(line);
      return decoded is Map && decoded['type'] == 'runFinished';
    } on FormatException {
      return false;
    }
  }
}
