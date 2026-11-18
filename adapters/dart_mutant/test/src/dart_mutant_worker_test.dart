import 'dart:io';

import 'package:test/test.dart';

import '../../lib/src/dart_mutant_worker.dart';

void main() {
  Map<String, String> env({
    String? ignoreFile,
    bool audit = false,
    String? lcovPath,
  }) => shardEnvironment(
    path: 'p',
    shimDir: 's',
    tests: ['a', 'b'],
    eventsPath: 'e',
    lib: 'lib',
    timeoutSeconds: 5,
    testConcurrency: 2,
    ignoreFile: ignoreFile,
    audit: audit,
    lcovPath: lcovPath,
  );

  test('shardEnvironment joins tests and omits optional files when null', () {
    final e = env();
    expect(e['DART_MUTANT_TESTS'], 'a;b');
    expect(e['MUTATION_TIMEOUT'], '5');
    expect(e.length, 6);
  });

  test('shardEnvironment rejects a relative ignore file', () {
    expect(() => env(ignoreFile: 'rules'), throwsArgumentError);
  });

  test('shardEnvironment leaves ignores and lcov out of an audit run', () {
    final e = env(ignoreFile: '/abs/rules', lcovPath: '/abs/l', audit: true);
    expect(e.length, 6);
    expect(env(ignoreFile: '/abs/rules', lcovPath: '/abs/l').length, 8);
  });

  test('dartFilesUnder lists root-relative dart files only', () {
    final d = Directory.systemTemp.createTempSync('dfu');
    addTearDown(() => d.deleteSync(recursive: true));
    Directory('${d.path}/lib/x').createSync(recursive: true);
    File('${d.path}/lib/x/a.dart').writeAsStringSync('');
    File('${d.path}/lib/b.txt').writeAsStringSync('');
    expect(dartFilesUnder(d.path, 'lib'), ['lib/x/a.dart']);
    expect(dartFilesUnder(d.path, 'none'), isEmpty);
  });
}
