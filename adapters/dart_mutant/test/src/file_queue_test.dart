import 'package:test/test.dart';

import 'package:dart_mutant_adapter/src/file_queue.dart';

class _FakeWorker implements ShardWorker {
  _FakeWorker(
    this.id,
    this.log, {
    this.delay = 1,
    this.failOn,
    this.red = false,
    this.baselineThrows = false,
    this.recovers = true,
    this.alwaysFail = false,
  });

  final int id;
  final List<String> log;
  final int delay;
  final String? failOn;
  final bool red;
  final bool baselineThrows;
  final bool recovers;
  final bool alwaysFail;

  @override
  Future<bool> baseline() async {
    log.add('baseline $id');
    if (baselineThrows) throw StateError('no baseline');
    return !red;
  }

  @override
  Future<bool> recover() async {
    log.add('recover $id');
    return recovers;
  }

  @override
  Future<Map<String, dynamic>> run(String file) async {
    log.add('start $id $file');
    await Future<void>.delayed(Duration(milliseconds: delay));
    log.add('end $id $file');
    if (alwaysFail || file == failOn) throw StateError('boom');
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

  test('a failed worker is recovered before it takes its next file', () async {
    final log = <String>[];
    await runFileQueue(_files, [_FakeWorker(0, log, failOn: 'lib/f0.dart')]);
    final i = log.indexOf('end 0 lib/f0.dart');
    expect(log[i + 1], 'recover 0');
    expect(log[i + 2], startsWith('start 0 '));
  });

  test('a worker that cannot recover is retired after one file', () async {
    final log = <String>[];
    final result = await runFileQueue(_files, [
      _FakeWorker(0, log, alwaysFail: true, recovers: false),
      _FakeWorker(1, log, delay: 5),
    ]);
    expect(log.where((l) => l.startsWith('start 0 ')).length, 1);
    expect(result.retired, [0]);
    expect(result.failed.length, 1);
    expect(result.done.length, _files.length - 1);
  });

  test('when every worker is retired the rest are notRun', () async {
    final log = <String>[];
    final result = await runFileQueue(_files, [
      _FakeWorker(0, log, alwaysFail: true, recovers: false),
    ]);
    expect(result.failed.length, 1);
    expect(result.notRun.length, _files.length - 1);
    expect(result.retired, [0]);
  });

  test('a baseline that throws marks its shard red', () async {
    final log = <String>[];
    final result = await runFileQueue(_files, [
      _FakeWorker(0, log),
      _FakeWorker(1, log, baselineThrows: true),
    ]);
    expect(result.redBaselines, [1]);
    expect(result.notRun, _files);
  });

  test('a throwing baseline is reported on stderr naming the shard', () async {
    final err = StringBuffer();
    final result = await runFileQueue(_files, [
      _FakeWorker(0, <String>[]),
      _FakeWorker(1, <String>[], baselineThrows: true),
    ], errSink: err);
    expect(err.toString(), contains('shard 1'));
    expect(err.toString(), contains('no baseline'));
    expect(err.toString(), isNot(contains('shard 0')));
    expect(result.baselineErrors.keys, [1]);
    expect(result.baselineErrors[1], contains('no baseline'));
  });

  test('a false baseline prints nothing and records no error', () async {
    final err = StringBuffer();
    final result = await runFileQueue(_files, [
      _FakeWorker(0, <String>[], red: true),
    ], errSink: err);
    expect(result.redBaselines, [0]);
    expect(err.toString(), isEmpty);
    expect(result.baselineErrors, isEmpty);
  });

  test('on abort, files already in flight are still recorded', () async {
    final log = <String>[];
    final result = await runFileQueue(_files, [
      _FakeWorker(0, log, failOn: 'lib/f0.dart', delay: 1),
      _FakeWorker(1, log, delay: 30),
    ], abortOnFailure: true);
    expect(result.done.keys, contains('lib/f1.dart'));
    final handled = {
      ...result.done.keys,
      ...result.failed.keys,
      ...result.notRun,
    };
    expect(handled, _files.toSet());
    expect(
      result.done.length + result.failed.length + result.notRun.length,
      _files.length,
    );
  });
}
