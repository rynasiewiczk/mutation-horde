import 'package:test/test.dart';

import '../lib/src/options.dart';

const _layout = ['--lib', 'src', '--test-dir', 'spec', '--package', 'pkg'];

void main() {
  test('layout, excludes and run values come from argv', () {
    final o = Options.parse([
      ..._layout,
      '--target',
      'src/a.dart,src/b',
      '--tests',
      'spec/a_test.dart;spec/b_test.dart',
      '--timeout',
      '60',
      '--events',
      'e.ndjson',
      '--report',
      'r.json',
      '--exclude',
      '**/*.g.dart',
      '--exclude',
      '**/gen/**',
      '--history',
      'H.md',
      '--',
      '--sample',
      '3',
    ]);
    expect(o.lib, 'src');
    expect(o.testDir, 'spec');
    expect(o.package, 'pkg');
    expect(o.targets, ['src/a.dart', 'src/b']);
    expect(o.tests, ['spec/a_test.dart', 'spec/b_test.dart']);
    expect(o.timeout, 60);
    expect(o.events, 'e.ndjson');
    expect(o.report, 'r.json');
    expect(o.excludes, ['**/*.g.dart', '**/gen/**']);
    expect(o.history, 'H.md');
    expect(o.extra, ['--sample', '3']);
    expect(o.nested, isTrue);
  });

  test('empty tests are rejected, never widened to the whole test dir', () {
    for (final tests in ['', ' ; ']) {
      expect(
        () => Options.parse([
          ..._layout,
          '--target',
          'src',
          '--tests',
          tests,
          '--report',
          'r.json',
        ]),
        throwsFormatException,
      );
    }
  });

  test('--no-recursive turns nested off', () {
    expect(
      Options.parse([
        ..._layout,
        '--target',
        'src',
        '--tests',
        't',
        '--report',
        'r',
        '--no-recursive',
      ]).nested,
      isFalse,
    );
  });

  for (final missing in [
    '--lib',
    '--test-dir',
    '--package',
    '--target',
    '--tests',
    '--report',
  ]) {
    test('$missing is required', () {
      final args = [
        ..._layout,
        '--target',
        'src',
        '--tests',
        't',
        '--report',
        'r',
      ];
      final i = args.indexOf(missing);
      args.removeRange(i, i + 2);
      expect(() => Options.parse(args), throwsFormatException);
    });
  }

  test('an unknown flag and a non-numeric timeout are rejected', () {
    expect(
      () => Options.parse([
        ..._layout,
        '--target',
        's',
        '--tests',
        't',
        '--report',
        'r',
        '--bogus',
      ]),
      throwsFormatException,
    );
    expect(
      () => Options.parse([
        ..._layout,
        '--target',
        's',
        '--tests',
        't',
        '--report',
        'r',
        '--timeout',
        'x',
      ]),
      throwsFormatException,
    );
  });
}
