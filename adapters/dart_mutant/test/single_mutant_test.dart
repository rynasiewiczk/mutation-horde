import 'package:dart_mutant_adapter/src/single_mutant.dart';
import 'package:test/test.dart';

void main() {
  MutantLocation loc(int s, int e, String o) =>
      MutantLocation(start: s, end: e, original: o);

  test('replaces a span on a single line', () {
    expect(applyMutant('a = b + c;', loc(6, 7, '+'), '-'), 'a = b - c;');
  });

  test('replaces a range spanning several lines', () {
    const src = 'if (a &&\n    b) {}';
    expect(applyMutant(src, loc(4, 14, 'a &&\n    b'), 'true'), 'if (true) {}');
  });

  test('counts CRLF as two units and keeps it intact', () {
    const src = 'x;\r\ny + 1;\r\n';
    expect(applyMutant(src, loc(6, 7, '+'), '-'), 'x;\r\ny - 1;\r\n');
  });

  test('does not count a BOM in offsets and preserves it', () {
    const src = '﻿a + b';
    expect(applyMutant(src, loc(2, 3, '+'), '*'), '﻿a * b');
  });

  test('offsets are UTF-16 code units after a surrogate pair', () {
    const src = "'\u{1F600}' + 1";
    // The emoji is two code units: quote(0) emoji(1,2) quote(3) space(4) +(5).
    expect(applyMutant(src, loc(5, 6, '+'), '-'), "'\u{1F600}' - 1");
  });

  test('rejects a changed original text', () {
    expect(
      () => applyMutant('a - b', loc(2, 3, '+'), '*'),
      throwsA(
        isA<MutantApplyException>().having(
          (e) => e.message,
          'message',
          'source changed since run',
        ),
      ),
    );
  });

  test('rejects out-of-range locations', () {
    expect(
      () => applyMutant('ab', loc(1, 5, 'b'), 'c'),
      throwsA(isA<MutantApplyException>()),
    );
    expect(
      () => applyMutant('ab', loc(-1, 1, 'a'), 'c'),
      throwsA(isA<MutantApplyException>()),
    );
    expect(
      () => applyMutant('ab', loc(2, 1, ''), 'c'),
      throwsA(isA<MutantApplyException>()),
    );
  });
}
