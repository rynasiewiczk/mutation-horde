import 'dart:convert';

import 'diff.dart' show Edit;

/// Env var naming the JSON file of a single-mutant run:
/// `{"id", "original", "flaky": [...]}`. Set by the controller only for such a run.
const rerunEnv = 'MUTATION_RERUN';

/// The one mutant a run tests, from the file [rerunEnv] names.
class RerunSignal {
  const RerunSignal({
    required this.id,
    required this.original,
    required this.flaky,
  });

  final String id;

  /// The text the mutant's span must still hold, so a file edited since the run is refused.
  final String original;

  /// Test ids the run before this one found flaky; the baseline tolerates them.
  final Set<String> flaky;

  /// Null when [env] has no [rerunEnv]. A file that cannot be read or is malformed
  /// throws [FormatException]: a re-run never falls back to a whole-file run.
  static RerunSignal? fromEnv(
    Map<String, String> env, {
    required String? Function(String path) read,
  }) {
    final path = env[rerunEnv];
    if (path == null) return null;
    final String? text;
    try {
      text = read(path);
    } on Object catch (e) {
      throw FormatException('$rerunEnv: cannot read $path: $e');
    }
    if (text == null) throw FormatException('$rerunEnv: cannot read $path.');
    final Object? json;
    try {
      json = jsonDecode(text);
    } on FormatException catch (e) {
      throw FormatException('$rerunEnv: $path is not JSON: ${e.message}');
    }
    if (json is! Map ||
        json['id'] is! String ||
        json['original'] is! String ||
        json['flaky'] is! List ||
        (json['flaky'] as List).any((e) => e is! String)) {
      throw FormatException(
        '$rerunEnv: $path must hold {"id": string, "original": string, "flaky": [string]}.',
      );
    }
    final id = json['id'] as String;
    final file = Edit.fromId(id)?.file;
    if (file == null)
      throw FormatException('$rerunEnv: id is not a mutant id.');
    if (file.startsWith('/') ||
        file.contains(r'\') ||
        file.contains(':') ||
        file.split('/').contains('..')) {
      throw FormatException(
        '$rerunEnv: the id\'s file must be a relative path inside the package.',
      );
    }
    return RerunSignal(
      id: id,
      original: json['original'] as String,
      flaky: (json['flaky'] as List).cast<String>().toSet(),
    );
  }
}
