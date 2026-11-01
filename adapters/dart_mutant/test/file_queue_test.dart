import 'package:test/test.dart';

import '../lib/src/file_queue.dart';

class _FakeWorker implements ShardWorker {
  _FakeWorker(
    this.id,
    this.log, {
    this.delay = 1,
    this.failOn,
    this.red = false,
  });

  final int id;
  final List<String> log;
  final int delay;
  final String? failOn;
  final bool red;

  @override
  Future<bool> baseline() async {
    log.add('baseline $id');
    return !red;
  }

  @override
  Future<Map<String, dynamic>> run(String file) async {
    log.add('start $id $file');
    await Future<void>.delayed(Duration(milliseconds: delay));
    log.add('end $id $file');
    if (file == failOn) throw StateError('boom');
    return {'files': <String, dynamic>{}};
  }
}

final _files = [for (var i = 0; i < 9; i++) 'lib/f$i.dart'];

void main() {
  test(
    'uneven workers: every file once, no worker idles while files remain',
    () async {
      final log = <String>[];
      final result = await runFileQueue(_files, [
        _FakeWorker(0, log, delay: 40),
        _FakeWorker(1, log, delay: 2),
        _FakeWorker(2, log, delay: 10),
      ]);
      final started = [
        for (final l in log)
          if (l.startsWith('start')) l.split(' ').last,
      ];
      expect(started..sort(), [..._files]..sort());
      expect(result.done.keys.toSet(), _files.toSet());
      expect(result.reports.keys.toSet(), _files.toSet());
      expect(result.failed, isEmpty);
      var remaining = _files.length - 3;
      for (var i = 0; i < log.length; i++) {
        if (!log[i].startsWith('end') || remaining == 0) continue;
        final worker = log[i].split(' ')[1];
        expect(
          log[i + 1],
          startsWith('start $worker '),
          reason: 'after ${log[i]}',
        );
        remaining--;
      }
      final perWorker = {
        for (final k in ['0', '1'])
          k: log.where((l) => l.startsWith('start $k ')).length,
      };
      expect(perWorker['1']!, greaterThan(perWorker['0']!));
    },
  );

  test(
    'a worker failure marks its file failed and the run continues',
    () async {
      final log = <String>[];
      final result = await runFileQueue(_files, [
        _FakeWorker(0, log, failOn: 'lib/f0.dart'),
        _FakeWorker(1, log),
      ]);
      expect(result.failed.keys, ['lib/f0.dart']);
      expect(result.done.length, _files.length - 1);
      expect(result.aborted, isFalse);
    },
  );

  test('with abortOnFailure, a worker failure stops taking files', () async {
    final log = <String>[];
    final result = await runFileQueue(_files, [
      _FakeWorker(0, log, failOn: 'lib/f0.dart', delay: 1),
      _FakeWorker(1, log, delay: 30),
    ], abortOnFailure: true);
    expect(result.aborted, isTrue);
    expect(result.failed.keys, contains('lib/f0.dart'));
    expect(result.done.length + result.failed.length, lessThan(_files.length));
    expect(result.notRun, isNotEmpty);
  });

  test(
    'a red baseline in any shard fails the run before mutants start',
    () async {
      final log = <String>[];
      final result = await runFileQueue(_files, [
        _FakeWorker(0, log),
        _FakeWorker(1, log, red: true),
      ]);
      expect(result.redBaselines, [1]);
      expect(log.where((l) => l.startsWith('start')), isEmpty);
      expect(result.notRun, _files);
    },
  );
}
