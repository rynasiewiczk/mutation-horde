// Prints the JSON the Dart Mutation Testing plugin renders: the lib/ folder
// tree with each folder's related tests and last run (see mutation_tree.dart).
//
//   dart run tool/mutation/tree.dart [--history FILE] [--reports-dir DIR]
//
// Run from mobile/app. Defaults match run.sh's.
import 'dart:convert';
import 'dart:io';

import 'mutation_tree.dart';

const _package = 'photomatch_fieldtest';

void main(List<String> args) {
  final TreeOptions options;
  try {
    options = parseTreeArgs(args);
  } on FormatException catch (e) {
    stderr.writeln(e.message);
    exit(64);
  }
  final pubspec = File('pubspec.yaml');
  if (!pubspec.existsSync() ||
      !pubspec.readAsStringSync().contains('name: $_package')) {
    stderr.writeln('Run from mobile/app.');
    exit(64);
  }
  final history = File(options.history);
  final tree = buildMutationTree(
    appRoot: Directory.current.path,
    package: _package,
    historyMarkdown: history.existsSync() ? history.readAsStringSync() : '',
    reportsDir: options.reportsDir,
  );
  stdout.writeln(const JsonEncoder.withIndent('  ').convert(tree));
}
