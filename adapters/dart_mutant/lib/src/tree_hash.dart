import 'dart:io';

/// Directory names skipped at any depth: build output, never source.
const _ignoredDirs = {'.dart_tool', 'build'};

/// Content hash of the `lib/` and `test/` trees of each package root in
/// [roots], in order (the app first, then its sibling packages).
///
/// Used to prove a shard holds exactly the real tree's source before a run.
/// Relative paths use `/` so the same tree hashes equal on any platform and
/// under either separator; each path is prefixed with its root's index so a
/// file moved between packages changes the hash. FNV-1a 64-bit keeps the
/// adapter free of dependencies; it detects drift, not tampering.
String treeHash(List<String> roots) {
  final entries = <String, File>{};
  for (final (i, root) in roots.indexed) {
    final base = root.replaceAll(r'\', '/');
    for (final sub in const ['lib', 'test']) {
      final dir = Directory('$base/$sub');
      if (!dir.existsSync()) continue;
      _collect(dir, '$i/$sub', entries);
    }
  }
  final keys = entries.keys.toList()..sort();
  var h = _offset;
  for (final key in keys) {
    h = _mix(h, key.codeUnits);
    h = _mix(h, const [0]);
    final bytes = entries[key]!.readAsBytesSync();
    h = _mix(h, '${bytes.length}'.codeUnits);
    h = _mix(h, const [0]);
    h = _mix(h, bytes);
  }
  return h.toUnsigned(64).toRadixString(16).padLeft(16, '0');
}

void _collect(Directory dir, String prefix, Map<String, File> out) {
  for (final entity in dir.listSync(followLinks: false)) {
    final name = entity.uri.pathSegments.lastWhere((s) => s.isNotEmpty);
    if (entity is Directory) {
      if (_ignoredDirs.contains(name)) continue;
      _collect(entity, '$prefix/$name', out);
    } else if (entity is File) {
      out['$prefix/$name'] = entity;
    }
  }
}

const _offset = 0xcbf29ce484222325;
const _prime = 0x100000001b3;

int _mix(int h, List<int> bytes) {
  for (final b in bytes) {
    h = (h ^ b) * _prime;
  }
  return h;
}
