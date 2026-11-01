import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/file_queue.dart';
import '../lib/src/parallel_run.dart';
import '../lib/src/tree_hash.dart';

/// Stands in for a dart_mutant shard: appends live events to its own events
/// file with shard-absolute paths, and returns a report keyed the same way.
class _FakeShard implements ShardWorker {
  _FakeShard(this.root, this.events, this.log, {this.delay = 1});

  final String root;
  final String events;
  final List<String> log;
  final int delay;

  @override
  Future<bool> baseline() async => true;

  @override
  Future<bool> recover() async => true;

  @override
  Future<Map<String, dynamic>> run(String file) async {
    log.add('$root $file');
    final abs = '$root/$file';
    File(abs)
      ..parent.createSync(recursive: true)
      ..writeAsStringSync('mutated');
    final id = '$abs:0:1:Kw==';
    File(events).writeAsStringSync(
      '${jsonEncode({
        'type': 'mutantTested',
        'file': abs,
        'mutant': {'id': id, 'status': 'Killed'},
      })}\n'
      '${jsonEncode({'type': 'runFinished'})}\n',
      mode: FileMode.append,
    );
    await Future<void>.delayed(Duration(milliseconds: delay));
    return {
      'schemaVersion': '1',
      'thresholds': {'high': 80, 'low': 60},
      'files': {
        abs: {
          'language': 'dart',
          'source': '',
          'mutants': [
            {'id': id, 'status': 'Killed'},
          ],
        },
      },
    };
  }
}

void main() {
  late Directory dir;
  setUp(() => dir = Directory.systemTemp.createTempSync('parallel_run'));
  tearDown(() => dir.deleteSync(recursive: true));

  test('N=2: files split across shards, one stream, one merged report, '
      'real tree untouched', () async {
    final real = Directory('${dir.path}/real')..createSync();
    final files = [for (var i = 0; i < 6; i++) 'lib/f$i.dart'];
    for (final f in files) {
      File('${real.path}/$f')
        ..parent.createSync(recursive: true)
        ..writeAsStringSync('original $f');
    }
    final before = treeHash([real.path]);
    final roots = [
      for (var k = 0; k < 2; k++)
        (Directory('${dir.path}/s$k')..createSync()).path.replaceAll(r'\', '/'),
    ];
    final events = [for (var k = 0; k < 2; k++) '${dir.path}/e$k.ndjson'];
    final log = <String>[];
    final out = <String>[];
    final run = await runParallel(
      files: files,
      shardPackageRoots: roots,
      eventPaths: events,
      workers: [
        _FakeShard(roots[0], events[0], log, delay: 5),
        _FakeShard(roots[1], events[1], log, delay: 1),
      ],
      forward: out.add,
      pumpEvery: const Duration(milliseconds: 2),
    );
    run.finish(jsonEncode({'type': 'runFinished', 'report': 'r.json'}));

    for (final root in roots) {
      expect(log.where((l) => l.startsWith('$root ')), isNotEmpty);
    }
    expect(log, hasLength(files.length));

    final finished = out.where((l) => l.contains('runFinished')).toList();
    expect(finished, hasLength(1));
    expect(out.last, finished.single);
    final tested = [
      for (final l in out)
        if (l.contains('mutantTested')) jsonDecode(l) as Map,
    ];
    expect(tested.map((e) => e['file']).toSet(), files.toSet());

    final report = run.report;
    expect((report['files'] as Map).keys.toSet(), files.toSet());
    expect((report['metrics'] as Map)['totalMutants'], files.length);
    expect((report['metrics'] as Map)['partial'], isFalse);
    expect(() => jsonEncode(report), returnsNormally);

    expect(treeHash([real.path]), before);
  });

  test('physicalCores parses each platform query', () {
    expect(
      physicalCores(
        os: 'windows',
        query: (_) => 'NumberOfCores\n-------------\n6\n',
        logical: 12,
      ),
      6,
    );
    expect(
      physicalCores(
        os: 'linux',
        query: (_) => '# Core,Socket\n0,0\n0,0\n1,0\n1,0\n',
        logical: 4,
      ),
      2,
    );
    expect(physicalCores(os: 'macos', query: (_) => '8\n', logical: 16), 8);
    expect(
      physicalCores(
        os: 'windows',
        query: (_) => throw const ProcessException('x', []),
        logical: 12,
      ),
      12,
    );
  });
}
