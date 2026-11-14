import 'package:test/test.dart';

import '../lib/src/ignore_markers.dart';

IgnoreMarkers _parse(List<String> lines, {String eol = '\n'}) =>
    parseIgnoreMarkers('lib/a.dart', lines.join(eol));

void main() {
  test('a marker without a mutator list applies to the next line', () {
    final m = _parse([
      'void f() {',
      '  // mutation-ignore next-line : leak is not observable',
      '  c.dispose();',
      '}',
    ]);
    expect(m.problems, isEmpty);
    final marker = m.markers.single;
    expect(marker.line, 2);
    expect(marker.targetLine, 3);
    expect(marker.mutators, isEmpty);
    expect(marker.reason, 'leak is not observable');
    expect(marker.source, 'lib/a.dart:2');
  });

  test('a marker with a mutator list', () {
    final m = _parse([
      '// mutation-ignore next-line true→false, *→ : visual only',
      'x = true;',
    ]);
    expect(m.markers.single.mutators, ['true→false', '*→']);
    expect(m.markers.single.reason, 'visual only');
  });

  test('a marker without a reason is a problem, not a marker', () {
    for (final line in [
      '// mutation-ignore next-line',
      '// mutation-ignore next-line :',
      '// mutation-ignore next-line true→false :   ',
    ]) {
      final m = _parse([line, 'x();']);
      expect(m.markers, isEmpty, reason: line);
      expect(m.problems.single.source, 'lib/a.dart:1', reason: line);
      expect(m.problems.single.message, contains('reason'), reason: line);
    }
  });

  test('an unknown mutation-ignore form is a problem', () {
    final m = _parse(['// mutation-ignore start : r', 'x();']);
    expect(m.markers, isEmpty);
    expect(m.problems.single.message, contains('next-line'));
  });

  test('blank lines between marker and code are skipped', () {
    final m = _parse(['// mutation-ignore next-line : r', '', '   ', 'x();']);
    expect(m.markers.single.targetLine, 4);
  });

  test('stacked markers all apply to the next code line, in order', () {
    final m = _parse([
      '// mutation-ignore next-line a→b : first',
      '// mutation-ignore next-line : second',
      'x();',
    ]);
    expect(m.markers.map((x) => x.targetLine), [3, 3]);
    expect(m.markers.map((x) => x.reason), ['first', 'second']);
  });

  test('a marker at end of file has no target line', () {
    final m = _parse(['x();', '// mutation-ignore next-line : r', '']);
    expect(m.markers.single.targetLine, isNull);
  });

  test('a marker after code on the same line is not a marker', () {
    final m = _parse(['x(); // mutation-ignore next-line : r', 'y();']);
    expect(m.markers, isEmpty);
    expect(m.problems, isEmpty);
  });

  test('a marker inside a multi-line string is not a marker', () {
    for (final quote in ["'''", '"""', "r'''"]) {
      final m = _parse([
        'final s = $quote',
        '// mutation-ignore next-line : r',
        '${quote.replaceFirst('r', '')};',
        'x();',
      ]);
      expect(m.markers, isEmpty, reason: quote);
    }
  });

  test('a marker inside a block comment is not a marker', () {
    final m = _parse([
      '/* outer /* nested */',
      '// mutation-ignore next-line : r',
      '*/',
      'x();',
    ]);
    expect(m.markers, isEmpty);
  });

  test(
    'quotes inside comments and escapes inside strings do not confuse it',
    () {
      final m = _parse([
        "// don't",
        r"final s = 'it\'s ''';",
        '/* " */ final t = "a";',
        '// mutation-ignore next-line : r',
        'x();',
      ]);
      expect(m.markers.single.line, 4);
    },
  );

  test('other comments are ignored', () {
    final m = _parse(['// a note about mutation testing', 'x();']);
    expect(m.markers, isEmpty);
    expect(m.problems, isEmpty);
  });

  test('CRLF source', () {
    final m = _parse(['// mutation-ignore next-line : r', 'x();'], eol: '\r\n');
    expect(m.markers.single.reason, 'r');
    expect(m.markers.single.targetLine, 2);
  });

  test('comment lines between a marker and its code are skipped', () {
    final m = _parse([
      '// mutation-ignore next-line : r',
      '// why: the controller is owned elsewhere',
      '/* more */',
      'x();',
    ]);
    expect(m.markers.single.targetLine, 4);
  });

  test('a marker inside single-line and raw strings is not a marker', () {
    for (final line in [
      "final s = '// mutation-ignore next-line : r';",
      r"final s = r'\' // mutation-ignore next-line : r';",
      r"final s = 'it\'s // mutation-ignore next-line : r';",
    ]) {
      final m = _parse([line, 'x();']);
      expect(m.markers, isEmpty, reason: line);
      expect(m.problems, isEmpty, reason: line);
    }
  });

  test('a marker inside a nested block comment on one line is not one', () {
    final m = _parse(['/* /* */ // mutation-ignore next-line : r */', 'x();']);
    expect(m.markers, isEmpty);
  });
}
