import 'package:test/test.dart';

import '../lib/src/diff.dart';

void main() {
  test('the minimal edit drops the shared prefix and suffix', () {
    final e = minimalEdit('lib/a.dart', 'a < b', 'a <= b');
    expect([e.start, e.end, e.original, e.replacement], [3, 3, '', '=']);
    expect(e.mutatorName, ' → =');
  });

  test('two same-place edits with different replacements get distinct ids', () {
    final a = minimalEdit('lib/a.dart', 'x + y', 'x - y');
    final b = minimalEdit('lib/a.dart', 'x + y', 'x * y');
    expect(a.id, isNot(b.id));
  });

  test('an id parses back to file, offsets and replacement', () {
    final e = minimalEdit('lib/c:d.dart', 'x + y', 'x - y');
    final back = Edit.fromId(e.id)!;
    expect(
      [back.file, back.start, back.end, back.replacement],
      ['lib/c:d.dart', 2, 3, '-'],
    );
  });

  test('positions are 1-based lines and columns', () {
    expect(position('ab\ncd', 4), {'line': 2, 'column': 2});
    expect(offsetOf('ab\ncd', {'line': 2, 'column': 2}), 4);
  });
}
