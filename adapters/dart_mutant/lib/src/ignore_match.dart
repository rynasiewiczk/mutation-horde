import 'package:analyzer/dart/ast/ast.dart';
import 'package:analyzer/dart/ast/visitor.dart';

import 'diff.dart';
import 'enclosing_statement.dart';
import 'ignore_markers.dart';
import 'ignore_rules.dart';
import 'scope.dart' show matchesGlob;

/// An ignore that applies to a mutant: exactly one of [rule] and [marker].
class IgnoreMatch {
  IgnoreMatch.rule(IgnoreRule this.rule) : marker = null;
  IgnoreMatch.marker(IgnoreMarker this.marker) : rule = null;

  final IgnoreRule? rule;
  final IgnoreMarker? marker;

  String get reason => rule?.reason ?? marker!.reason;

  /// `mutation-ignore.json#<index>` or `<path>:<line>`.
  String get source => rule?.source ?? marker!.source;

  /// The `auditIgnore` id: the marker's `<path>:<line>` or [IgnoreRule.auditId].
  String get auditId => rule?.auditId ?? marker!.source;
}

/// The ignore covering [edit] of [source] (the unmutated file text), or null:
/// the first of [matchIgnores].
IgnoreMatch? matchIgnore(
  Edit edit, {
  required String source,
  required IgnoreMarkers markers,
  required List<IgnoreRule> rules,
}) {
  final all = matchIgnores(
    edit,
    source: source,
    markers: markers,
    rules: rules,
  );
  return all.isEmpty ? null : all.first;
}

/// Every ignore covering [edit] of [source], markers before rules, each in
/// declaration order; the first one is the ignore that applies. The rest are
/// still used, which keeps a shadowed rule or stacked marker from reading as
/// stale.
///
/// A marker covers an edit that starts on its target line, so one marked line
/// never hides a block deletion that merely spans it.
List<IgnoreMatch> matchIgnores(
  Edit edit, {
  required String source,
  required IgnoreMarkers markers,
  required List<IgnoreRule> rules,
}) {
  final diff = tokenDiffParts(edit, source);
  bool mutatorOk(List<String> globs) =>
      globs.isEmpty || globs.any((g) => _matchesDiff(g, diff));
  final out = <IgnoreMatch>[];

  if (markers.markers.isNotEmpty) {
    final line = _lineOf(source, edit.start);
    for (final m in markers.markers) {
      if (m.targetLine == line && mutatorOk(m.mutators)) {
        out.add(IgnoreMatch.marker(m));
      }
    }
  }

  List<String>? calls;
  for (final rule in rules) {
    if (!mutatorOk(rule.mutators)) continue;
    final path = rule.path;
    if (path != null) {
      if (matchesGlob(path, edit.file)) out.add(IgnoreMatch.rule(rule));
      continue;
    }
    calls ??= _callsAround(source, edit);
    final pattern = rule.call!;
    final hit = calls.any(
      (c) => pattern.contains('.')
          ? _matchesText(pattern, c)
          : _matchesText(pattern, c.substring(c.lastIndexOf('.') + 1)),
    );
    if (hit) out.add(IgnoreMatch.rule(rule));
  }
  return out;
}

/// `<target>.<method>` (or `<method>` without a target) for every method
/// invocation in the statement enclosing [edit], skipping nested function
/// bodies so a closure argument's calls never cover its siblings.
List<String> _callsAround(String source, Edit edit) {
  final span = enclosingStatement(source, edit.start, edit.end);
  if (span == null) return const [];
  final collector = _Calls();
  span.node.accept(collector);
  return collector.calls;
}

class _Calls extends RecursiveAstVisitor<void> {
  final calls = <String>[];

  @override
  void visitMethodInvocation(MethodInvocation node) {
    final target = node.realTarget;
    final name = node.methodName.name;
    calls.add(target == null ? name : '${target.toSource()}.$name');
    super.visitMethodInvocation(node);
  }

  @override
  void visitFunctionExpression(FunctionExpression node) {}
}

/// [edit] as `original→replacement`, widened on both sides to whole tokens
/// (an identifier/number run or an operator run), so `a < b` to `a <= b`
/// reads `<→<=` rather than the minimal `→=`, and `true` to `false` reads
/// `true→false` rather than `tru→fals`. Mutator filters match this text.
///
/// A run of operator characters widens as a whole, so `x==-1` to `x!=-1` reads
/// `==-→!=-`; write `==*→!=*` to catch it.
String tokenDiff(Edit edit, String source) {
  final d = tokenDiffParts(edit, source);
  return '${d.original}→${d.replacement}';
}

/// [tokenDiff] as its two sides.
({String original, String replacement}) tokenDiffParts(
  Edit edit,
  String source,
) {
  final original = source.substring(edit.start, edit.end);
  var start = edit.start;
  var end = edit.end;
  int? classAt(int i) =>
      i < 0 || i >= source.length ? null : _charClass(source.codeUnitAt(i));
  final edgeChars = [
    if (original.isNotEmpty) original.codeUnitAt(0),
    if (edit.replacement.isNotEmpty) edit.replacement.codeUnitAt(0),
  ];
  final leftClass = edgeChars.isEmpty
      ? classAt(start)
      : _charClass(edgeChars.first);
  while (leftClass != null && classAt(start - 1) == leftClass) {
    start--;
  }
  final tailChars = [
    if (original.isNotEmpty) original.codeUnitAt(original.length - 1),
    if (edit.replacement.isNotEmpty)
      edit.replacement.codeUnitAt(edit.replacement.length - 1),
  ];
  final rightClass = tailChars.isEmpty
      ? classAt(end - 1)
      : _charClass(tailChars.first);
  while (rightClass != null && classAt(end) == rightClass) {
    end++;
  }
  final before = source.substring(start, edit.start);
  final after = source.substring(edit.end, end);
  return (
    original: '$before$original$after',
    replacement: '$before${edit.replacement}$after',
  );
}

/// 1 for identifier/number characters, 2 for operator characters, null for
/// whitespace, brackets and punctuation that never join a token.
int? _charClass(int c) {
  final ch = String.fromCharCode(c);
  if (RegExp(r'[A-Za-z0-9_$]').hasMatch(ch)) return 1;
  if ('<>=!&|+-*/%^~?'.contains(ch)) return 2;
  return null;
}

int _lineOf(String source, int offset) {
  var line = 1;
  for (var i = 0; i < offset && i < source.length; i++) {
    if (source.codeUnitAt(i) == 0x0A) line++;
  }
  return line;
}

/// Whether the token diff of [edit] against [source] matches the mutator
/// [glob], as an ignore's mutator list does.
bool mutatorGlobMatches(String glob, Edit edit, String source) =>
    _matchesDiff(glob, tokenDiffParts(edit, source));

/// Whether the diff `original→replacement` matches [glob]. A glob with one
/// arrow matches each side separately, so `*` never spans the separator.
bool _matchesDiff(String glob, ({String original, String replacement}) diff) {
  final arrow = glob.indexOf('→');
  if (arrow < 0 || glob.indexOf('→', arrow + 1) >= 0) {
    return _matchesText(glob, '${diff.original}→${diff.replacement}');
  }
  return _matchesText(glob.substring(0, arrow), diff.original) &&
      _matchesText(glob.substring(arrow + 1), diff.replacement);
}

/// Whether [text] matches [glob], where `*` spans any characters (newlines
/// included) and `?` is one character.
bool _matchesText(String glob, String text) {
  final pattern = StringBuffer('^');
  for (final c in glob.split('')) {
    pattern.write(switch (c) {
      '*' => '.*',
      '?' => '.',
      _ => RegExp.escape(c),
    });
  }
  pattern.write(r'$');
  return RegExp(pattern.toString(), dotAll: true).hasMatch(text);
}
