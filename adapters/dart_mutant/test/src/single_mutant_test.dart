import 'dart:io';

import 'package:dart_mutant_adapter/src/diff.dart' show Edit;
import 'package:dart_mutant_adapter/src/single_mutant.dart';
import 'package:test/test.dart';

void main() {
  const original = 'int f(int a) => a + 1;\n';
  late Directory dir;
  late String path;

  setUp(() {
    dir = Directory.systemTemp.createTempSync('single_mutant_src_test');
    path = '${dir.path}/a.dart';
    File(path).writeAsStringSync(original);
  });
  tearDown(() => dir.deleteSync(recursive: true));

  test('backup and marker live beside the source while mutated', () async {
    final seen = <String, bool>{};
    await runSingleMutant(
      edit: Edit('lib/a.dart', 18, 19, '+', '-'),
      filePath: path,
      tests: ['t'],
      emit: (_) {},
      run: (_, _) async {
        seen['backup'] = File(backupPathOf(path)).existsSync();
        seen['applied'] = File('${backupPathOf(path)}.applied').existsSync();
        seen['tmp'] = File('${backupPathOf(path)}.tmp').existsSync();
        return (exitCode: 0, output: '', stdoutOnly: '', timedOut: false);
      },
    );
    expect(seen, {'backup': true, 'applied': true, 'tmp': false});
    expect(File(path).readAsStringSync(), original);
    expect(File(backupPathOf(path)).existsSync(), isFalse);
    expect(File('${backupPathOf(path)}.applied').existsSync(), isFalse);
  });

  test('recoverBackup without a marker keeps an unmarked source on start', () {
    File(backupPathOf(path)).writeAsStringSync('older');
    expect(recoverBackup(path, onlyIfApplied: true), isFalse);
    expect(File(path).readAsStringSync(), original);
    expect(File(backupPathOf(path)).existsSync(), isFalse);
  });

  test('recoverBackup with no backup restores nothing', () {
    expect(recoverBackup(path), isFalse);
    expect(File(path).readAsStringSync(), original);
  });

  test('reportMutant passes the event mutant through without coveredBy', () {
    final m = reportMutant({
      'mutant': {
        'status': 'Killed',
        'killedBy': ['t: a'],
      },
    });
    expect(m['killedBy'], ['t: a']);
    expect(m.containsKey('coveredBy'), isFalse);
    expect(
      reportMutant({
        'mutant': {'status': 'Timeout'},
      }).containsKey('killedBy'),
      isFalse,
    );
  });
}
