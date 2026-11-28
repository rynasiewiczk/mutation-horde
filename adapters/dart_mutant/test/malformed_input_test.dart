import 'dart:io';

import 'package:test/test.dart';

/// Runs `bin/adapter.dart` itself, as the controller does, with a malformed
/// `MUTATION_RERUN` file: the run must end in an adapter error and never fall
/// back to a whole-file run.
void main() {
  late Directory work;
  late String adapter;

  setUp(() {
    adapter = File('bin/adapter.dart').absolute.path;
    work = Directory.systemTemp.createTempSync('malformed_input_');
    File('${work.path}/pubspec.yaml').writeAsStringSync('name: pkg\n');
    Directory('${work.path}/lib').createSync();
    File('${work.path}/lib/a.dart').writeAsStringSync('int a() => 1;\n');
  });
  tearDown(() => work.deleteSync(recursive: true));

  ProcessResult run(Map<String, String> env) => Process.runSync(
    Platform.resolvedExecutable,
    [
      'run',
      adapter,
      '--lib',
      'lib',
      '--test-dir',
      'test',
      '--package',
      'pkg',
      '--target',
      'lib/a.dart',
      '--tests',
      'test/a_test.dart',
      '--report',
      '${work.path}/report.json',
      '--events',
      '${work.path}/events.jsonl',
    ],
    workingDirectory: work.path,
    environment: env,
  );

  void expectAdapterError(ProcessResult r) {
    expect(r.exitCode, isNot(0), reason: '${r.stdout}${r.stderr}');
    expect(r.stderr, contains('MUTATION_RERUN'));
    expect(
      File('${work.path}/events.jsonl').existsSync(),
      isFalse,
      reason: 'no run started',
    );
    expect(File('${work.path}/report.json').existsSync(), isFalse);
  }

  test(
    'a malformed re-run file is an adapter error, never a whole-file run',
    () {
      final bad = File('${work.path}/rerun.json')
        ..writeAsStringSync('{not json');
      expectAdapterError(run({'MUTATION_RERUN': bad.path}));
    },
  );

  test('a missing re-run file is an adapter error, never a whole-file run', () {
    expectAdapterError(run({'MUTATION_RERUN': '${work.path}/absent.json'}));
  });

  test('a re-run file of the wrong shape is an adapter error', () {
    final bad = File('${work.path}/rerun.json')..writeAsStringSync('{"id": 3}');
    expectAdapterError(run({'MUTATION_RERUN': bad.path}));
  });
}
