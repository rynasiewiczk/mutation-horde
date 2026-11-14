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

    test('a filter glob never spans the arrow', () {
      final edit = _edit(src, 'a < b', 'a <= b');
      List<IgnoreRule> filter(String glob) => _rules([
        {
          'path': 'lib/**',
          'mutators': [glob],
          'reason': 'r',
        },
      ]);
      expect(_match(src, edit, rules: filter('<*→<=')), isNotNull);
      // Without an arrow the glob covers the whole text, so `*=` matches it;
      // with one, each side must match on its own.
      expect(_match(src, edit, rules: filter('*→*=')), isNotNull);
      expect(_match(src, edit, rules: filter('<=*→*')), isNull);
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

    test('an edit is judged on the line its minimal start moves to', () {
      const twice = '''
void f() {
  // mutation-ignore next-line : first call only
  g();
  g();
}
''';
      // Deleting the first `g();` and its newline trims to an edit that
      // starts on the second call's line, where the report puts it too.
      final at = twice.indexOf('g();');
      final edit = minimalEdit(
        _file,
        twice,
        twice.substring(0, at) + twice.substring(at + 'g();\n  '.length),
      );
      expect(edit.start, greaterThan(twice.indexOf('\n', at)));
      expect(_match(twice, edit), isNull);
    });

    test('an edit starting above the marked line does not match', () {
      const block = '''
void f(bool b) {
  if (b) {
    // mutation-ignore next-line : only this call
    c.dispose();
  }
}
''';
      final from = block.indexOf('{\n    //');
      final to = block.indexOf('}', from) + 1;
      final edit = minimalEdit(
        _file,
        block,
        block.substring(0, from) + '{}' + block.substring(to),
      );
      expect(_match(block, edit), isNull);
    });

    test('every covering ignore is listed, the applied one first', () {
      final rules = _rules([
        {'call': '*.dispose', 'reason': 'rule'},
      ]);
      final all = matchIgnores(
        _edit(marked, 'c.dispose();', ''),
        source: marked,
        markers: parseIgnoreMarkers(_file, marked),
        rules: rules,
      );
      expect(all.map((m) => m.source), ['$_file:2', 'mutation-ignore.json#0']);
      expect(all.first.marker?.line, 2);
      expect(all.last.rule, same(rules.single));
    });

    test('a call rule still applies when the deletion takes its newline', () {
      final rules = _rules([
        {'call': '*.dispose', 'reason': 'r'},
      ]);
      final edit = _edit(src, 'c.dispose();\n  ', '');
      expect(_match(src, edit, rules: rules), isNotNull);
    });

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
