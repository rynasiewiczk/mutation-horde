import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

import '../../lib/src/file_queue.dart';
import '../../lib/src/parallel_run.dart';

class _Shard implements ShardWorker {
  _Shard(this.root, {this.green = true, this.fail = false});
  final String root;
  final bool green;
  final bool fail;

  @override
  Future<bool> baseline() async => green;

  @override
  Future<bool> recover() async => true;

  @override
  Future<Map<String, dynamic>> run(String file) async {
    if (fail) throw StateError('boom');
    return {
      'schemaVersion': '1',
      'thresholds': {'high': 80, 'low': 60},
      'files': {
        '$root/$file': {
          'language': 'dart',
          'source': '',
          'mutants': [
            {'id': '$root/$file:0:1:x', 'status': 'Survived'},
          ],
        },
      },
    };
  }
}

void main() {
  late Directory dir;
  setUp(() => dir = Directory.systemTemp.createTempSync('parallel_unit'));
  tearDown(() => dir.deleteSync(recursive: true));

  String root() =>
      (Directory('${dir.path}/s')..createSync()).path.replaceAll(r'\', '/');

  test('runParallel merges the report and passes tests to coveredBy', () async {
    final r = root();
    final run = await runParallel(
      files: ['lib/a.dart'],
      shardPackageRoots: [r],
      eventPaths: ['${dir.path}/e.ndjson'],
      workers: [_Shard(r)],
      forward: (_) {},
      tests: ['test/a_test.dart'],
      pumpEvery: const Duration(milliseconds: 1),
    );
    final m = (run.report['files'] as Map)['lib/a.dart'] as Map;
    expect((m['mutants'] as List).single['coveredBy'], ['test/a_test.dart']);
    expect(run.queue.done, {'lib/a.dart': 0});
  });

  test(
    'a failing worker lands in failedFiles and marks the run partial',
    () async {
      final r = root();
      final run = await runParallel(
        files: ['lib/a.dart'],
        shardPackageRoots: [r],
        eventPaths: ['${dir.path}/e.ndjson'],
        workers: [_Shard(r, fail: true)],
        forward: (_) {},
        pumpEvery: const Duration(milliseconds: 1),
      );
      expect((run.report['metrics'] as Map)['partial'], isTrue);
      expect((run.report['failedFiles'] as Map).keys, ['lib/a.dart']);
      expect(() => jsonEncode(run.report), returnsNormally);
    },
  );

  test('a red baseline runs no mutant and reports every file failed', () async {
    final r = root();
    final run = await runParallel(
      files: ['lib/a.dart', 'lib/b.dart'],
      shardPackageRoots: [r],
      eventPaths: ['${dir.path}/e.ndjson'],
      workers: [_Shard(r, green: false)],
      forward: (_) {},
      pumpEvery: const Duration(milliseconds: 1),
    );
    expect(run.queue.redBaselines, [0]);
    expect((run.report['failedFiles'] as Map).keys.toSet(), {
      'lib/a.dart',
      'lib/b.dart',
    });
    expect(run.report['schemaVersion'], '1');
  });

  group('physicalCores', () {
    test('falls back to logical on unparsable or non-positive output', () {
      expect(physicalCores(os: 'windows', query: (_) => 'x\n', logical: 7), 7);
      expect(physicalCores(os: 'macos', query: (_) => '0\n', logical: 7), 7);
    });

    test('falls back to logical on an empty lscpu or unknown os', () {
      expect(physicalCores(os: 'linux', query: (_) => '# h\n', logical: 3), 3);
      expect(physicalCores(os: 'fuchsia', query: (_) => '9', logical: 5), 5);
    });

    test('linux counts distinct core,socket pairs', () {
      expect(
        physicalCores(
          os: 'linux',
          query: (_) => '0,0\n1,0\n0,1\n1,1\n0,0\n',
          logical: 16,
        ),
        4,
      );
    });
  });
}
