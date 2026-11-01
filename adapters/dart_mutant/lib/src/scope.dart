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

/// Whether [path] matches dart_mutant-style [glob]: `**` spans folders, `*`
/// stays within one.
bool matchesGlob(String glob, String path) {
  final pattern = StringBuffer('^');
  for (var i = 0; i < glob.length; i++) {
    final c = glob[i];
    if (c == '*' && i + 1 < glob.length && glob[i + 1] == '*') {
      final slash = i + 2 < glob.length && glob[i + 2] == '/';
      pattern.write(slash ? '(?:.*/)?' : '.*');
      i += slash ? 2 : 1;
    } else if (c == '*') {
      pattern.write('[^/]*');
    } else if (c == '?') {
      pattern.write('[^/]');
    } else {
      pattern.write(RegExp.escape(c));
    }
  }
  pattern.write(r'$');
  return RegExp(pattern.toString()).hasMatch(path);
}

/// The files [scope] mutates, minus any matching an [excludes] glob, so the
/// file queue never spends a shard run on a file dart_mutant would skip.
List<String> targetFiles(
  Scope scope,
  List<String> excludes,
  List<String> Function(String dir) dartFilesUnder,
) {
  final out = scope.excludes.toSet();
  return [
    for (final f in dartFilesUnder(scope.path))
      if (!out.contains(f) && !excludes.any((g) => matchesGlob(g, f))) f,
  ]..sort();
}
