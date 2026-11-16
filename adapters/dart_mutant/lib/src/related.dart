import 'dart:io';

import '../../../../import_graph.dart';

/// Test files (`test/**_test.dart`) that reach [target] through any import
/// chain. [target] is a workspace-relative `/` path to a file or a folder;
/// a folder yields the union over the `.dart` files beneath it.
List<String> relatedTestsFor(
  Map<String, Set<String>> graph,
  String target,
  List<String> libFiles,
) {
  final prefix = target.endsWith('/') ? target : '$target/';
  final files = libFiles
      .where((f) => f == target || f.startsWith(prefix))
      .toSet();
  return testsAmong(dependentsOf(graph, files));
}

/// The `listTargets` document: every `lib/` file and folder under [appRoot]
/// with its related tests. Paths are relative to [appRoot].
List<Map<String, Object>> listTargets(
  String appRoot, {
  required String package,
}) {
  final base = appRoot.replaceAll(r'\', '/');
  final lib = Directory('$base/lib');
  final libFiles = <String>[
    if (lib.existsSync())
      for (final e in lib.listSync(recursive: true))
        if (e is File && e.path.endsWith('.dart'))
          e.path.replaceAll(r'\', '/').substring(base.length + 1),
  ]..sort();
  final folders = <String>{
    for (final f in libFiles)
      for (var i = f.indexOf('/'); i >= 0; i = f.indexOf('/', i + 1))
        f.substring(0, i),
  }.toList()..sort();
  final graph = reverseImportGraph(base, package: package);
  return [
    for (final t in [...folders, ...libFiles])
      {'target': t, 'tests': relatedTestsFor(graph, t, libFiles)},
  ];
}
