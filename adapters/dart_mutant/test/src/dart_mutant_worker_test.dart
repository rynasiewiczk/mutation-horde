import 'dart:io';

import 'package:test/test.dart';

import '../../lib/src/dart_mutant_worker.dart';

void main() {
  Map<String, String> env({
    String? ignoreFile,
    bool audit = false,
    String? lcovPath,
    String? flakyPath,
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
    flakyPath: flakyPath,
  );

  test('shardEnvironment joins tests and omits optional files when null', () {
    final e = env();
    expect(e['DART_MUTANT_TESTS'], 'a;b');
    expect(e['MUTATION_TIMEOUT'], '5');
    expect(e.length, 6);
  });

  test('shardEnvironment passes the flaky list, even in an audit run', () {
    expect(env(flakyPath: '/f.json')['MUTATION_FLAKY'], '/f.json');
    expect(env(flakyPath: '/f.json', audit: true)['MUTATION_FLAKY'], '/f.json');
    expect(env().containsKey('MUTATION_FLAKY'), isFalse);
  });

  test('shardEnvironment rejects a relative ignore file', () {
    expect(() => env(ignoreFile: 'rules'), throwsArgumentError);
  });

  test('shardEnvironment leaves ignores and lcov out of an audit run', () {
    final e = env(ignoreFile: '/abs/rules', lcovPath: '/abs/l', audit: true);
    expect(e.length, 7);
    expect(e.containsKey('MUTATION_IGNORE_FILE'), isFalse);
    expect(e['MUTATION_AUDIT'], '1');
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

  group('childEnvironment', () {
    Map<String, String> shard({String? ignoreFile, bool audit = false}) =>
        shardEnvironment(
          path: '/p',
          shimDir: '/shim',
          tests: const [],
          eventsPath: '/tmp/e',
          lib: 'lib',
          timeoutSeconds: 1,
          testConcurrency: 1,
          ignoreFile: ignoreFile,
          audit: audit,
        );

    test('an inherited rules file never reaches a normal run without one', () {
      final e = childEnvironment({'MUTATION_IGNORE_FILE': '/evil'}, shard());
      expect(e.containsKey('MUTATION_IGNORE_FILE'), isFalse);
    });

    test('an inherited coverage file never reaches an audit', () {
      final e = childEnvironment({'mutation_lcov': '/l'}, shard(audit: true));
      expect(
        e.keys.map((k) => k.toUpperCase()),
        isNot(contains('MUTATION_LCOV')),
      );
    });

    test('inherited audit and flaky values are dropped in any case', () {
      final e = childEnvironment({
        'Mutation_Audit': '1',
        'MUTATION_FLAKY': '/f',
      }, shard());
      expect(
        e.keys.map((k) => k.toUpperCase()),
        isNot(contains('MUTATION_AUDIT')),
      );
      expect(e.containsKey('MUTATION_FLAKY'), isFalse);
    });

    test('unrelated variables are kept and shard values win', () {
      final e = childEnvironment({
        'HOME': '/h',
        'PATH': '/old',
      }, shard(ignoreFile: '/abs/i.json'));
      expect(e['HOME'], '/h');
      expect(e['PATH'], startsWith('/shim'));
      expect(e['MUTATION_IGNORE_FILE'], '/abs/i.json');
    });
  });
}
