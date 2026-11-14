import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/diff.dart';
import '../lib/src/ignore_markers.dart';
import '../lib/src/ignore_match.dart';

/// The markers the IDE's "Ignore..." action writes (the Kotlin side reads the
/// same file in IgnoreMarkerTest) must match the mutant they were written for,
/// with the edit derived as reconcile derives it: `minimalEdit` of the report
/// mutant applied to the source.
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
      final mutant = {
        'location': c['location'],
        'replacement': c['replacement'],
      };
      final mutated = applyMutant(source, mutant);
      // The marker is the one line `marked` adds; add it to the mutated text
      // at the same place, so the edit is found in the marked file.
      final before = source.split('\n');
      final after = marked.split('\n');
      var at = 0;
      while (before[at] == after[at]) {
        at++;
      }
      final mutatedLines = mutated.split('\n')..insert(at, after[at]);
      final edit = minimalEdit(file, marked, mutatedLines.join('\n'));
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
