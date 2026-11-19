import 'package:test/test.dart';

import '../../lib/src/diff.dart';
import '../../lib/src/ignore_match.dart';

const _file = 'lib/a.dart';
const _source = 'bool f(int a, int b) => a < b;\n';

Edit _edit(String from, String to) {
  final at = _source.indexOf(from);
  return minimalEdit(
    _file,
    _source,
    _source.substring(0, at) + to + _source.substring(at + from.length),
  );
}

void main() {
  group('mutatorGlobMatches', () {
    final lt = _edit('<', '<=');

    test('matches the whole-token diff, not the minimal edit', () {
      expect(mutatorGlobMatches('<→<=', lt, _source), isTrue);
      expect(mutatorGlobMatches('→=', lt, _source), isFalse);
    });

    test('a one-arrow glob matches each side separately', () {
      expect(mutatorGlobMatches('<→*', lt, _source), isTrue);
      expect(mutatorGlobMatches('>→*', lt, _source), isFalse);
      expect(mutatorGlobMatches('*→<=', lt, _source), isTrue);
    });

    test('a glob without an arrow matches the joined diff', () {
      expect(mutatorGlobMatches('*', lt, _source), isTrue);
      expect(mutatorGlobMatches('<*', lt, _source), isTrue);
    });
  });

  group('tokenDiff', () {
    test('widens to whole operator tokens', () {
      expect(tokenDiff(_edit('<', '<='), _source), '<→<=');
    });
  });
}
