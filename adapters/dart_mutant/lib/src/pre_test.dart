import 'diff.dart';
import 'lcov.dart';
import 'scope.dart';
import 'shim_coverage.dart';
import 'shim_ignore.dart';

/// What the shim does with one mutant before any test runs.
sealed class PreTest {
  const PreTest();
}

/// The mutant is left out of the run: never tested, never reported.
class DropMutant extends PreTest {
  const DropMutant();
}

/// The mutant is not tested but is reported with [event] (Ignored or NoCoverage).
class SkipMutant extends PreTest {
  const SkipMutant(this.event);

  final Map<String, Object?> event;
}

/// The mutant's tests run.
class RunMutant extends PreTest {
  const RunMutant();
}

/// Decides [edit] (taken against [baseline], the unmutated file text).
///
/// dart_mutant generates every mutant and has no per-mutator switch, so a
/// mutator the workspace excludes (or a mutant outside the changed lines) is
/// dropped here, before the tests run. Ignore rules and coverage then apply
/// only to the mutants that remain. [ignores] and [coverage] are read only for
/// a mutant that was not already dropped, since each loads a file.
PreTest preTest(
  Edit edit,
  String baseline, {
  MutatorSelection? selection,
  ChangedLines? changed,
  ShimIgnores? Function()? ignores,
  LcovCoverage? Function()? coverage,
}) {
  if (outsideChangedLines(edit, baseline, changed) ||
      mutatorExcluded(edit, baseline, selection)) {
    return const DropMutant();
  }
  final skip = skipEvent(
    edit,
    baseline,
    ignores: ignores?.call(),
    coverage: coverage?.call(),
  );
  return skip == null ? const RunMutant() : SkipMutant(skip);
}
