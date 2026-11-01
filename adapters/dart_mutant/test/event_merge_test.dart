import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/event_merge.dart';
import '../lib/src/report_merge.dart';

String _tested(String id) => jsonEncode({
  'type': 'mutantTested',
  'mutant': {'id': id, 'status': 'Killed'},
});

void main() {
  late Directory dir;
  late List<File> files;
  late List<String> out;
  late EventMerge merge;

  setUp(() {
    dir = Directory.systemTemp.createTempSync('event_merge');
    files = [for (var k = 0; k < 3; k++) File('${dir.path}/s$k.jsonl')];
    out = [];
    merge = EventMerge([for (final f in files) f.path], out.add);
  });
  tearDown(() => dir.deleteSync(recursive: true));

  void append(int k, String text) =>
      files[k].writeAsStringSync(text, mode: FileMode.append);

  test('interleaved partial writes forward only whole lines', () {
    final a = _tested('a'), b = _tested('b'), c = _tested('c');
    append(0, a.substring(0, 5));
    append(1, '$b\n${c.substring(0, 3)}');
    merge.pump();
    expect(out, [b]);
    append(0, '${a.substring(5)}\n');
    append(2, 'zż'); // multi-byte char split across the next write
    merge.pump();
    expect(out, [b, a]);
    append(1, '${c.substring(3)}\n');
    append(2, 'ł\n');
    merge.pump();
    expect(out, [b, a, c, 'zżł']);
  });

  test('missing files are tolerated until they appear', () {
    merge.pump();
    expect(out, isEmpty);
    append(2, '${_tested('x')}\n');
    merge.pump();
    expect(out, [_tested('x')]);
  });

  test('shard runFinished lines are swallowed; one is emitted at the end', () {
    final finished = jsonEncode({'type': 'runFinished', 'report': 'r'});
    append(0, '$finished\n');
    append(1, '${_tested('a')}\n$finished\n');
    append(2, '${_tested('b')}'); // unterminated tail is flushed at finish
    merge.finish(finished);
    expect(out, [_tested('a'), _tested('b'), finished]);
  });

  test('matched-event count equals report mutant count', () {
    final ids = [
      ['a1', 'a2'],
      ['b1'],
      ['c1', 'c2', 'c3'],
    ];
    for (var k = 0; k < 3; k++) {
      for (final id in ids[k]) {
        append(k, '${_tested(id)}\n');
      }
    }
    merge.finish(jsonEncode({'type': 'runFinished'}));
    final tested = out.where((l) => l.contains('mutantTested')).length;
    final report = mergeReports([
      for (var k = 0; k < 3; k++)
        FileOutcome(
          shardRoot: 's$k',
          file: 'lib/f$k.dart',
          report: {
            'schemaVersion': '1',
            'files': {
              'lib/f$k.dart': {
                'mutants': [
                  for (final id in ids[k]) {'id': id, 'status': 'Killed'},
                ],
              },
            },
          },
        ),
    ]);
    expect(tested, (report['metrics'] as Map)['totalMutants']);
  });

  test('forwarded events carry real-root-relative paths and ids', () {
    final roots = [for (var k = 0; k < 3; k++) '${dir.path}/s$k'];
    final rebasing = EventMerge(
      [for (final f in files) f.path],
      out.add,
      shardRoots: roots,
    );
    final abs = '${roots[1]}/lib/a.dart';
    final tested = jsonEncode({
      'type': 'mutantTested',
      'file': abs,
      'mutant': {'id': '$abs:1:2:Kw==', 'status': 'Killed'},
    });
    final started = jsonEncode({
      'type': 'mutantStarted',
      'id': '$abs:1:2:Kw==',
    });
    append(1, '$tested\n$started\n');
    rebasing.pump();
    final first = jsonDecode(out[0]) as Map;
    expect(first['file'], 'lib/a.dart');
    expect((first['mutant'] as Map)['id'], 'lib/a.dart:1:2:Kw==');
    expect((jsonDecode(out[1]) as Map)['id'], 'lib/a.dart:1:2:Kw==');
  });
}
