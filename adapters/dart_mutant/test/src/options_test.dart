import 'package:dart_mutant_adapter/src/diff.dart' show Edit;
import 'package:dart_mutant_adapter/src/options.dart';
import 'package:test/test.dart';

void main() {
  List<String> args(String id, {String? original = '+', String tests = 't'}) =>
      [
        '--lib',
        'src',
        '--test-dir',
        'spec',
        '--package',
        'pkg',
        '--target',
        'src',
        '--tests',
        tests,
        '--report',
        'r.json',
        '--mutant',
        id,
        if (original != null) ...['--original', original],
      ];

  group('--flaky', () {
    test('names the flaky test list of a single-mutant run', () {
      final o = Options.parse([
        ...args(Edit('lib/a.dart', 1, 2, '', '-').id),
        '--flaky',
        '/tmp/flaky.json',
      ]);
      expect(o.flakyFile, '/tmp/flaky.json');
    });

    test('is absent by default', () {
      expect(
        Options.parse(args(Edit('lib/a.dart', 1, 2, '', '-').id)).flakyFile,
        isNull,
      );
    });
  });

  group('--mutant id path validation', () {
    test('accepts a relative path inside the package', () {
      final o = Options.parse(args(Edit('lib/a/b.dart', 1, 2, '', '-').id));
      expect(o.mutantId, Edit('lib/a/b.dart', 1, 2, '', '-').id);
      expect(o.mutantOriginal, '+');
    });

    test('rejects backslash, drive-colon and parent-segment paths', () {
      for (final file in [r'lib\a.dart', 'C:/x.dart', 'lib/../../x.dart']) {
        expect(
          () => Options.parse(args(Edit(file, 1, 2, '', '-').id)),
          throwsFormatException,
          reason: file,
        );
      }
    });

    test('rejects an absolute path and a non-id with distinct messages', () {
      expect(
        () => Options.parse(args(Edit('/abs.dart', 1, 2, '', '-').id)),
        throwsA(
          isA<FormatException>().having(
            (e) => e.message,
            'message',
            contains('relative path'),
          ),
        ),
      );
      expect(
        () => Options.parse(args('nonsense')),
        throwsA(
          isA<FormatException>().having(
            (e) => e.message,
            'message',
            contains('not a mutant id'),
          ),
        ),
      );
    });

    test('requires --original and names the empty coveredBy case', () {
      final id = Edit('lib/a.dart', 1, 2, '', '-').id;
      expect(
        () => Options.parse(args(id, original: null)),
        throwsA(
          isA<FormatException>().having(
            (e) => e.message,
            'message',
            contains('--original'),
          ),
        ),
      );
      expect(
        () => Options.parse(args(id, tests: ' ')),
        throwsA(
          isA<FormatException>().having(
            (e) => e.message,
            'message',
            contains('coveredBy'),
          ),
        ),
      );
    });
  });
}
