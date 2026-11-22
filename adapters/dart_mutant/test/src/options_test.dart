import 'package:dart_mutant_adapter/src/options.dart';
import 'package:test/test.dart';

void main() {
  List<String> args({String tests = 't', List<String> extra = const []}) => [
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
    ...extra,
  ];

  test('empty tests are rejected, never a whole-suite fallback', () {
    expect(
      () => Options.parse(args(tests: ' ')),
      throwsA(
        isA<FormatException>().having(
          (e) => e.message,
          'message',
          contains('nothing to run'),
        ),
      ),
    );
  });

  test('the single-mutant arguments are no longer accepted', () {
    for (final arg in ['--mutant', '--original', '--flaky']) {
      expect(
        () => Options.parse(args(extra: [arg, 'x'])),
        throwsFormatException,
        reason: arg,
      );
    }
  });
}
