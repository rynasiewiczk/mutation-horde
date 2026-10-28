// Spike: the controller's `mutatesInPlace` guard, run from the on-disk journal.
//   dart run restore.dart <journal dir> [<events.ndjson>]
// Run from mobile/app. The journal is `snapshot/` (a copy of every target file)
// plus `snapshot.sha256`, written before the run starts, so it survives the
// IDE or the run script being killed: this script is what "restore at the next
// project open" would do.
//
// For each journalled file that differs from its snapshot:
// - it equals the snapshot with the last started mutant applied: a leftover
//   mutant, restored silently;
// - anything else: a user edit saved during the run. It is kept next to the
//   file as `<file>.mutation-backup`, then the snapshot is restored and the run
//   is reported invalid.
// Prints one JSON line; exit code 0 when nothing was left dirty.
// ignore_for_file: avoid_print
import 'dart:convert';
import 'dart:io';

void main(List<String> args) {
  final journal = args[0];
  final events = args.length > 1 ? File(args[1]) : null;
  final lastStarted = events == null || !events.existsSync()
      ? null
      : events
            .readAsLinesSync()
            .where((l) => l.isNotEmpty)
            .map((l) => jsonDecode(l) as Map<String, dynamic>)
            .where((e) => e['type'] == 'mutantStarted' && e['id'] != null)
            .map((e) => e['id'] as String)
            .lastOrNull;

  final restored = <String>[], backedUp = <String>[];
  for (final line in File('$journal/snapshot.sha256').readAsLinesSync()) {
    if (line.trim().isEmpty) continue;
    final path = line
        .substring(line.indexOf(' ') + 1)
        .trim()
        .replaceFirst('*', '');
    final snapshot = File('$journal/snapshot/$path').readAsStringSync();
    final current = File(path).readAsStringSync();
    if (current == snapshot) continue;
    final mutated = lastStarted == null
        ? null
        : applyId(snapshot, path, lastStarted);
    if (current != mutated) {
      File('$path.mutation-backup').writeAsStringSync(current);
      backedUp.add(path);
    } else {
      restored.add(path);
    }
    File(path).writeAsStringSync(snapshot);
  }
  print(
    jsonEncode({
      'restoredMutants': restored,
      'userEditsBackedUp': backedUp,
      'runInvalid': backedUp.isNotEmpty,
    }),
  );
}

/// The shim's id is `<file>:<start offset>:<end offset>:<base64url replacement>`.
String? applyId(String source, String path, String id) {
  final parts = id.split(':');
  if (parts.length < 4) return null;
  final file = parts.sublist(0, parts.length - 3).join(':');
  if (file != path) return null;
  final start = int.parse(parts[parts.length - 3]);
  final end = int.parse(parts[parts.length - 2]);
  final replacement = utf8.decode(base64Url.decode(parts.last));
  return source.substring(0, start) + replacement + source.substring(end);
}
