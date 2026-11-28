import 'diff.dart';
import 'event_merge.dart';
import 'ignore_markers.dart';
import 'ignore_match.dart';
import 'ignore_rules.dart';
import 'scope.dart' show matchesGlob;

/// The `warning` event lines for a merged [report]: every invalid rule or
/// marker, then every stale one. A rule or marker is stale when it could
/// apply to a file the report covers yet covers none of its mutants; "covered"
/// means present in the merged report, so a rule used by any shard is in use.
///
/// A path rule applies when its glob matches a covered file; a call rule when
/// its method name is called in one. Markers are read from each file's
/// `source`, the text the mutants were made from.
List<String> ignoreWarnings({
  required Map<String, Object?> report,
  required IgnoreRules rules,
}) {
  final invalid = <IgnoreProblem>[...rules.problems];
  final stale = <IgnoreProblem>[];
  final used = <String>{};
  final files = (report['files'] as Map? ?? const {}).cast<String, Object?>();
  final sources = <String, String>{};
  for (final MapEntry(key: path, value: raw) in files.entries) {
    final file = raw as Map;
    final source = file['source'] as String? ?? '';
    sources[path] = source;
    final markers = parseIgnoreMarkers(path, source);
    invalid.addAll(markers.problems);
    for (final m in file['mutants'] as List? ?? const []) {
      final mutant = (m as Map).cast<String, dynamic>();
      final edit = minimalEdit(path, source, applyMutant(source, mutant));
      for (final match in matchIgnores(
        edit,
        source: source,
        markers: markers,
        rules: rules.rules,
      )) {
        used.add(match.source);
      }
    }
    for (final marker in markers.markers) {
      if (!used.contains(marker.source)) {
        stale.add(IgnoreProblem(marker.source, 'marker covers no mutant'));
      }
    }
  }
  for (final rule in rules.rules) {
    if (used.contains(rule.source)) continue;
    final path = rule.path;
    final applies = path != null
        ? sources.keys.any((f) => matchesGlob(path, f))
        : sources.values.any(_calls(rule.call!).hasMatch);
    if (applies) {
      stale.add(IgnoreProblem(rule.source, 'rule matches no mutant'));
    }
  }
  return [
    for (final p in [...invalid, ...stale])
      warningEvent(p.message, source: p.source),
  ];
}

/// A call to the method a call pattern names, as source text.
RegExp _calls(String pattern) {
  final name = pattern.substring(pattern.lastIndexOf('.') + 1);
  final glob = name
      .split('')
      .map(
        (c) => switch (c) {
          '*' => r'\w*',
          '?' => r'\w',
          _ => RegExp.escape(c),
        },
      )
      .join();
  return RegExp('\\b$glob\\s*\\(');
}
