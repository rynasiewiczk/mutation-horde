// Reads the Stryker-format JSON reports dart_mutant writes and run.sh keeps as
// <reports-dir>/<utc-timestamp>_<folder>.json.
import 'dart:convert';

/// A mutant the tests did not kill.
class Survivor {
  const Survivor({
    required this.file,
    required this.line,
    required this.column,
    required this.mutator,
    required this.replacement,
    required this.description,
  });

  /// Relative to the package root, forward slashes, starting at `lib/`.
  final String file;
  final int line;
  final int column;
  final String mutator;
  final String replacement;
  final String description;
}

/// The Survived mutants in a report, ordered by file, then line.
List<Survivor> survivorsIn(String reportJson) {
  final files =
      (jsonDecode(reportJson) as Map<String, Object?>)['files']
          as Map<String, Object?>? ??
      const {};
  final survivors = <Survivor>[];
  for (final MapEntry(key: path, value: entry) in files.entries) {
    final mutants = (entry as Map<String, Object?>)['mutants'] as List? ?? [];
    for (final m in mutants.cast<Map<String, Object?>>()) {
      if (m['status'] != 'Survived') continue;
      final start =
          (m['location'] as Map<String, Object?>)['start']
              as Map<String, Object?>;
      survivors.add(
        Survivor(
          file: _libRelative(path),
          line: start['line'] as int,
          column: start['column'] as int,
          mutator: m['mutatorName'] as String? ?? '',
          replacement: m['replacement'] as String? ?? '',
          description: m['description'] as String? ?? '',
        ),
      );
    }
  }
  return survivors..sort(
    (a, b) =>
        a.file != b.file ? a.file.compareTo(b.file) : a.line.compareTo(b.line),
  );
}

final _reportName = RegExp(r'^(\d{8}T\d{6}Z)_(.+)\.json$');

/// The newest of [fileNames] stored for [folder] (e.g. `lib/navigation`), or
/// null. The UTC timestamp prefix sorts lexically.
String? newestReportFor(String folder, Iterable<String> fileNames) {
  final key = folder.replaceAll('/', '_');
  String? newest;
  for (final name in fileNames) {
    final match = _reportName.firstMatch(name);
    if (match == null || match[2] != key) continue;
    if (newest == null || name.compareTo(newest) > 0) newest = name;
  }
  return newest;
}

/// dart_mutant mixes separators (`lib/navigation\x.dart`) and may give
/// absolute paths; keep the part from `lib/` on.
String _libRelative(String path) {
  final p = path.replaceAll(r'\', '/');
  if (p.startsWith('lib/')) return p;
  final i = p.lastIndexOf('/lib/');
  return i < 0 ? p : p.substring(i + 1);
}
