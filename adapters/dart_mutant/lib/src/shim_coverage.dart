import 'dart:io';

import 'diff.dart';
import 'lcov.dart';
import 'shim_ignore.dart';

/// The environment variable holding the absolute path of the shard's lcov
/// file. Absent means every mutant is tested (no coverage, or an audit run).
const lcovEnv = 'MUTATION_LCOV';

/// The statusReason of a NoCoverage mutant.
const notReachedReason = 'not reached by the selected tests';

/// The coverage a baseline run left, or why there is none.
class CoverageLoad {
  const CoverageLoad.available(LcovCoverage this.coverage) : warning = null;
  const CoverageLoad.unavailable(String this.warning) : coverage = null;

  /// Null when [warning] says why every mutant must be tested.
  final LcovCoverage? coverage;
  final String? warning;

  bool get unavailable => coverage == null;
}

/// Reads [lcov] (null when the file is missing) taken in [workspace]. A
/// missing, empty or truncated report is unavailable, never "nothing hit".
CoverageLoad loadCoverage(String? lcov, {required String workspace}) {
  if (lcov == null || lcov.trim().isEmpty) {
    return const CoverageLoad.unavailable(
      'coverage unavailable: the baseline wrote no lcov report; '
      'testing every mutant',
    );
  }
  final parsed = parseLcov(lcov, workspace: workspace);
  if (parsed.failed) {
    return const CoverageLoad.unavailable(
      'coverage unavailable: the lcov report is truncated; '
      'testing every mutant',
    );
  }
  return CoverageLoad.available(parsed);
}

/// The `mutantTested` event for [edit] when no line it touches was reached
/// by the selected tests, or null when its tests must run. [baseline] is the
/// unmutated file text; any hit line of the edit's span keeps it covered.
Map<String, Object?>? noCoverageEvent(
  Edit edit,
  String baseline,
  LcovCoverage? coverage,
) {
  if (coverage == null) return null;
  final first = position(baseline, edit.start)['line']!;
  final lastOffset = edit.end > edit.start ? edit.end - 1 : edit.start;
  final last = position(baseline, lastOffset)['line']!;
  if (!coverage.rangeUnreached(edit.file, first, last)) return null;
  return {
    'type': 'mutantTested',
    'file': edit.file,
    'mutant': {
      ...edit.mutant(baseline, 'NoCoverage'),
      'statusReason': notReachedReason,
    },
  };
}

/// The event for a mutant the shim skips without running its tests, or null
/// when they must run. An ignore wins over coverage, so an ignored mutant on
/// an unhit line stays Ignored.
Map<String, Object?>? skipEvent(
  Edit edit,
  String baseline, {
  ShimIgnores? ignores,
  LcovCoverage? coverage,
}) =>
    ignoredEvent(edit, baseline, ignores) ??
    noCoverageEvent(edit, baseline, coverage);

/// Removes the lcov report a package's earlier test run left, so a baseline
/// that writes none reads as unavailable rather than as the old coverage.
void deleteStaleLcov(String packageRoot) {
  final file = File('$packageRoot/coverage/lcov.info');
  if (file.existsSync()) file.deleteSync();
}

/// Moves the lcov a baseline run just wrote in [packageRoot] to [to] and
/// returns its text, or null when the run wrote none. Moving it keeps a later
/// run that dies before writing one from passing for this run's. [to]'s
/// directory is created: with one baseline run nothing else makes it, since
/// only flutter's --file-reporter does, and that is passed for two or more.
String? stashLcov(String packageRoot, String to) {
  final file = File('$packageRoot/coverage/lcov.info');
  if (!file.existsSync()) return null;
  final text = file.readAsStringSync();
  File(to).parent.createSync(recursive: true);
  File(to).writeAsStringSync(text);
  file.deleteSync();
  return text;
}
