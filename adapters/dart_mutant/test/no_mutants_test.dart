import 'package:test/test.dart';

import '../lib/src/no_mutants.dart';
import '../lib/src/report_merge.dart';

void main() {
  const file = 'lib/navigation/external_maps_uris.dart';

  test('dart_mutant saying no mutations were generated is an empty file', () {
    final report = noMutantsReport(
      'INFO parsing complete files=1 mutations=0\n'
      'No mutations generated. Your code might be too simple!\n',
      file,
      () => 'const a = 1;',
    );
    expect(report, {
      ...defaultReportHead,
      'files': {
        file: {
          'language': 'dart',
          'source': 'const a = 1;',
          'mutants': <Object?>[],
        },
      },
    });
  });

  test('output without that line is no evidence: null, so the file fails', () {
    expect(noMutantsReport('thread main panicked', file, () => ''), isNull);
    expect(noMutantsReport('', file, () => ''), isNull);
  });

  test('the empty file merges alongside a real report', () {
    final merged = mergeReports([
      FileOutcome(
        shardRoot: '/s1',
        file: file,
        report: noMutantsReport('No mutations generated.', file, () => ''),
      ),
    ]);
    expect((merged['files'] as Map).keys, [file]);
    expect(merged['failedFiles'], isEmpty);
  });
}
