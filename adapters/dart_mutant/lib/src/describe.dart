import 'dart:convert';

import 'tree_hash.dart';

/// The adapter's id in `describe` output.
const adapterId = 'dart_mutant';

/// The version in `dart_mutant --version` output (`dart_mutant 0.5.1`), or
/// null when there is none.
String? toolVersionFrom(String output) =>
    RegExp(r'dart_mutant\s+(\S+)').firstMatch(output)?.group(1);

/// The version at the start of `Platform.version`.
String sdkVersionFrom(String platformVersion) =>
    platformVersion.trim().split(RegExp(r'\s+')).first;

/// The effective mutator set for dart_mutant arguments [extra]: the sorted
/// `--operators` list, or `all`, dart_mutant's default (what `all` covers is
/// pinned by the tool version).
List<String> mutatorsFrom(List<String> extra) {
  for (var i = 0; i < extra.length; i++) {
    final arg = extra[i];
    final value = arg.startsWith('--operators=')
        ? arg.substring('--operators='.length)
        : arg == '--operators' && i + 1 < extra.length
        ? extra[i + 1]
        : null;
    if (value != null) {
      return value.split(',').where((s) => s.isNotEmpty).toList()..sort();
    }
  }
  return ['all'];
}

/// The `describe` fingerprint key for the ignore rules file; the controller
/// records it as `describe.ignoreFile`, so editing the file reads as a
/// config change.
const ignoreFingerprintKey = 'ignoreFile';

/// The fingerprint value of the rules file's [bytes]; `none` when it does
/// not exist.
String ignoreFingerprint(List<int>? bytes) =>
    bytes == null ? 'none' : contentHash(bytes);

/// The protocol's `describe` document. [inputs] are the files whose change
/// makes it stale; the tool is left out when its version is unknown.
/// [fingerprint] holds other resolved run inputs.
String describeJson({
  required String adapterVersion,
  required String? toolVersion,
  required String sdkVersion,
  required List<String> mutators,
  required List<String> inputs,
  Map<String, String> fingerprint = const {},
  List<String> inputGlobs = const [],
}) => jsonEncode({
  'adapter': {'id': adapterId, 'version': adapterVersion},
  if (toolVersion != null)
    'tool': {'name': 'dart_mutant', 'version': toolVersion},
  'sdk': {'name': 'dart', 'version': sdkVersion},
  'mutators': mutators,
  'inputs': inputs,
  if (inputGlobs.isNotEmpty) 'inputGlobs': inputGlobs,
  if (fingerprint.isNotEmpty) 'fingerprint': fingerprint,
});
