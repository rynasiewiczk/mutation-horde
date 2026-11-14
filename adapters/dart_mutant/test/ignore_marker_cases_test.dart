import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/diff.dart';
import '../lib/src/ignore_markers.dart';
import '../lib/src/ignore_match.dart';

/// The markers the IDE's "Ignore..." action writes (the Kotlin side reads the
/// same file in IgnoreMarkerTest) must match the mutant they were written for.
void main() {
  const file = 'lib/a.dart';
  final cases =
      jsonDecode(
            File('test/support/ignore_marker_cases.json').readAsStringSync(),
          )
          as List;
  for (final c in cases.cast<Map<String, dynamic>>()) {
    test('the inserted marker matches its own mutant: ${c['name']}', () {
      final source = c['source'] as String;
      final marked = c['expected'] as String;
      final location = c['location'] as Map<String, dynamic>;
      final startPos = location['start'] as Map<String, dynamic>;
      final endPos = location['end'] as Map<String, dynamic>;
      Map<String, dynamic> below(Map<String, dynamic> p) => {
        'line': (p['line'] as int) + 1,
        'column': p['column'],
      };
      final start = offsetOf(marked, below(startPos));
      final end = offsetOf(marked, below(endPos));
      expect(
        marked.substring(start, end),
        source.substring(offsetOf(source, startPos), offsetOf(source, endPos)),
      );
      final edit = Edit(
        file,
        start,
        end,
        marked.substring(start, end),
        c['replacement'] as String,
      );
      final markers = parseIgnoreMarkers(file, marked);
      expect(markers.problems, isEmpty);
      final match = matchIgnore(
        edit,
        source: marked,
        markers: markers,
        rules: const [],
      );
      expect(match, isNotNull);
      expect(match!.reason, c['reason']);
    });
  }
}
