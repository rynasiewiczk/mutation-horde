import 'dart:convert';

import 'package:test/test.dart';

import '../lib/src/ignore_rules.dart';

IgnoreRules _parse(Object? json) =>
    parseIgnoreRules(json == null ? null : jsonEncode(json));

void main() {
  test('a path rule', () {
    final r = _parse({
      'rules': [
        {'path': 'lib/l10n/**', 'reason': 'generated'},
      ],
    });
    expect(r.problems, isEmpty);
    final rule = r.rules.single;
    expect(rule.path, 'lib/l10n/**');
    expect(rule.call, isNull);
    expect(rule.mutators, isEmpty);
    expect(rule.reason, 'generated');
    expect(rule.source, 'mutation-ignore.json#0');
  });

  test('a call rule with diff-text mutator globs', () {
    final r = _parse({
      'rules': [
        {
          'call': '*.dispose',
          'mutators': ['*→'],
          'reason': 'leaks are not observable',
        },
      ],
    });
    expect(r.problems, isEmpty);
    expect(r.rules.single.call, '*.dispose');
    expect(r.rules.single.mutators, ['*→']);
  });

  test('a rule without a reason is dropped with a problem', () {
    final r = _parse({
      'rules': [
        {'path': 'lib/a.dart'},
        {'path': 'lib/b.dart', 'reason': '  '},
        {'path': 'lib/c.dart', 'reason': 'ok'},
      ],
    });
    expect(r.rules.map((x) => x.path), ['lib/c.dart']);
    expect(r.problems.map((p) => p.source), [
      'mutation-ignore.json#0',
      'mutation-ignore.json#1',
    ]);
    expect(r.problems.first.message, contains('reason'));
  });

  test('a rule needs exactly one of path and call', () {
    final r = _parse({
      'rules': [
        {'reason': 'neither'},
        {'path': 'lib/a.dart', 'call': 'x', 'reason': 'both'},
      ],
    });
    expect(r.rules, isEmpty);
    expect(r.problems, hasLength(2));
    expect(r.problems.every((p) => p.message.contains('path')), isTrue);
  });

  test('mutators must be a list of strings', () {
    final r = _parse({
      'rules': [
        {'path': 'lib/a.dart', 'mutators': 'x', 'reason': 'r'},
      ],
    });
    expect(r.rules, isEmpty);
    expect(r.problems.single.message, contains('mutators'));
  });

  test('a missing file means no rules and no problems', () {
    final r = parseIgnoreRules(null);
    expect(r.rules, isEmpty);
    expect(r.problems, isEmpty);
  });

  test('malformed JSON gives one problem and no rules', () {
    expect(parseIgnoreRules('{nope').malformed, isTrue);
    final r = parseIgnoreRules('{"rules": [');
    expect(r.rules, isEmpty);
    expect(r.problems.single.source, 'mutation-ignore.json');
  });

  test(
    'only a file that cannot be read as rules is malformed, not a bad rule',
    () {
      expect(parseIgnoreRules(null).malformed, isFalse);
      expect(parseIgnoreRules('{"rules": []}').malformed, isFalse);
      expect(
        parseIgnoreRules('{"rules": [{"path": "lib/a.dart"}]}').malformed,
        isFalse,
        reason:
            'a rule without a reason is dropped with a problem, the file is fine',
      );
      expect(parseIgnoreRules('[1]').malformed, isTrue);
      expect(parseIgnoreRules('{"rules": "x"}').malformed, isTrue);
    },
  );

  test(
    'a malformed file makes the run partial with that reason, a bad rule does not',
    () {
      expect(ignorePartialReasons(parseIgnoreRules('{nope')), [
        'mutation-ignore.json is malformed; no ignore rule was applied',
      ]);
      expect(ignorePartialReasons(parseIgnoreRules(null)), isEmpty);
      expect(
        ignorePartialReasons(parseIgnoreRules('{"rules": [{"path": "a"}]}')),
        isEmpty,
      );
    },
  );

  test('a top level other than an object with a rules list is a problem', () {
    for (final json in [
      [1],
      {'rules': 'x'},
      {'other': <Object>[]},
    ]) {
      final r = _parse(json);
      expect(r.rules, isEmpty, reason: '$json');
      expect(r.problems, hasLength(1), reason: '$json');
    }
  });
}
