// Prints the adapter's `listTargets` document: each lib/ file and folder with
// the tests that import it, directly or transitively.
//
//   dart run <adapter>/bin/list_targets.dart [--workspace DIR]
import 'dart:convert';
import 'dart:io';

import '../lib/src/related.dart';

const _package = 'photomatch_fieldtest';

void main(List<String> args) {
  final i = args.indexOf('--workspace');
  final root = i >= 0 && i + 1 < args.length ? args[i + 1] : '.';
  stdout.writeln(jsonEncode(listTargets(root, package: _package)));
}
