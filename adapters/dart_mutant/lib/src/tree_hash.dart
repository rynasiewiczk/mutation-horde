import 'dart:convert';
import 'dart:io';

/// Directory names skipped at any depth when a root is not in git: build
/// output, never source.
const _ignoredDirs = {'.dart_tool', 'build'};

const _defaultDirs = ['lib', 'test'];

/// Per-file content hashes of the [dirs] trees (`lib/` and `test/` by
/// default) of each package root in [roots], keyed
/// `<root index>/<dir>/<relative path>` with `/`
/// separators, so the same tree yields the same manifest on any platform and
/// a file moved between packages changes its key.
///
/// Inside a git work tree only git-visible files count (tracked plus
/// untracked-not-ignored), so generated, gitignored output never reads as
/// drift. Text content is compared with CRLF folded to LF, as git does under
/// `core.autocrlf`, so a checkout's line endings are not drift either. A
/// file holding a NUL byte is treated as binary and compared verbatim.
/// FNV-1a 64-bit keeps the adapter free of dependencies; it detects drift,
/// not tampering.
Map<String, String> treeManifest(
  List<String> roots, {
  List<String> dirs = _defaultDirs,
}) {
  final out = <String, String>{};
  for (final (i, root) in roots.indexed) {
    final base = root.replaceAll(r'\', '/');
    for (final rel in _sourceFiles(base, dirs)) {
      final file = File('$base/$rel');
      if (!file.existsSync()) continue;
      out['$i/$rel'] = _hashBytes(_normalise(file.readAsBytesSync()));
    }
  }
  return out;
}

/// One hash over [treeManifest].
String treeHash(List<String> roots, {List<String> dirs = _defaultDirs}) {
  final manifest = treeManifest(roots, dirs: dirs);
  final keys = manifest.keys.toList()..sort();
  var h = _offset;
  for (final key in keys) {
    h = _mix(h, utf8.encode(key));
    h = _mix(h, const [0]);
    h = _mix(h, manifest[key]!.codeUnits);
  }
  return hex64(h);
}

/// The first key, in sorted order, on which [a] and [b] differ, or null.
String? firstDifference(Map<String, String> a, Map<String, String> b) {
  final keys = {...a.keys, ...b.keys}.toList()..sort();
  for (final k in keys) {
    if (a[k] != b[k]) return k;
  }
  return null;
}

/// Paths under [dirs] relative to [base].
List<String> _sourceFiles(String base, List<String> dirs) {
  final r = Process.runSync(
    'git',
    ['ls-files', '-z', '-c', '-o', '--exclude-standard', '--', ...dirs],
    workingDirectory: base,
    stdoutEncoding: null,
  );
  if (r.exitCode == 0) {
    return {
      for (final p in utf8.decode(r.stdout as List<int>).split('\x00'))
        if (p.isNotEmpty) p,
    }.toList();
  }
  final out = <String>[];
  for (final sub in dirs) {
    final dir = Directory('$base/$sub');
    if (dir.existsSync()) _collect(dir, sub, out);
  }
  return out;
}

void _collect(Directory dir, String prefix, List<String> out) {
  for (final entity in dir.listSync(followLinks: false)) {
    final name = entity.uri.pathSegments.lastWhere((s) => s.isNotEmpty);
    if (entity is Directory) {
      if (_ignoredDirs.contains(name)) continue;
      _collect(entity, '$prefix/$name', out);
    } else if (entity is File) {
      out.add('$prefix/$name');
    }
  }
}

List<int> _normalise(List<int> bytes) {
  if (bytes.contains(0)) return bytes;
  final out = <int>[];
  for (var i = 0; i < bytes.length; i++) {
    final crlf = bytes[i] == 13 && i + 1 < bytes.length && bytes[i + 1] == 10;
    if (!crlf) out.add(bytes[i]);
  }
  return out;
}

/// The hash of one file's [bytes], CRLF-insensitive like [treeHash].
String contentHash(List<int> bytes) => _hashBytes(_normalise(bytes));

String _hashBytes(List<int> bytes) {
  var h = _mix(_offset, '${bytes.length}'.codeUnits);
  h = _mix(h, const [0]);
  return hex64(_mix(h, bytes));
}

/// [h] as 16 unsigned hex digits. A VM int is signed 64-bit, so `toUnsigned(64)`
/// cannot clear the top bit; the two 32-bit halves are rendered separately.
String hex64(int h) => _hex32((h >> 32) & 0xffffffff) + _hex32(h & 0xffffffff);

String _hex32(int v) => v.toRadixString(16).padLeft(8, '0');

const _offset = 0xcbf29ce484222325;
const _prime = 0x100000001b3;

int _mix(int h, List<int> bytes) {
  for (final b in bytes) {
    h = (h ^ b) * _prime;
  }
  return h;
}
