import 'package:analyzer/dart/analysis/utilities.dart';
import 'package:analyzer/dart/ast/ast.dart';
import 'package:analyzer/dart/ast/visitor.dart';

/// The simple statement a mutant's edit sits in, as found by
/// [enclosingStatement].
class StatementSpan {
  StatementSpan(this.node);

  /// An [ExpressionStatement], [ReturnStatement],
  /// [VariableDeclarationStatement], or an arrow body's expression.
  final AstNode node;

  int get start => node.offset;
  int get end => node.end;
}

/// The innermost expression, return or variable declaration statement (or
/// arrow-body expression) containing the edit `[start, end)` of [source]
/// (surrounding whitespace trimmed off the edit), or
/// null when the edit sits in a compound statement's own syntax (an `if`
/// condition, a loop header) or outside any function body. Never widens to a
/// block, `if`, `for`, `while` or other compound statement, so a mutant in an
/// `if` condition is never matched by a call inside its body.
StatementSpan? enclosingStatement(String source, int start, int end) {
  // A statement deletion often takes the newline or indentation around it,
  // which would otherwise put the edit in the enclosing block.
  while (start < end && _isSpace(source.codeUnitAt(start))) {
    start++;
  }
  while (end > start && _isSpace(source.codeUnitAt(end - 1))) {
    end--;
  }
  final unit = parseString(content: source, throwIfDiagnostics: false).unit;
  final finder = _Innermost(start, end);
  unit.accept(finder);
  for (AstNode? n = finder.found; n != null; n = n.parent) {
    if (n is ExpressionStatement ||
        n is ReturnStatement ||
        n is VariableDeclarationStatement) {
      return StatementSpan(n);
    }
    if (n is ExpressionFunctionBody) return StatementSpan(n.expression);
    if (n is Statement || n is FunctionBody || n is CompilationUnitMember) {
      return null;
    }
  }
  return null;
}

/// Finds the deepest node whose range contains `[start, end)`; an empty edit
/// counts as contained at its offset.
class _Innermost extends GeneralizingAstVisitor<void> {
  _Innermost(this.start, this.end);

  final int start;
  final int end;
  AstNode? found;

  @override
  void visitNode(AstNode node) {
    if (node.offset <= start && end <= node.end) {
      found = node;
      node.visitChildren(this);
    }
  }
}

bool _isSpace(int c) => c == 0x20 || c == 0x09 || c == 0x0A || c == 0x0D;
