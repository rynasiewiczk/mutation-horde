// Path dependencies in the import graph. `import_graph.dart` keeps only edges
// inside one package; a `path:` dependency's sources are edited with the
// package, so its lib/ files join the graph here. Hosted and git dependencies
// are not part of the workspace and get no edge.
import 'dart:io';

import 'import_graph.dart';

final _packageImportRe = RegExp(
  r'''^\s*(?:import|export)\s+['"]package:([^/'"]+)/([^'"]+)['"]''',
  multiLine: true,
);

/// name -> path of every `path:` dependency (and dev dependency) declared in
/// `<dir>/pubspec.yaml`, relative to [dir] as written. Empty when the pubspec
/// is missing.
Map<String, String> declaredPathDependencies(String dir) {
  final pubspec = File('$dir/pubspec.yaml');
  if (!pubspec.existsSync()) return const {};
  final found = <String, String>{};
  var inDeps = false;
  String? current;
  for (final raw in pubspec.readAsLinesSync()) {
    final line = raw.replaceFirst(RegExp(r'\s+#.*$'), '');
    if (line.trim().isEmpty || line.trim().startsWith('#')) continue;
    final indent = line.length - line.trimLeft().length;
    final text = line.trim();
    if (indent == 0) {
      inDeps = text == 'dependencies:' || text == 'dev_dependencies:';
      current = null;
      continue;
    }
    if (!inDeps) continue;
    final entry = RegExp(r'^([\w.]+):\s*(.*)$').firstMatch(text);
    if (entry == null) continue;
    if (indent <= 2) {
      current = entry.group(1);
      final inline = RegExp(
        r'''path:\s*['"]?([^'",}\s]+)''',
      ).firstMatch(entry.group(2)!);
      if (inline != null) found[current!] = inline.group(1)!;
    } else if (entry.group(1) == 'path' && current != null) {
      found[current] = entry
          .group(2)!
          .replaceAll(RegExp(r'''^['"]|['"]$'''), '');
    }
  }
  return found;
}

/// The forward graph of [root]'s package extended with each path dependency's
/// lib/ files. Importing files get an edge to the dependency file a
/// `package:<dep>/...` import names; the dependency's own files are keys with
/// their in-package edges and edges to their own path dependencies. Paths are
/// relative to [root] with `/` separators (`../packages/dep/lib/x.dart`). A
/// dependency whose directory is missing contributes nothing.
Map<String, Set<String>> forwardGraphWithPathDependencies(
  String root, {
  required String package,
}) {
  final base = root.replaceAll(r'\', '/');
  final graph = {
    for (final e in forwardImportGraph(base, package: package).entries)
      e.key: {...e.value},
  };
  final visited = <String>{_normalize('.')};
  void addEdges(Map<String, String> deps, Iterable<String> keys) {
    for (final file in keys) {
      final source = File('$base/$file');
      if (!source.existsSync()) continue;
      for (final m in _packageImportRe.allMatches(source.readAsStringSync())) {
        final dir = deps[m.group(1)!];
        if (dir == null) continue;
        final target = '$dir/lib/${m.group(2)}';
        if (File('$base/$target').existsSync()) graph[file]!.add(target);
      }
    }
  }

  void visit(
    String dirFromRoot,
    Map<String, String> declared,
    Iterable<String> keys,
  ) {
    final deps = <String, String>{};
    declared.forEach((name, path) {
      final dir = _normalize(dirFromRoot == '.' ? path : '$dirFromRoot/$path');
      if (Directory('$base/$dir').existsSync()) deps[name] = dir;
    });
    addEdges(deps, keys);
    for (final entry in deps.entries) {
      if (!visited.add(entry.value)) continue;
      final dir = entry.value;
      final inner = forwardImportGraph('$base/$dir', package: entry.key);
      final depKeys = <String>[];
      inner.forEach((file, targets) {
        if (!file.startsWith('lib/')) return;
        final key = '$dir/$file';
        depKeys.add(key);
        graph[key] = {
          for (final t in targets)
            if (t.startsWith('lib/')) '$dir/$t',
        };
      });
      visit(dir, declaredPathDependencies('$base/$dir'), depKeys);
    }
  }

  visit('.', declaredPathDependencies(base), graph.keys.toList());
  return graph;
}

String _normalize(String path) {
  final out = <String>[];
  for (final part in path.replaceAll(r'\', '/').split('/')) {
    if (part == '..' && out.isNotEmpty && out.last != '..') {
      out.removeLast();
    } else if (part != '.' && part.isNotEmpty) {
      out.add(part);
    }
  }
  return out.isEmpty ? '.' : out.join('/');
}
