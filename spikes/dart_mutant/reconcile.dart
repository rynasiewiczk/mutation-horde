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
  final report =
      jsonDecode(File(inPath).readAsStringSync()) as Map<String, dynamic>;

  final files = <String, dynamic>{};
  final taken = <String>{};
  var matched = 0, generated = 0;
  for (final MapEntry(key: rawPath, value: file)
      in (report['files'] as Map<String, dynamic>).entries) {
    final path = rawPath.replaceAll(r'\', '/');
    final source = File(path).readAsStringSync();
    final mutants = <Map<String, dynamic>>[];
    for (final m
        in (file as Map<String, dynamic>)['mutants'] as List<dynamic>) {
      final mutant = Map<String, dynamic>.of(m as Map<String, dynamic>);
      final expected = applyMutant(source, mutant);
      final event = tested.where((e) {
        if (e['file'] != path || taken.contains(e['mutant']['id']))
          return false;
        final [p, end] = (e['offsets'] as List<dynamic>).cast<int>();
        return source.substring(0, p) +
                (e['mutant']['replacement'] as String) +
                source.substring(end) ==
            expected;
      }).firstOrNull;
      if (event != null) {
        mutant['id'] = event['mutant']['id'];
        matched++;
      } else {
        final start = mutant['location']['start'];
        mutant['id'] =
            '$path:${start['line']}:${start['column']}:${mutant['replacement']}';
        generated++;
      }
      taken.add(mutant['id'] as String);
      mutants.add(mutant);
    }
    files[path] = {...file, 'mutants': mutants};
  }
  File(outPath).writeAsStringSync(
    const JsonEncoder.withIndent('  ').convert({...report, 'files': files}),
  );
  File(eventsPath).writeAsStringSync(
    '${jsonEncode({'type': 'runFinished', 'report': outPath})}\n',
    mode: FileMode.append,
  );
  print('reconcile: $matched ids from events, $generated generated');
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

int _offset(String source, Map<String, dynamic> pos) {
  var offset = 0;
  for (var line = 1; line < (pos['line'] as int); line++) {
    offset = source.indexOf('\n', offset) + 1;
  }
  return offset + (pos['column'] as int) - 1;
}
