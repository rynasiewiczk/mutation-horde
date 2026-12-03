import 'dart:convert';

/// Workspace-relative name of the ignore rules file; also the prefix of every
/// rule's [IgnoreRule.source].
const ignoreRulesFileName = 'mutation-ignore.json';

/// One entry of [ignoreRulesFileName]: every mutant under [path] (a glob) or
/// inside a statement calling a method matching [call] is ignored, optionally
/// only when its diff text `original→replacement` matches one of [mutators].
class IgnoreRule {
  IgnoreRule({
    this.path,
    this.call,
    required this.mutators,
    required this.reason,
    required this.source,
  });

  /// Workspace-relative glob (from the folder holding the rules file); `**`
  /// spans folders, `*` stays within one.
  final String? path;

  /// `<method>` matches the method name on any target, including none;
  /// `<target glob>.<method>` (e.g. `*.dispose`) needs a target, so it does
  /// not match a bare `dispose()` call.
  final String? call;

  /// Globs over the diff text `original→replacement`; empty means any.
  final List<String> mutators;

  final String reason;

  /// `mutation-ignore.json#<index>`, shown wherever the ignore is reported.
  final String source;

  /// The rule's `auditIgnore` id: its file and content, not its index, so a
  /// rule inserted above it leaves the id unchanged across runs.
  String get auditId => [
    '$ignoreRulesFileName:${path != null ? 'path' : 'call'}=${path ?? call}',
    if (_patterns.isNotEmpty) 'mutators=${_patterns.join(',')}',
  ].join(' ');

  /// [mutators] trimmed, without empty entries, sorted: the same rule gives the
  /// same id whatever order its file lists them in.
  List<String> get _patterns =>
      [for (final m in mutators) m.trim()].where((m) => m.isNotEmpty).toList()
        ..sort();
}

/// A rule or marker the run cannot apply, reported as a warning.
class IgnoreProblem {
  IgnoreProblem(this.source, this.message);

  final String source;
  final String message;

  @override
  String toString() => '$source: $message';
}

class IgnoreRules {
  IgnoreRules(this.rules, this.problems, {this.malformed = false});

  final List<IgnoreRule> rules;
  final List<IgnoreProblem> problems;

  /// The file as a whole is unusable (not JSON, or not `{"rules": [...]}`):
  /// no rule applies and the run is partial. A single bad rule is only a
  /// problem; the others still apply.
  final bool malformed;
}

/// Parses the rules file's [text]; null means the file does not exist.
/// Invalid rules are dropped with a problem rather than failing the run,
/// since an ignore without a reason must never apply.
IgnoreRules parseIgnoreRules(String? text) {
  if (text == null) return IgnoreRules(const [], const []);
  final Object? json;
  try {
    json = jsonDecode(text);
  } on FormatException catch (e) {
    return IgnoreRules(const [], [
      IgnoreProblem(ignoreRulesFileName, 'not valid JSON: ${e.message}'),
    ], malformed: true);
  }
  final list = json is Map ? json['rules'] : null;
  if (list is! List) {
    return IgnoreRules(const [], [
      IgnoreProblem(ignoreRulesFileName, 'expected {"rules": [...]}'),
    ], malformed: true);
  }
  final rules = <IgnoreRule>[];
  final problems = <IgnoreProblem>[];
  for (var i = 0; i < list.length; i++) {
    final source = '$ignoreRulesFileName#$i';
    final entry = list[i];
    String? problem;
    if (entry is! Map) {
      problem = 'a rule must be an object';
    } else {
      final path = entry['path'];
      final call = entry['call'];
      final mutators = entry['mutators'] ?? const <Object?>[];
      final reason = entry['reason'];
      if ((path == null) == (call == null)) {
        problem = 'a rule needs exactly one of path and call';
      } else if ((path ?? call) is! String) {
        problem = 'path and call must be strings';
      } else if (mutators is! List || mutators.any((m) => m is! String)) {
        problem = 'mutators must be a list of strings';
      } else if (reason is! String || reason.trim().isEmpty) {
        problem = 'a rule needs a non-empty reason';
      } else {
        rules.add(
          IgnoreRule(
            path: path as String?,
            call: call as String?,
            mutators: mutators.cast<String>(),
            reason: reason.trim(),
            source: source,
          ),
        );
      }
    }
    if (problem != null) problems.add(IgnoreProblem(source, problem));
  }
  return IgnoreRules(rules, problems);
}

/// Why a run with these [rules] is partial: a file that cannot be read applies no
/// rule, so the score is not the one the user's ignores would give.
List<String> ignorePartialReasons(IgnoreRules rules) => [
  if (rules.malformed)
    '$ignoreRulesFileName is malformed; no ignore rule was applied',
];
