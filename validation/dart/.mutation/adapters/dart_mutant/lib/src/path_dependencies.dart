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
/// `<dir>/pubspec.yaml`, relative to [dir] as written. With [overrides] (the
/// default) a `dependency_overrides:` entry replaces the same-named entry above
/// it (and drops it when the override is not a path); pub honours overrides of
/// the root package only, so a depended-on package is read with it off. Empty
/// when the pubspec is missing; a pubspec that does not parse yields empty and
/// a message through [warn] (default: stderr).
Map<String, String> declaredPathDependencies(
  String dir, {
  void Function(String message)? warn,
  bool overrides = true,
}) {
  final doc = _loadPubspec(dir, warn);
  if (doc == null) return const {};
  final found = <String, String>{};
  for (final section in [
    'dependencies',
    'dev_dependencies',
    if (overrides) 'dependency_overrides',
  ]) {
    _pathEntries(doc[section]).forEach((name, path) {
      if (path != null) {
        found[name] = path;
      } else if (section == 'dependency_overrides') {
        found.remove(name);
      }
    });
  }
  return found;
}

/// The `dependency_overrides:` of `<dir>/pubspec.yaml`: name -> path, or null
/// for an override that is not a path dependency.
Map<String, String?> _declaredOverrides(String dir) =>
    _pathEntries(_loadPubspec(dir, null)?['dependency_overrides']);

Map<String, String?> _pathEntries(Object? deps) => deps is! Map
    ? const {}
    : {
        for (final e in deps.entries)
          '${e.key}':
              e.value is Map &&
                  (e.value as Map)['path'] is String &&
                  !(e.value as Map).containsKey('git')
              ? (e.value as Map)['path'] as String
              : null,
      };

YamlMap? _loadPubspec(String dir, void Function(String message)? warn) {
  final pubspec = File('$dir/pubspec.yaml');
  if (!pubspec.existsSync()) return null;
  try {
    final doc = loadYaml(pubspec.readAsStringSync());
    return doc is YamlMap ? doc : null;
  } on YamlException catch (e) {
    (warn ?? stderr.writeln)(
      'warning: cannot parse ${pubspec.path}: ${e.message}',
    );
    return null;
  }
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

  // Pub applies the root's overrides wherever a package is used, and ignores
  // those declared by depended-on packages.
  final rootOverrides = {
    for (final e in _declaredOverrides(base).entries)
      e.key: e.value == null ? null : _normalize(e.value!),
  };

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
    if (dirFromRoot != '.') {
      rootOverrides.forEach((name, dir) {
        if (dir == null) {
          deps.remove(name);
        } else if (Directory('$base/$dir').existsSync()) {
          deps[name] = dir;
        }
      });
    }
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
      visit(
        dir,
        declaredPathDependencies('$base/$dir', overrides: false),
        depKeys,
      );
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
