import 'package:test/test.dart';

import '../lib/src/diff.dart';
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

  group('run identity', () {
    const base = [
      ..._layout,
      '--target',
      'src/a.dart',
      '--tests',
      'spec/a_test.dart',
      '--report',
      'r.json',
    ];

    test('timeout and sample are read from the effective arguments', () {
      final o = Options.parse([
        ...base,
        '--timeout',
        '160',
        '--',
        '--sample',
        '20',
      ]);
      expect(o.timeoutSetting, 160);
      expect(o.sampleSetting, 20);
    });

    test('both are null when unset or unreadable', () {
      expect(Options.parse(base).timeoutSetting, isNull);
      expect(Options.parse(base).sampleSetting, isNull);
      expect(Options.parse([...base, '--', '--sample']).sampleSetting, isNull);
      expect(
        Options.parse([...base, '--', '--sample', 'x']).sampleSetting,
        isNull,
      );
    });

    test('the last --sample wins', () {
      expect(
        Options.parse([
          ...base,
          '--',
          '--sample',
          '5',
          '--sample=9',
        ]).sampleSetting,
        9,
      );
    });

    test('the --sample=N form is read too', () {
      expect(Options.parse([...base, '--', '--sample=7']).sampleSetting, 7);
    });
  });

  group('--mutant', () {
    final id = Edit('lib/a.dart', 3, 4, '', '-').id;
    List<String> args({
      String? mutant,
      String tests = 't',
      bool original = true,
    }) => [
      ..._layout,
      '--target',
      'src',
      '--tests',
      tests,
      '--report',
      'r.json',
      if (mutant != null) ...['--mutant', mutant],
      if (original) ...['--original', '+'],
    ];

    test('carries the id and original', () {
      final o = Options.parse(args(mutant: id));
      expect(o.mutantId, id);
      expect(o.mutantOriginal, '+');
      expect(Options.parse(args()).mutantId, isNull);
    });

    test('empty coveredBy is rejected', () {
      expect(
        () => Options.parse(args(mutant: id, tests: ' ')),
        throwsFormatException,
      );
    });

    test('--original is required', () {
      expect(
        () => Options.parse(args(mutant: id, original: false)),
        throwsFormatException,
      );
    });

    test('a malformed id or an escaping path is rejected', () {
      for (final bad in [
        'nonsense',
        Edit('../x.dart', 1, 2, '', '-').id,
        Edit('/abs.dart', 1, 2, '', '-').id,
      ]) {
        expect(
          () => Options.parse(args(mutant: bad)),
          throwsFormatException,
          reason: bad,
        );
      }
    });
  });
}
