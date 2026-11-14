import 'dart:convert';

import 'package:test/test.dart';

import '../lib/src/diff.dart';
import '../lib/src/ignore_rules.dart';
import '../lib/src/ignore_warnings.dart';

const _a = 'lib/a.dart';
const _b = 'lib/b.dart';
const _srcA = 'void f(int x) {\n  g(x < 1);\n}\n';
const _srcB = 'void h(C c, int y) {\n  c.dispose();\n  k(y > 2);\n}\n';

/// A merged-report mutant replacing the first [from] in [source] with [to].
Map<String, Object?> _mutant(String source, String from, String to) {
  final at = source.indexOf(from);
  return {
    'id': '$from$to',
    'mutatorName': '$from → $to',
    'replacement': to,
    'status': 'Survived',
    'location': {
      'start': position(source, at),
      'end': position(source, at + from.length),
    },
  };
}

Map<String, Object?> _report(
  Map<String, (String, List<Map<String, Object?>>)> files,
) => {
  'files': {
    for (final MapEntry(key: path, value: (source, mutants)) in files.entries)
      path: {'language': 'dart', 'source': source, 'mutants': mutants},
  },
};

IgnoreRules _rules(List<Map<String, Object?>> rules) =>
    parseIgnoreRules(jsonEncode({'rules': rules}));

List<String> _sources(List<String> lines) => [
  for (final l in lines) (jsonDecode(l) as Map)['source'] as String,
];

void main() {
  test('a path rule matching no mutant in covered files is stale', () {
    final w = ignoreWarnings(
      report: _report({
        _a: (_srcA, [_mutant(_srcA, '<', '<=')]),
      }),
      rules: _rules([
        {
          'path': 'lib/a.dart',
          'mutators': ['true→false'],
          'reason': 'r',
        },
      ]),
    );
    expect(_sources(w), ['mutation-ignore.json#0']);
    expect((jsonDecode(w.single) as Map)['type'], 'warning');
  });

  test('a rule used in either file of the merged report is not stale', () {
    // Each file comes from a different shard; the warning sees both.
    final w = ignoreWarnings(
      report: _report({
        _a: (_srcA, [_mutant(_srcA, '<', '<=')]),
        _b: (_srcB, [_mutant(_srcB, 'c.dispose();', '')]),
      }),
      rules: _rules([
        {'call': 'dispose', 'reason': 'r'},
      ]),
    );
    expect(w, isEmpty);
  });

  test('a rule for files outside the run gives no warning', () {
    final w = ignoreWarnings(
      report: _report({
        _a: (_srcA, [_mutant(_srcA, '<', '<=')]),
      }),
      rules: _rules([
        {'path': 'lib/other/**', 'reason': 'r'},
        {'call': 'dispose', 'reason': 'not called in lib/a.dart'},
      ]),
    );
    expect(w, isEmpty);
  });

  test(
    'a call rule whose method is in a covered file but unmatched is stale',
    () {
      final w = ignoreWarnings(
        report: _report({
          _b: (_srcB, [_mutant(_srcB, '>', '>=')]),
        }),
        rules: _rules([
          {'call': 'dispose', 'reason': 'r'},
        ]),
      );
      expect(_sources(w), ['mutation-ignore.json#0']);
    },
  );

  test('a marker with no mutant on its line is stale', () {
    const src =
        'void f(int x) {\n  // mutation-ignore next-line : r\n  g(x);\n  h(x < 1);\n}\n';
    final w = ignoreWarnings(
      report: _report({
        _a: (src, [_mutant(src, '<', '<=')]),
      }),
      rules: _rules([]),
    );
    expect(_sources(w), ['$_a:2']);
  });

  test('a marker covering a mutant is not stale', () {
    const src =
        'void f(int x) {\n  // mutation-ignore next-line : r\n  h(x < 1);\n}\n';
    final w = ignoreWarnings(
      report: _report({
        _a: (src, [_mutant(src, '<', '<=')]),
      }),
      rules: _rules([]),
    );
    expect(w, isEmpty);
  });

  test('invalid rules and markers are reported as warnings', () {
    const src =
        'void f(int x) {\n  // mutation-ignore next-line\n  h(x < 1);\n}\n';
    final w = ignoreWarnings(
      report: _report({
        _a: (src, [_mutant(src, '<', '<=')]),
      }),
      rules: _rules([
        {'path': 'lib/**'},
      ]),
    );
    expect(_sources(w), ['mutation-ignore.json#0', '$_a:2']);
  });

  test('a report without files yields only the rules-file problems', () {
    final w = ignoreWarnings(
      report: const {'files': <String, Object?>{}},
      rules: parseIgnoreRules('not json'),
    );
    expect(_sources(w), ['mutation-ignore.json']);
  });
}
