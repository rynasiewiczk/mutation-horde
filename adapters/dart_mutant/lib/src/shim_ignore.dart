import 'dart:convert';
import 'dart:io';

import 'diff.dart';
import 'ignore_markers.dart';
import 'ignore_match.dart';
import 'ignore_rules.dart';

/// The environment variable holding the rules file's absolute path. Absent
/// means ignores are disabled for the run: no rules, no markers, no guard.
const ignoreFileEnv = 'MUTATION_IGNORE_FILE';

/// Set to `1` by the controller for an audit run (ADR 0027, `audit`
/// capability): ignores are still matched, but every mutant is tested.
const auditEnv = 'MUTATION_AUDIT';

/// Whether [env] asks for an audit run.
bool auditRequested(Map<String, String> env) => env[auditEnv] == '1';

/// The ignores a shim applies: the parsed rules file (markers are read per
/// mutant from the baseline snapshot).
class ShimIgnores {
  ShimIgnores(this.rules);

  final List<IgnoreRule> rules;
}

/// The ignores enabled by [env], or null when [ignoreFileEnv] is unset.
/// [read] returns the file's text, or null when it does not exist.
ShimIgnores? loadShimIgnores(
  Map<String, String> env, {
  required String? Function(String path) read,
}) {
  final path = env[ignoreFileEnv];
  if (path == null) return null;
  return ShimIgnores(parseIgnoreRules(read(path)).rules);
}

/// The `mutantTested` event for an ignored [edit], or null when no ignore
/// covers it (or [ignores] is null) and its tests must run. [baseline] is the
/// unmutated file text: the file on disk holds the mutant, which may have
/// altered the very marker that covers it.
Map<String, Object?>? ignoredEvent(
  Edit edit,
  String baseline,
  ShimIgnores? ignores,
) {
  if (ignores == null) return null;
  final match = matchIgnore(
    edit,
    source: baseline,
    markers: parseIgnoreMarkers(edit.file, baseline),
    rules: ignores.rules,
  );
  if (match == null) return null;
  return {
    'type': 'mutantTested',
    'file': edit.file,
    'source': match.source,
    'mutant': {
      ...edit.mutant(baseline, 'Ignored'),
      'statusReason': ignoredReason(match),
    },
  };
}

/// An Ignored mutant's statusReason: the ignore's reason and where it is.
String ignoredReason(IgnoreMatch match) =>
    '${match.reason} (ignored by ${match.source})';

/// Copies the real tree's rules file [real] into [scratch] once, at run
/// start, and returns the copy's absolute path: the shim, reconcile and the
/// warnings all read it, so an edit to [real] during the run changes nothing.
/// A missing [real] gives a path that does not exist (no rules; markers still
/// apply).
String snapshotIgnoreFile(String real, String scratch) {
  final copy = File('$scratch/${real.replaceAll(r'\', '/').split('/').last}');
  final source = File(real);
  if (source.existsSync()) source.copySync(copy.path);
  return copy.absolute.path.replaceAll(r'\', '/');
}

/// The environment variable holding the workspace's mutator selection as
/// `{"include":[globs],"exclude":[globs]}` (`mutatorSelection` capability).
const mutatorsEnv = 'MUTATION_MUTATORS';

/// Which mutators a run generates: a mutant is kept when it matches [include]
/// (empty means all) and does not match [exclude]; exclude wins.
class MutatorSelection {
  MutatorSelection({this.include = const [], this.exclude = const []});

  /// Parses the controller's JSON; throws [FormatException] when malformed.
  factory MutatorSelection.parse(String json) {
    final decoded = jsonDecode(json);
    if (decoded is! Map) {
      throw const FormatException('mutators: expected a JSON object');
    }
    List<String> list(String key) {
      final value = decoded[key];
      if (value == null) return const [];
      if (value is! List || value.any((g) => g is! String)) {
        throw FormatException('mutators.$key: expected a list of strings');
      }
      return value.cast<String>();
    }
    return MutatorSelection(include: list('include'), exclude: list('exclude'));
  }

  /// The selection named by [env], or null when [mutatorsEnv] is unset.
  static MutatorSelection? fromEnv(Map<String, String> env) {
    final json = env[mutatorsEnv];
    return json == null ? null : MutatorSelection.parse(json);
  }

  final List<String> include;
  final List<String> exclude;
}

/// Whether [selection] leaves [edit] (taken against [baseline], the unmutated
/// file text) out of the run; false when [selection] is null.
bool mutatorExcluded(Edit edit, String baseline, MutatorSelection? selection) {
  if (selection == null) return false;
  bool any(List<String> globs) =>
      globs.any((g) => mutatorGlobMatches(g, edit, baseline));
  if (any(selection.exclude)) return true;
  return selection.include.isNotEmpty && !any(selection.include);
}
