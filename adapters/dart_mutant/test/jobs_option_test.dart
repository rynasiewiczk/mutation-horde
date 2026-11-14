import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/options.dart';

const _base = [
  '--lib', 'lib', '--test-dir', 'test', '--package', 'p', //
  '--target', 'lib/a.dart', '--tests', 'test/a_test.dart', '--report', 'r.json',
];

void main() {
  test('parses --jobs 4', () {
    expect(Options.parse([..._base, '--jobs', '4']).jobs, 4);
  });

  test('defaults to 1', () {
    expect(Options.parse(_base).jobs, 1);
  });

  for (final bad in ['0', '-2', 'x', '1.5']) {
    test('rejects --jobs $bad', () {
      expect(
        () => Options.parse([..._base, '--jobs', bad]),
        throwsA(
          isA<FormatException>().having(
            (e) => e.message,
            'message',
            contains('--jobs'),
          ),
        ),
      );
    });
  }

  test('no per-shard -j literal in bin/', () {
    final literal = RegExp(r"'-j',\s*'1'");
    for (final f in Directory('bin').listSync().whereType<File>()) {
      expect(literal.hasMatch(f.readAsStringSync()), isFalse, reason: f.path);
    }
  });

  test('controller config passes \${jobs} in its single argv', () {
    // One argv serves every platform; only the executable is per OS.
    final config = File(
      '../../../../.mutation-controller.json',
    ).readAsStringSync();
    expect(RegExp(r'"--jobs", "\$\{jobs\}"').allMatches(config).length, 1);
  });
}
