import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/diff.dart';
import '../lib/src/event_merge.dart';
import '../lib/src/reconcile.dart';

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

  test('warnings are emitted after shard events, before runFinished', () {
    final finished = jsonEncode({'type': 'runFinished', 'report': 'r'});
    append(0, '${_tested('a')}');
    final w = warningEvent('rule matches nothing', source: 'x.json#0');
    merge.finish(finished, warnings: [w]);
    expect(out, [_tested('a'), w, finished]);
    expect(jsonDecode(w), {
      'type': 'warning',
      'message': 'rule matches nothing',
      'source': 'x.json#0',
    });
  });

  test(
    'flakyTestsEvent names the tests sorted and once, and is null for none',
    () {
      expect(jsonDecode(flakyTestsEvent(['b', 'a', 'b'])!), {
        'type': 'flakyTests',
        'names': ['a', 'b'],
      });
      expect(flakyTestsEvent(const []), isNull);
    },
  );

  test('a flakyTests line passes through the merge unchanged', () {
    final flaky = flakyTestsEvent(['a', 'b'])!;
    final finished = jsonEncode({'type': 'runFinished', 'report': 'r'});
    merge.finish(finished, warnings: [flaky]);
    expect(out, [flaky, finished]);
  });

  test('a warning without a source omits it', () {
    expect(jsonDecode(warningEvent('m')), {'type': 'warning', 'message': 'm'});
  });

  test('events that disagree with the report surface as unmatched', () {
    const file = 'lib/f.dart', source = 'a < b';
    final evented = Edit(file, 2, 3, '<', '>').id;
    final ghost = Edit(file, 0, 1, 'a', 'b').id;
    append(0, '${_tested(evented)}\n');
    append(1, '${_tested(ghost)}\n');
    merge.finish(jsonEncode({'type': 'runFinished'}));
    final events = [
      for (final l in out)
        if (l.contains('mutantTested')) jsonDecode(l) as Map<String, dynamic>,
    ];
    Map<String, dynamic> at(int col, String replacement) => {
      'id': 'x$col',
      'mutatorName': 'm',
      'replacement': replacement,
      'status': 'Killed',
      'location': {
        'start': {'line': 1, 'column': col},
        'end': {'line': 1, 'column': col + 1},
      },
    };
    final r = reconcile(
      report: {
        'schemaVersion': '1',
        'files': {
          file: {
            'language': 'dart',
            'mutants': [at(3, '>'), at(5, 'c')],
          },
        },
      },
      events: events,
      workspaceRoot: 'root',
      readSource: (_) => source,
    );
    expect(r.matched, 1);
    expect(r.unmatchedEvents, [ghost]);
    expect(r.unmatchedMutants, hasLength(1));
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

  test('a shrunk events file resets its offset and forwarding continues', () {
    append(0, '${_tested('a')}\n${_tested('b')}\n');
    merge.pump();
    files[0].writeAsStringSync('${_tested('c')}\n');
    merge.pump();
    expect(out, [_tested('a'), _tested('b'), _tested('c')]);
  });

  test('a dropped partial tail at finish is logged', () {
    final logged = <String>[];
    final logging = EventMerge(
      [for (final f in files) f.path],
      out.add,
      log: logged.add,
    );
    append(1, '{"type":"mutantTes');
    logging.finish(jsonEncode({'type': 'runFinished'}));
    expect(logged, hasLength(1));
    expect(logged.single, contains('{"type":"mutantTes'));
  });
}
