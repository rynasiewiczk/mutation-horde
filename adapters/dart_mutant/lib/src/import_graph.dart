// The reverse import graph of a package's lib/ and test/ files, shared by
// tool/related_tests.dart and tool/mutation/tree.dart. Paths are relative to
// the package root, with forward slashes.
import 'dart:io';

final _importRe = RegExp(
  r'''^\s*(?:import|export|part)\s+['"]([^'"]+)['"]''',
  multiLine: true,
);

/// file -> files that import, export or `part` it, over every .dart file under
/// `<root>/lib` and `<root>/test`. Only edges to this [package] are kept.
Map<String, Set<String>> reverseImportGraph(
  String root, {
  required String package,
}) {
  final base = root.replaceAll(r'\', '/');
  final graph = <String, Set<String>>{};
  for (final dir in ['lib', 'test']) {
    final d = Directory('$base/$dir');
    if (!d.existsSync()) continue;
    for (final entity in d.listSync(recursive: true)) {
      if (entity is! File || !entity.path.endsWith('.dart')) continue;
      final from = entity.path.replaceAll(r'\', '/').substring(base.length + 1);
      for (final match in _importRe.allMatches(entity.readAsStringSync())) {
        final target = _resolve(from, match.group(1)!, package);
        if (target != null) (graph[target] ??= <String>{}).add(from);
      }
    }
  }
  return graph;
}

/// [files] plus every file that reaches one of them through any import chain.
Set<String> dependentsOf(Map<String, Set<String>> graph, Set<String> files) {
  final affected = <String>{...files};
  final queue = [...files];
  while (queue.isNotEmpty) {
    for (final importer in graph[queue.removeLast()] ?? const <String>{}) {
      if (affected.add(importer)) queue.add(importer);
    }
  }
  return affected;
}

/// The `test/**_test.dart` files among [files], sorted.
List<String> testsAmong(Iterable<String> files) =>
    files
        .where((p) => p.startsWith('test/') && p.endsWith('_test.dart'))
        .toList()
      ..sort();

String? _resolve(String from, String uri, String package) {
  if (uri.startsWith('package:$package/')) {
    return 'lib/${uri.substring('package:$package/'.length)}';
  }
  if (uri.contains(':')) return null; // dart:, other packages
  final segments = from.split('/')..removeLast();
  for (final part in uri.split('/')) {
    if (part == '..') {
      segments.removeLast();
    } else if (part != '.') {
      segments.add(part);
    }
  }
  return segments.join('/');
}
