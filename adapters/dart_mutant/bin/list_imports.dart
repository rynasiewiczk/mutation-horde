// Prints the adapter's `listImports` document: a JSON object of each lib/ and
// test/ file to the in-package files it imports, exports or `part`s. Paths are
// relative to the workspace, with forward slashes. `path:` dependencies' lib/
// files are included (see path_dependencies.dart).
//
//   dart run <adapter>/bin/list_imports.dart --package NAME [--workspace DIR]
import 'dart:convert';
import 'dart:io';

import '../lib/src/path_dependencies.dart';

/// The value after [flag], null when absent; a flag with no value is an error.
String? _value(List<String> args, String flag) {
  final i = args.indexOf(flag);
  if (i < 0) return null;
  if (i + 1 >= args.length) {
    stderr.writeln('$flag needs a value');
    exit(64);
  }
  return args[i + 1];
}

void main(List<String> args) {
  final package = _value(args, '--package');
  if (package == null) {
    stderr.writeln('--package is required');
    exit(64);
  }
  final root = _value(args, '--workspace') ?? '.';
  stdout.writeln(jsonEncode(_document(root, package)));
}

/// The forward graph with its keys and imports sorted, so the output is stable.
Map<String, List<String>> _document(String root, String package) {
  final graph = forwardGraphWithPathDependencies(root, package: package);
  final files = graph.keys.toList()..sort();
  return {for (final f in files) f: graph[f]!.toList()..sort()};
}
