import 'package:analyzer/dart/ast/ast.dart';
import 'package:analyzer/dart/ast/visitor.dart';

import 'diff.dart';
import 'enclosing_statement.dart';
import 'ignore_markers.dart';
import 'ignore_rules.dart';
import 'scope.dart' show matchesGlob;

/// The ignore that applies to a mutant: its reason and where it is declared
/// (`mutation-ignore.json#<index>` or `<path>:<line>`).
class IgnoreMatch {
  IgnoreMatch(this.reason, this.source);

  final String reason;
  final String source;
}

/// The ignore covering [edit] of [source] (the unmutated file text), or null.
/// Markers are checked before rules, each in declaration order, and the first
/// match wins.
IgnoreMatch? matchIgnore(
  Edit edit, {
  required String source,
  required IgnoreMarkers markers,
  required List<IgnoreRule> rules,
}) {
  final diff = tokenDiff(edit, source);
  bool mutatorOk(List<String> globs) =>
      globs.isEmpty || globs.any((g) => _matchesText(g, diff));

  if (markers.markers.isNotEmpty) {
    final first = _lineOf(source, edit.start);
    final last = edit.end > edit.start ? _lineOf(source, edit.end - 1) : first;
    for (final m in markers.markers) {
      final target = m.targetLine;
      if (target == null || target < first || target > last) continue;
      if (mutatorOk(m.mutators)) return IgnoreMatch(m.reason, m.source);
    }
  }

  List<String>? calls;
  for (final rule in rules) {
    if (!mutatorOk(rule.mutators)) continue;
    final path = rule.path;
    if (path != null) {
      if (matchesGlob(path, edit.file))
        return IgnoreMatch(rule.reason, rule.source);
      continue;
    }
    calls ??= _callsAround(source, edit);
    final pattern = rule.call!;
    final hit = calls.any(
      (c) => pattern.contains('.')
          ? _matchesText(pattern, c)
          : _matchesText(pattern, c.substring(c.lastIndexOf('.') + 1)),
    );
    if (hit) return IgnoreMatch(rule.reason, rule.source);
  }
  return null;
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
String tokenDiff(Edit edit, String source) {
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
  return '$before$original$after→$before${edit.replacement}$after';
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
