// Path dependencies in the import graph. `import_graph.dart` keeps only edges
// inside one package; a `path:` dependency's sources are edited with the
// package, so its lib/ files join the graph here. Hosted and git dependencies
// are not part of the workspace and get no edge.
import 'dart:io';

import 'package:yaml/yaml.dart';

import 'import_graph.dart';

final _packageImportRe = RegExp(
  r'''^\s*(?:import|export)\s+['"]package:([^/'"]+)/([^'"]+)['"]''',
  multiLine: true,
);

/// name -> path of every `path:` dependency (and dev dependency) declared in
/// `<dir>/pubspec.yaml`, relative to [dir] as written. A `dependency_overrides:`
/// entry replaces the same-named entry above it (and drops it when the override
/// is not a path). Empty when the pubspec is missing; a pubspec that does not
/// parse yields empty and a message through [warn] (default: stderr).
Map<String, String> declaredPathDependencies(
  String dir, {
  void Function(String message)? warn,
}) {
  final pubspec = File('$dir/pubspec.yaml');
  if (!pubspec.existsSync()) return const {};
  final Object? doc;
  try {
    doc = loadYaml(pubspec.readAsStringSync());
  } on YamlException catch (e) {
    (warn ?? stderr.writeln)(
      'warning: cannot parse ${pubspec.path}: ${e.message}',
    );
    return const {};
  }
  if (doc is! Map) return const {};
  final found = <String, String>{};
  for (final section in const [
    'dependencies',
    'dev_dependencies',
    'dependency_overrides',
  ]) {
    final deps = doc[section];
    if (deps is! Map) continue;
    deps.forEach((name, spec) {
      final path =
          spec is Map && spec['path'] is String && !spec.containsKey('git')
          ? spec['path'] as String
          : null;
      if (path != null) {
        found['$name'] = path;
      } else if (section == 'dependency_overrides') {
        found.remove('$name');
      }
    });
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
