import 'dart:convert';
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

  test('the bundled descriptor passes \${jobs} in its single argv', () {
    // The wizard writes every dart_mutant config from this descriptor. One argv serves every platform;
    // only the executable is per OS.
    final descriptor =
        jsonDecode(
              File(
                '../../core/src/main/resources/adapters/dart_mutant.json',
              ).readAsStringSync(),
            )
            as Map<String, dynamic>;
    final adapter =
        (descriptor['workspace'] as Map<String, dynamic>)['adapter']
            as Map<String, dynamic>;
    final run = (adapter['run'] as List).cast<String>();
    final at = [
      for (var i = 0; i < run.length - 1; i++)
        if (run[i] == '--jobs') i,
    ];
    expect(at, hasLength(1), reason: '$run');
    expect(run[at.single + 1], r'${jobs}');
    expect(adapter['windows'], {'executable': 'dart.bat'});
    expect(adapter.containsKey('unix'), isFalse);
  });
}
