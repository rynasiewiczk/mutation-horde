import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

void main() {
  late Directory root;
  setUp(() => root = Directory.systemTemp.createTempSync('list_imports'));
  tearDown(() => root.deleteSync(recursive: true));

  void write(String path, String body) => File('${root.path}/$path')
    ..createSync(recursive: true)
    ..writeAsStringSync(body);

  ProcessResult run(List<String> args) => Process.runSync(
    Platform.resolvedExecutable,
    ['bin/list_imports.dart', ...args],
  );

  test('prints the forward graph as sorted JSON, keyed by workspace path', () {
    write('lib/b.dart', '');
    write('lib/a.dart', "import 'package:pkg/b.dart';\nimport 'dart:io';\n");
    write('test/a_test.dart', "import '../lib/a.dart';\nimport 'x.dart';\n");
    write('test/x.dart', '');
    final result = run(['--package', 'pkg', '--workspace', root.path]);
    expect(result.exitCode, 0, reason: '${result.stderr}');
    final out = '${result.stdout}'.trim();
    expect(jsonDecode(out), {
      'lib/a.dart': ['lib/b.dart'],
      'lib/b.dart': <String>[],
      'test/a_test.dart': ['lib/a.dart', 'test/x.dart'],
      'test/x.dart': <String>[],
    });
    expect((jsonDecode(out) as Map).keys.toList(), [
      'lib/a.dart',
      'lib/b.dart',
      'test/a_test.dart',
      'test/x.dart',
    ]);
  });

  test('--package is required', () {
    expect(run(['--workspace', root.path]).exitCode, 64);
  });
}
