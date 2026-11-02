import 'report_merge.dart';

/// dart_mutant's own statement that it found nothing to mutate; with it, it
/// writes no report file.
const _noMutations = 'No mutations generated';

/// An empty FileResult for [file] when dart_mutant's [output] positively says
/// it generated no mutations (e.g. its tree-sitter parser rejected the file);
/// [readSource] gives the file text the schema requires. Null otherwise, so
/// a crash that left no report still fails the file.
Map<String, dynamic>? noMutantsReport(
  String output,
  String file,
  String Function() readSource,
) {
  if (!output.contains(_noMutations)) return null;
  return {
    ...defaultReportHead,
    'files': {
      file: {
        'language': 'dart',
        'source': readSource(),
        'mutants': <Object?>[],
      },
    },
  };
}
