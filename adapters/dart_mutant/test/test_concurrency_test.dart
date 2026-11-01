import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/options.dart';
import '../lib/src/shim_args.dart';

void main() {
  test('the env concurrency reaches the flutter test argv', () {
    expect(
      flutterTestArgs(['test', '-x'], ['a_test.dart'], {
        'MUTATION_TEST_CONCURRENCY': '3',
      }),
      ['test', '-r', 'failures-only', '--concurrency=3', '-x', 'a_test.dart'],
    );
  });

  test('absent or invalid env keeps the unthrottled argv', () {
    for (final env in [
      <String, String>{},
      {'MUTATION_TEST_CONCURRENCY': 'x'},
    ]) {
      expect(flutterTestArgs(['test'], ['a_test.dart'], env), [
        'test',
        '-r',
        'failures-only',
        'a_test.dart',
      ]);
    }
  });

  test('adapter concurrency is max(1, cores ~/ jobs)', () {
    Options opts(int jobs) => Options.parse([
      '--lib',
      'lib',
      '--test-dir',
      'test',
      '--package',
      'p',
      '--target',
      'lib/a',
      '--tests',
      'a',
      '--report',
      'r',
      '--jobs',
      '$jobs',
    ]);
    expect(opts(4).testConcurrency(16), 4);
    expect(opts(3).testConcurrency(8), 2);
    expect(opts(8).testConcurrency(4), 1);
  });

  test('adapter passes physical-core concurrency to the shim', () {
    String flat(String path) =>
        File(path).readAsStringSync().replaceAll(RegExp(r'\s+'), ' ');
    expect(
      flat('bin/adapter.dart'),
      contains('options.testConcurrency(physicalCores())'),
    );
    expect(
      flat('lib/src/dart_mutant_worker.dart'),
      contains("'MUTATION_TEST_CONCURRENCY': '\$testConcurrency'"),
    );
  });
}
