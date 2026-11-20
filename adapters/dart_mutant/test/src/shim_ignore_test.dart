import 'package:test/test.dart';

import '../../lib/src/diff.dart';
import '../../lib/src/shim_ignore.dart';

const _file = 'lib/a.dart';
const _source = 'bool f(int a, int b) => a < b;\n';

Edit _lt() {
  final at = _source.indexOf('<');
  return minimalEdit(
    _file,
    _source,
    '${_source.substring(0, at)}<=${_source.substring(at + 1)}',
  );
}

void main() {
  group('MutatorSelection', () {
    test('parse reads include and exclude, defaulting to empty', () {
      final s = MutatorSelection.parse('{"include":["<*"]}');
      expect(s.include, ['<*']);
      expect(s.exclude, isEmpty);
    });

    test('parse rejects malformed input', () {
      expect(() => MutatorSelection.parse('[]'), throwsFormatException);
      expect(
        () => MutatorSelection.parse('{"include":[1]}'),
        throwsFormatException,
      );
    });

    test('fromEnv and problem tolerate an unreadable value', () {
      expect(MutatorSelection.fromEnv({}), isNull);
      expect(MutatorSelection.fromEnv({mutatorsEnv: 'nope'}), isNull);
      expect(MutatorSelection.problem({}), isNull);
      expect(MutatorSelection.problem({mutatorsEnv: '{}'}), isNull);
      expect(MutatorSelection.problem({mutatorsEnv: 'nope'}), isNotNull);
    });

    test('exclude wins over include', () {
      final s = MutatorSelection(include: ['<*'], exclude: ['<→<=']);
      expect(mutatorExcluded(_lt(), _source, s), isTrue);
    });

    test('hits report matching globs by key', () {
      final s = MutatorSelection(include: ['<*', '>*'], exclude: ['<→<=']);
      expect(mutatorHits(_lt(), _source, s), ['include:<*', 'exclude:<→<=']);
    });

    test('globs that matched nothing are warned about', () {
      final s = MutatorSelection(include: ['<*', 'zz*']);
      final warnings = unmatchedMutatorWarnings(s, ['include:<*']);
      expect(warnings, hasLength(1));
      expect(warnings.single, contains('zz*'));
    });
  });
}
