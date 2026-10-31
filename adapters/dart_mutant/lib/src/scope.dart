/// What dart_mutant is pointed at: it ignores `--glob` and runs tests from
/// `--path`, so a path is always a folder and narrower targets are carved out
/// of it with excludes.
class Scope {
  Scope(this.path, this.excludes, this.label);

  final String path;
  final List<String> excludes;

  /// `file`, `nested` or `own files only`, for the log and HISTORY.md.
  final String label;
}

/// The scope for [targets] (workspace-relative files or folders under [lib]).
/// [dartFilesUnder] lists every mutable Dart file below a folder.
Scope scopeOf(
  List<String> targets, {
  required String lib,
  required bool nested,
  required List<String> Function(String dir) dartFilesUnder,
}) {
  for (final t in targets) {
    if (t != lib && !t.startsWith('$lib/')) {
      throw FormatException('target must be $lib/ or under it: $t');
    }
  }
  bool isFile(String t) => t.endsWith('.dart');
  String dirOf(String t) => isFile(t) ? t.substring(0, t.lastIndexOf('/')) : t;
  var path = dirOf(targets.first);
  for (final t in targets.skip(1)) {
    while (dirOf(t) != path && !dirOf(t).startsWith('$path/')) {
      path = path.substring(0, path.lastIndexOf('/'));
    }
  }
  bool kept(String f) => targets.any((t) {
    if (isFile(t)) return f == t;
    if (!f.startsWith('$t/')) return false;
    return nested || !f.substring(t.length + 1).contains('/');
  });
  final label = targets.every(isFile)
      ? 'file'
      : nested
      ? 'nested'
      : 'own files only';
  return Scope(path, [
    for (final f in dartFilesUnder(path))
      if (!kept(f)) f,
  ], label);
}
