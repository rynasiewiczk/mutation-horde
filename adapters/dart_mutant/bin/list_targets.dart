// Prints the adapter's `listTargets` document: each lib/ file and folder with
// the tests that import it, directly or transitively.
//
//   dart run <adapter>/bin/list_targets.dart --package NAME [--workspace DIR]
import 'dart:convert';
import 'dart:io';

import '../lib/src/related.dart';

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
  stdout.writeln(jsonEncode(listTargets(root, package: package)));
}
