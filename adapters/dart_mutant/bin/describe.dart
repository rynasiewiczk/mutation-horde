// Prints the adapter's `describe` document (see ../README.md):
//
//   dart run <adapter>/bin/describe.dart [-- dart_mutant args]
//
// The adapter version is a hash of the adapter's own bin/ and lib/, so any
// change to the adapter code reads as a new version.
import 'dart:io';

import '../lib/src/describe.dart';
import '../lib/src/ignore_rules.dart';
import '../lib/src/tree_hash.dart';

void main(List<String> args) {
  final dash = args.indexOf('--');
  final extra = dash < 0 ? <String>[] : args.sublist(dash + 1);
  final adapterRoot = File.fromUri(Platform.script).parent.parent.path;
  final version = Process.runSync('dart_mutant', [
    '--version',
  ], runInShell: true);
  final tool = _which('dart_mutant');
  stdout.writeln(
    describeJson(
      adapterVersion: treeHash([adapterRoot], dirs: const ['bin', 'lib']),
      toolVersion: version.exitCode == 0
          ? toolVersionFrom('${version.stdout}')
          : null,
      sdkVersion: sdkVersionFrom(Platform.version),
      mutators: mutatorsFrom(extra),
      inputs: [Platform.resolvedExecutable, ?tool],
      // Run from the workspace root, where the rules file lives.
      // The controller caches this output; a glob (unlike `inputs`) also
      // sees the rules file appear or disappear, and re-describes then.
      inputGlobs: const [ignoreRulesFileName],
      fingerprint: {
        ignoreFingerprintKey: ignoreFingerprint(_bytes(ignoreRulesFileName)),
      },
    ),
  );
}

List<int>? _bytes(String path) {
  final f = File(path);
  return f.existsSync() ? f.readAsBytesSync() : null;
}

/// The first `dart_mutant` executable on PATH, or null.
String? _which(String name) {
  final r = Process.runSync(Platform.isWindows ? 'where' : 'which', [name]);
  if (r.exitCode != 0) return null;
  final first = '${r.stdout}'.split(RegExp(r'\r?\n')).first.trim();
  return first.isEmpty ? null : first;
}
