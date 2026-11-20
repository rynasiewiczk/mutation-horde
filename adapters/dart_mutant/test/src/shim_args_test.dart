import 'package:test/test.dart';

import '../../lib/src/shim_args.dart';

void main() {
  test('a valid env concurrency is passed as --concurrency', () {
    expect(
      flutterTestArgs(['test', '-x'], ['a_test.dart'], {
        'MUTATION_TEST_CONCURRENCY': '3',
      }),
      ['test', '--concurrency=3', '-x', '-r', 'json', 'a_test.dart'],
    );
  });

  test('the reporter dart_mutant passes is dropped so json stays in force', () {
    for (final reporter in [
      ['--reporter=compact'],
      ['--reporter', 'compact'],
      ['-r', 'expanded'],
      ['-rcompact'],
    ]) {
      expect(
        flutterTestArgs(['test', ...reporter, '-x'], ['a_test.dart'], {}),
        ['test', '-x', '-r', 'json', 'a_test.dart'],
      );
    }
  });

  test('absent, invalid or sub-1 concurrency leaves the argv unthrottled', () {
    for (final env in [
      <String, String>{},
      {'MUTATION_TEST_CONCURRENCY': 'x'},
      {'MUTATION_TEST_CONCURRENCY': '0'},
    ]) {
      expect(flutterTestArgs(['test'], ['a_test.dart'], env), [
        'test',
        '-r',
        'json',
        'a_test.dart',
      ]);
    }
  });

  test('the json reporter follows the reporter flag dart_mutant passes', () {
    final argv = flutterTestArgs(
      ['test', '--reporter=compact'],
      ['a_test.dart'],
      {},
    );
    expect(
      argv.lastIndexOf('json'),
      greaterThan(argv.indexOf('--reporter=compact')),
    );
  });
}
