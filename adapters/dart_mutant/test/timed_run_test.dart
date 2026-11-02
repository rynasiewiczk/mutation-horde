import 'dart:async';

import 'package:test/test.dart';

import '../lib/src/timed_run.dart';

void main() {
  test('a run that ends in time keeps its exit code', () async {
    final killed = <int>[];
    final r = await timedRun(
      pid: 7,
      exitCode: Future.value(3),
      limit: const Duration(seconds: 5),
      kill: (pid) async => killed.add(pid),
    );
    expect(r, (exitCode: 3, timedOut: false));
    expect(killed, isEmpty);
  });

  test('a run past its limit is tree-killed and reported timed out', () async {
    final exit = Completer<int>();
    final killed = <int>[];
    final r = await timedRun(
      pid: 7,
      exitCode: exit.future,
      limit: const Duration(milliseconds: 20),
      kill: (pid) async {
        killed.add(pid);
        exit.complete(-1);
      },
    );
    expect(r.timedOut, isTrue);
    expect(killed, [7]);
  });

  test('no limit never kills', () async {
    final r = await timedRun(
      pid: 7,
      exitCode: Future.delayed(const Duration(milliseconds: 30), () => 0),
      limit: null,
      kill: (_) async => fail('killed'),
    );
    expect(r, (exitCode: 0, timedOut: false));
  });

  test('a timing line is id, elapsed ms, limit ms or -, status', () {
    expect(
      timingLine(
        id: 'lib/a.dart:1:2:IQ==',
        elapsed: const Duration(milliseconds: 1500),
        limit: const Duration(seconds: 20),
        status: 'Survived',
      ),
      'lib/a.dart:1:2:IQ==	1500	20000	Survived',
    );
    expect(
      timingLine(
        id: 'baseline',
        elapsed: Duration.zero,
        limit: null,
        status: 'exit 0',
      ),
      'baseline	0	-	exit 0',
    );
  });
}
