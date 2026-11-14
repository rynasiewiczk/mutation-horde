import 'dart:convert';

import 'package:test/test.dart';

import '../lib/src/diff.dart';
import '../lib/src/ignore_markers.dart';
import '../lib/src/ignore_match.dart';
import '../lib/src/ignore_rules.dart';

const _file = 'lib/a/widget.dart';

List<IgnoreRule> _rules(List<Map<String, Object?>> rules) {
  final parsed = parseIgnoreRules(jsonEncode({'rules': rules}));
  if (parsed.problems.isNotEmpty) throw StateError('${parsed.problems}');
  return parsed.rules;
}

/// The edit replacing the first [from] (after [after], if given) in [src].
Edit _edit(String src, String from, String to, {String after = ''}) {
  final at = src.indexOf(from, src.indexOf(after));
  return minimalEdit(
    _file,
    src,
    src.substring(0, at) + to + src.substring(at + from.length),
  );
}

IgnoreMatch? _match(
  String src,
  Edit edit, {
  List<IgnoreRule> rules = const [],
}) => matchIgnore(
  edit,
  source: src,
  markers: parseIgnoreMarkers(_file, src),
  rules: rules,
);

void main() {
  const src = '''
void f(Controller c, int a, int b) {
  c.dispose();
  g(a < b);
  if (a < b) {
    c.dispose();
  }
  c
    ..clear()
    ..dispose();
  w(onTap: () { c.dispose(); }, enabled: a > b);
}
''';

  group('path rules', () {
    test('match by glob', () {
      final rules = _rules([
        {'path': 'lib/a/**', 'reason': 'generated'},
      ]);
      final m = _match(src, _edit(src, 'a < b', 'a <= b'), rules: rules);
      expect(m?.reason, 'generated');
      expect(m?.source, 'mutation-ignore.json#0');
    });

    test('no match outside the glob', () {
      final rules = _rules([
        {'path': 'lib/b/**', 'reason': 'r'},
      ]);
      expect(_match(src, _edit(src, 'a < b', 'a <= b'), rules: rules), isNull);
    });
  });

  group('call rules', () {
    final rules = _rules([
      {'call': '*.dispose', 'reason': 'leaks are not observable'},
    ]);

    test('match an edit inside x.dispose();', () {
      final edit = _edit(src, 'c.dispose();', '');
      expect(
        _match(src, edit, rules: rules)?.reason,
        'leaks are not observable',
      );
    });

    test('match an edit inside a cascade ..dispose()', () {
      final edit = _edit(src, '..clear()', '');
      expect(_match(src, edit, rules: rules), isNotNull);
    });

    test('a bare method name pattern matches any target', () {
      final bare = _rules([
        {'call': 'dispose', 'reason': 'r'},
      ]);
      expect(
        _match(src, _edit(src, 'c.dispose();', ''), rules: bare),
        isNotNull,
      );
    });

    test('no match in a different statement', () {
      expect(_match(src, _edit(src, 'a < b', 'a <= b'), rules: rules), isNull);
    });

    test('no match in an if condition whose body calls it', () {
      final edit = _edit(src, 'a < b', 'a <= b', after: 'if (');
      expect(_match(src, edit, rules: rules), isNull);
    });

    test('a call inside a closure argument does not cover its siblings', () {
      final edit = _edit(src, 'a > b', 'a >= b');
      expect(_match(src, edit, rules: rules), isNull);
    });

    test('still matches after a line is inserted above', () {
      final shifted = 'import "x.dart";\n\n$src';
      final edit = _edit(shifted, 'c.dispose();', '');
      expect(_match(shifted, edit, rules: rules), isNotNull);
    });
  });

  group('mutator filters', () {
    test('a diff-text glob restricts the rule', () {
      final rules = _rules([
        {
          'path': 'lib/**',
          'mutators': ['<→<='],
          'reason': 'r',
        },
      ]);
      expect(
        _match(src, _edit(src, 'a < b', 'a <= b'), rules: rules),
        isNotNull,
      );
      expect(_match(src, _edit(src, 'a < b', 'a > b'), rules: rules), isNull);
    });

    test('* spans any text, including newlines', () {
      final rules = _rules([
        {
          'path': 'lib/**',
          'mutators': ['*→'],
          'reason': 'deletions',
        },
      ]);
      expect(
        _match(src, _edit(src, '..clear()\n    ', ''), rules: rules),
        isNotNull,
      );
      expect(_match(src, _edit(src, 'a < b', 'a <= b'), rules: rules), isNull);
    });
  });

  group('markers', () {
    const marked = '''
void f(Controller c) {
  // mutation-ignore next-line : not observable
  c.dispose();
  c.close();
}
''';

    test('match an edit on the marked line', () {
      final m = _match(marked, _edit(marked, 'c.dispose();', ''));
      expect(m?.reason, 'not observable');
      expect(m?.source, '$_file:2');
    });

    test('no match on another line', () {
      expect(_match(marked, _edit(marked, 'c.close();', '')), isNull);
    });

    test('match a multi-line deletion that starts on the marked line', () {
      final edit = _edit(marked, 'c.dispose();\n  c.close();', '');
      expect(_match(marked, edit), isNotNull);
    });

    test(
      'an edit whose minimal start moves to the next line matches there',
      () {
        const twice = '''
void f(Controller c) {
  // mutation-ignore next-line : second
  g();
  // mutation-ignore next-line : first
  g();
}
''';
        // Deleting the first `g();` trims to an edit that starts on the second.
        final edit = _edit(
          twice,
          'g();\n  // mutation-ignore next-line : first\n  ',
          '',
          after: '  g();',
        );
        expect(edit.start, greaterThan(twice.indexOf('g();')));
        expect(_match(twice, edit), isNotNull);
      },
    );

    test('a marker mutator filter restricts it', () {
      const filtered = '''
bool f(int a) {
  // mutation-ignore next-line <→<= : boundary is equivalent
  return a < 1;
}
''';
      expect(_match(filtered, _edit(filtered, 'a < 1', 'a <= 1')), isNotNull);
      expect(_match(filtered, _edit(filtered, 'a < 1', 'a > 1')), isNull);
    });
  });

  test('markers win over rules; the first listed ignore wins', () {
    const both = '''
void f(Controller c) {
  // mutation-ignore next-line : marker one
  // mutation-ignore next-line : marker two
  c.dispose();
}
''';
    final rules = _rules([
      {'call': '*.dispose', 'reason': 'rule'},
    ]);
    final m = _match(both, _edit(both, 'c.dispose();', ''), rules: rules);
    expect(m?.reason, 'marker one');
    expect(m?.source, '$_file:2');

    final rulesOnly = _rules([
      {'path': 'lib/**', 'reason': 'first rule'},
      {'call': '*.dispose', 'reason': 'second rule'},
    ]);
    expect(
      _match(src, _edit(src, 'c.dispose();', ''), rules: rulesOnly)?.source,
      'mutation-ignore.json#0',
    );
  });

  group('tokenDiff widens the minimal edit to whole tokens', () {
    String diff(String src, String from, String to) =>
        tokenDiff(_edit(src, from, to), src);

    test('an inserted operator character', () {
      expect(diff('x = a < b;', 'a < b', 'a <= b'), '<→<=');
    });

    test('identifiers sharing a suffix', () {
      expect(diff('x = true;', 'true', 'false'), 'true→false');
    });

    test('a removed operator character', () {
      expect(diff('x = a >= b;', '>=', '>'), '>=→>');
    });

    test('a deleted statement stays as is', () {
      const src = 'f() {\n  c.dispose();\n}';
      expect(diff(src, 'c.dispose();', ''), 'c.dispose();→');
    });
  });
}
