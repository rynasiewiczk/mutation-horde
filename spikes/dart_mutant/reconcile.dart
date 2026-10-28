// Spike: the adapter's end-of-run step for dart_mutant.
//   dart run reconcile.dart <events.ndjson> <dart_mutant report.json> <out report.json>
// Run from mobile/app: report paths are relative to it.
//
// Rewrites the report so the controller can reconcile by id: each report
// mutant takes the id of the live event whose diff yields the same mutated
// source; a mutant with no event gets a unique id from its location. File keys
// use '/'. Appends runFinished{report} to the events file.
// ignore_for_file: avoid_print
import 'dart:convert';
import 'dart:io';

void main(List<String> args) {
  final [eventsPath, inPath, outPath] = args;
  final tested = [
    for (final line in File(eventsPath).readAsLinesSync())
      if (line.isNotEmpty) jsonDecode(line) as Map<String, dynamic>,
  ].where((e) => e['type'] == 'mutantTested').toList();
  // A mutant whose shim dart_mutant killed on timeout has mutantStarted only.
  // Its id encodes the diff (file:start:end:base64 replacement), which is
  // enough to match the report's Timeout mutant.
  final testedIds = {for (final e in tested) e['mutant']['id']};
  for (final line in File(eventsPath).readAsLinesSync()) {
    if (line.isEmpty) continue;
    final e = jsonDecode(line) as Map<String, dynamic>;
    final id = e['id'] as String?;
    if (e['type'] != 'mutantStarted' || id == null || testedIds.contains(id)) {
      continue;
    }
    final parts = id.split(':');
    tested.add({
      'file': parts.sublist(0, parts.length - 3).join(':'),
      'offsets': [
        int.parse(parts[parts.length - 3]),
        int.parse(parts[parts.length - 2]),
      ],
      'startedOnly': true,
      'mutant': {
        'id': id,
        'replacement': utf8.decode(base64Url.decode(parts.last)),
      },
    });
  }
  final report =
      jsonDecode(File(inPath).readAsStringSync()) as Map<String, dynamic>;

  final files = <String, dynamic>{};
  final taken = <String>{};
  var matched = 0, generated = 0, disagree = 0, reclassified = 0;
  var unmatchedButSource = 0, normalised = 0, startedOnly = 0;
  for (final MapEntry(key: rawPath, value: file)
      in (report['files'] as Map<String, dynamic>).entries) {
    final path = rawPath.replaceAll(r'\', '/');
    final source = File(path).readAsStringSync();
    final mutants = <Map<String, dynamic>>[];
    for (final m
        in (file as Map<String, dynamic>)['mutants'] as List<dynamic>) {
      final mutant = Map<String, dynamic>.of(m as Map<String, dynamic>);
      final start = mutant['location']['start'] as Map<String, dynamic>;
      // Matched by file, start location and replacement, both sides in the
      // shim's minimal-diff form: dart_mutant's token range can include text it
      // keeps (`(x)` -> `(true)`), which moves the start and the replacement.
      // The end is not used.
      final expected = applyMutant(source, mutant);
      final (minStart, minReplacement) = minimalDiff(source, expected);
      if (minReplacement != mutant['replacement'] ||
          minStart != _offset(source, start)) {
        normalised++;
      }
      final event = tested.where((e) {
        if (e['file'] != path || taken.contains(e['mutant']['id'])) {
          return false;
        }
        return (e['offsets'] as List<dynamic>).first == minStart &&
            e['mutant']['replacement'] == minReplacement;
      }).firstOrNull;
      // Cross-check only: the event whose diff yields the same mutated source.
      final bySource = tested.where((e) {
        if (e['file'] != path) return false;
        final [p, end] = (e['offsets'] as List<dynamic>).cast<int>();
        return source.substring(0, p) +
                (e['mutant']['replacement'] as String) +
                source.substring(end) ==
            expected;
      }).firstOrNull;
      if (event != null) {
        mutant['id'] = event['mutant']['id'];
        matched++;
        if (event['startedOnly'] == true) startedOnly++;
        if (bySource?['mutant']['id'] != event['mutant']['id']) disagree++;
        if (event['compileError'] == true && mutant['status'] == 'Killed') {
          mutant['status'] = 'CompileError';
          mutant['statusReason'] = 'compile error in the test output';
          reclassified++;
        }
      } else {
        mutant['id'] =
            '$path:${start['line']}:${start['column']}:${mutant['replacement']}';
        generated++;
        if (bySource != null) unmatchedButSource++;
      }
      taken.add(mutant['id'] as String);
      mutants.add(mutant);
    }
    // dart_mutant omits `source`, which the schema requires.
    files[path] = {...file, 'source': source, 'mutants': mutants};
  }
  File(outPath).writeAsStringSync(
    const JsonEncoder.withIndent('  ').convert({...report, 'files': files}),
  );
  File(eventsPath).writeAsStringSync(
    '${jsonEncode({'type': 'runFinished', 'report': outPath})}\n',
    mode: FileMode.append,
  );
  print(
    'reconcile: $matched ids from events, $generated generated, '
    '$normalised needed the minimal-diff form, $disagree disagree with the '
    'source match, $unmatchedButSource unmatched but found by source, '
    '$reclassified reclassified as CompileError, $startedOnly matched to a '
    'mutantStarted with no result',
  );
}

/// The source with a report mutant applied; Stryker columns are 1-based, end exclusive.
String applyMutant(String source, Map<String, dynamic> m) {
  final loc = m['location'] as Map<String, dynamic>;
  return source.substring(
        0,
        _offset(source, loc['start'] as Map<String, dynamic>),
      ) +
      (m['replacement'] as String? ?? '') +
      source.substring(_offset(source, loc['end'] as Map<String, dynamic>));
}

/// The start offset and inserted text of the smallest edit turning [a] into [b].
(int, String) minimalDiff(String a, String b) {
  var p = 0;
  while (p < a.length && p < b.length && a[p] == b[p]) {
    p++;
  }
  var s = 0;
  while (s < a.length - p &&
      s < b.length - p &&
      a[a.length - 1 - s] == b[b.length - 1 - s]) {
    s++;
  }
  return (p, b.substring(p, b.length - s));
}

int _offset(String source, Map<String, dynamic> pos) {
  var offset = 0;
  for (var line = 1; line < (pos['line'] as int); line++) {
    offset = source.indexOf('\n', offset) + 1;
  }
  return offset + (pos['column'] as int) - 1;
}
