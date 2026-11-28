import 'dart:convert';
import 'dart:io';

import 'report_merge.dart';

/// Tails N per-shard event files and forwards whole lines to one sink.
///
/// Reads by byte offset and splits on `\n` bytes before decoding, so neither
/// a line nor a multi-byte character is ever split. Each shard's own
/// `runFinished` is swallowed: the run finishes once, after every shard.
/// With [shardRoots] (indexed like [paths]), absolute `file` and id paths
/// under a shard root are rewritten root-relative, matching the report.
class EventMerge {
  EventMerge(this.paths, this.forward, {this.shardRoots, this.log = _stderr})
    : _offsets = List.filled(paths.length, 0),
      _pending = [for (final _ in paths) <int>[]];

  final List<String> paths;
  final void Function(String line) forward;
  final List<String>? shardRoots;

  /// Where a dropped partial line is reported; the report stays the authority,
  /// but the event/report mismatch must be visible.
  final void Function(String message) log;

  static void _stderr(String message) => stderr.writeln(message);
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
        // A shorter file was recreated (shard reset, new per-file run):
        // start over instead of waiting for it to pass the old offset.
        if (length < _offsets[k]) {
          _offsets[k] = 0;
          _pending[k].clear();
        }
        if (length == _offsets[k]) continue;
        raf.setPositionSync(_offsets[k]);
        final bytes = raf.readSync(length - _offsets[k]);
        _offsets[k] += bytes.length;
        final pending = _pending[k]..addAll(bytes);
        var start = 0;
        for (var i = 0; i < pending.length; i++) {
          if (pending[i] != 0x0A) continue;
          _emit(k, pending.sublist(start, i));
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
  void finish(String runFinishedLine, {List<String> warnings = const []}) {
    pump();
    for (var k = 0; k < _pending.length; k++) {
      final pending = _pending[k];
      if (pending.isEmpty) continue;
      final tail = utf8.decode(pending, allowMalformed: true);
      try {
        jsonDecode(tail);
        _emit(k, pending);
      } on FormatException {
        log('event merge: dropped partial line from ${paths[k]}: $tail');
      }
      pending.clear();
    }
    warnings.forEach(forward);
    forward(runFinishedLine);
  }

  void _emit(int k, List<int> bytes) {
    var line = utf8.decode(bytes, allowMalformed: true);
    if (line.endsWith('\r')) line = line.substring(0, line.length - 1);
    if (line.trim().isEmpty || _isRunFinished(line)) return;
    final roots = shardRoots;
    forward(roots == null ? line : _rebased(line, roots[k]));
  }

  /// [line] with its paths made relative to [root]; unchanged when it is not
  /// a JSON object or carries no absolute path.
  static String _rebased(String line, String root) {
    final Object? decoded;
    try {
      decoded = jsonDecode(line);
    } on FormatException {
      return line;
    }
    if (decoded is! Map<String, dynamic>) return line;
    var changed = false;
    String fix(String v, String Function(String, String) f) {
      final out = f(v, root);
      if (out != v) changed = true;
      return out;
    }

    final event = Map<String, dynamic>.of(decoded);
    if (event['file'] is String) {
      event['file'] = fix(event['file'] as String, rebase);
    }
    if (event['id'] is String) {
      event['id'] = fix(event['id'] as String, rebaseId);
    }
    final mutant = event['mutant'];
    if (mutant is Map<String, dynamic> && mutant['id'] is String) {
      event['mutant'] = {
        ...mutant,
        'id': fix(mutant['id'] as String, rebaseId),
      };
    }
    return changed ? jsonEncode(event) : line;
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

/// A protocol `flakyTests` event line naming [names] (the `killedBy` ids),
/// sorted; null for an empty list, since no event is sent then. Pure.
String? flakyTestsEvent(Iterable<String> names) {
  final sorted = names.toSet().toList()..sort();
  if (sorted.isEmpty) return null;
  return jsonEncode({'type': 'flakyTests', 'names': sorted});
}

/// A protocol `warning` event line: a problem the run reports without
/// failing, such as a stale or invalid ignore; [source] names where it is.
String warningEvent(String message, {String? source}) => jsonEncode({
  'type': 'warning',
  'message': message,
  if (source != null) 'source': source,
});
