import 'dart:convert';

import 'package:dart_mutant_adapter/src/diff.dart' show Edit;
import 'package:dart_mutant_adapter/src/rerun_signal.dart';
import 'package:test/test.dart';

void main() {
  final id = Edit('lib/a.dart', 3, 4, '', '-').id;
  String body({Object? original = '+', Object? flaky = const <String>[]}) =>
      jsonEncode({'id': id, 'original': original, 'flaky': flaky});
  RerunSignal? read(
    String? text, {
    bool exists = true,
    String? path = '/r.json',
  }) => RerunSignal.fromEnv({
    if (path != null) rerunEnv: path,
  }, read: (p) => exists ? text : null);

  test('no variable means a whole run', () {
    expect(read(null, path: null), isNull);
  });

  test('reads id, original and flaky', () {
    final s = read(body(flaky: ['t/a_test.dart::x']))!;
    expect(s.id, id);
    expect(s.original, '+');
    expect(s.flaky, {'t/a_test.dart::x'});
  });

  test('an empty flaky list is a list, not absent', () {
    expect(read(body())!.flaky, isEmpty);
    expect(
      () => read(jsonEncode({'id': id, 'original': '+'})),
      throwsFormatException,
    );
  });

  test(
    'original round-trips quotes, backslash, non-ASCII and trailing spaces',
    () {
      const text = 'a "b" \ c \u017c\u00f3\u0142w  ';
      expect(read(body(original: text))!.original, text);
    },
  );

  test('a missing or unreadable file is an error, never a whole run', () {
    expect(() => read(null, exists: false), throwsFormatException);
  });

  test('malformed content is an error', () {
    for (final bad in [
      '',
      'nope',
      '[]',
      '{"id": 1}',
      body(flaky: 'x'),
      body(flaky: [1]),
    ]) {
      expect(() => read(bad), throwsFormatException, reason: bad);
    }
  });

  test('an absolute path and a non-id give distinct messages', () {
    String message(String bad) {
      try {
        read(jsonEncode({'id': bad, 'original': '+', 'flaky': <String>[]}));
      } on FormatException catch (e) {
        return e.message;
      }
      return '';
    }

    expect(
      message(Edit('/abs.dart', 1, 2, '', '-').id),
      contains('relative path'),
    );
    expect(message('nonsense'), contains('not a mutant id'));
  });

  test('a non-id and an escaping path are rejected', () {
    for (final bad in [
      'nonsense',
      Edit('../x.dart', 1, 2, '', '-').id,
      Edit('/abs.dart', 1, 2, '', '-').id,
      Edit(r'lib\a.dart', 1, 2, '', '-').id,
    ]) {
      final text = jsonEncode({
        'id': bad,
        'original': '+',
        'flaky': <String>[],
      });
      expect(() => read(text), throwsFormatException, reason: bad);
    }
  });
}
