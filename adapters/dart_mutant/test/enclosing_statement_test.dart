import 'package:test/test.dart';

import '../lib/src/enclosing_statement.dart';

/// The source text of the statement enclosing the first occurrence of
/// [needle] in [source], or null.
String? _around(String source, String needle, {int occurrence = 0}) {
  var start = -1;
  for (var i = 0; i <= occurrence; i++) {
    start = source.indexOf(needle, start + 1);
  }
  expect(start, isNonNegative, reason: 'needle $needle');
  final span = enclosingStatement(source, start, start + needle.length);
  return span == null ? null : source.substring(span.start, span.end);
}

void main() {
  test('the innermost expression statement', () {
    const src = 'void f() {\n  a.b();\n  c.dispose();\n}\n';
    expect(_around(src, 'dispose'), 'c.dispose();');
  });

  test('a return statement', () {
    const src = 'int f(int x) {\n  return x < 1 ? 0 : 1;\n}\n';
    expect(_around(src, '<'), 'return x < 1 ? 0 : 1;');
  });

  test('a variable declaration statement', () {
    const src = 'void f() {\n  final y = g(1 + 2);\n}\n';
    expect(_around(src, '+'), 'final y = g(1 + 2);');
  });

  test('an arrow body gives its expression', () {
    const src = 'bool f(int x) => x < 1 && g();\n';
    expect(_around(src, '<'), 'x < 1 && g()');
  });

  test('a statement spanning several lines', () {
    const src = 'void f() {\n  g(\n    1,\n    x < 2,\n  );\n}\n';
    expect(_around(src, '<'), 'g(\n    1,\n    x < 2,\n  );');
  });

  test('semicolons and braces inside strings, comments and interpolation', () {
    const src =
        "void f() {\n  g('a; } {', /* ; } */ \"\${x;}\", y < 1); // ; }\n}\n";
    expect(_around(src, '<'), "g('a; } {', /* ; } */ \"\${x;}\", y < 1);");
  });

  test(
    'an edit in a sibling of a closure argument gives the outer statement',
    () {
      const src =
          'void f() {\n  w(onTap: () { x.dispose(); }, enabled: a < b);\n}\n';
      expect(
        _around(src, '<'),
        'w(onTap: () { x.dispose(); }, enabled: a < b);',
      );
    },
  );

  test('an edit inside a closure body gives the closure statement', () {
    const src =
        'void f() {\n  w(onTap: () { x.dispose(); }, enabled: a < b);\n}\n';
    expect(_around(src, 'dispose'), 'x.dispose();');
  });

  test('an edit in an if condition is never the if statement', () {
    const src = 'void f() {\n  if (a < b) {\n    c.dispose();\n  }\n}\n';
    expect(_around(src, '<'), isNull);
  });

  test('an edit in a for or while header has no statement', () {
    expect(_around('void f() {\n  while (a < b) {}\n}\n', '<'), isNull);
    expect(
      _around('void f() {\n  for (var i = 0; i < 3; i++) {}\n}\n', '<'),
      isNull,
    );
  });

  test('a cascade statement', () {
    const src = 'void f() {\n  c\n    ..clear()\n    ..dispose();\n}\n';
    expect(_around(src, 'dispose'), 'c\n    ..clear()\n    ..dispose();');
  });

  test('an edit outside any function body has no statement', () {
    expect(_around('const k = 1 + 2;\n', '+'), isNull);
  });

  test('a deletion spanning a whole statement', () {
    const src = 'void f() {\n  c.dispose();\n}\n';
    final start = src.indexOf('c.dispose();');
    final span = enclosingStatement(src, start, start + 'c.dispose();'.length);
    expect(src.substring(span!.start, span.end), 'c.dispose();');
  });

  test('whitespace around the edit is trimmed first', () {
    const src = 'void f() {\n  c.dispose();\n  d();\n}\n';
    final start = src.indexOf('c.dispose();');
    final span = enclosingStatement(src, start, src.indexOf('d();'));
    expect(src.substring(span!.start, span.end), 'c.dispose();');
  });
}
