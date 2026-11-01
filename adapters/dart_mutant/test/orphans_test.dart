import 'package:test/test.dart';

import '../lib/src/orphans.dart';

void main() {
  final baseline = DateTime.utc(2026, 10, 31, 12);
  Proc proc(int pid, int parent, String name, int minutesAfter) =>
      Proc(pid, parent, name, baseline.add(Duration(minutes: minutesAfter)));

  test('only flutter_tester started after the baseline with a dead parent', () {
    final all = [
      proc(1, 0, 'explorer.exe', -60),
      proc(10, 999, 'flutter_tester.exe', 5), // orphan: picked
      proc(11, 1, 'flutter_tester.exe', 5), // parent alive
      proc(12, 998, 'flutter_tester.exe', -5), // before the baseline
      proc(13, 997, 'dart.exe', 5), // not a test runner
      proc(14, 996, 'flutter_tester', 5), // unix name: picked
    ];
    expect(orphans(all, baseline), [10, 14]);
  });

  test(
    'a parent pid reused by a later process does not keep a child alive',
    () {
      final all = [
        proc(500, 1, 'chrome.exe', 9), // reused pid, started after the child
        proc(20, 500, 'flutter_tester.exe', 5), // orphan: picked
        proc(600, 1, 'flutter.exe', 4), // real parent, started before
        proc(21, 600, 'flutter_tester.exe', 5), // parent alive
      ];
      expect(orphans(all, baseline), [20]);
    },
  );

  group('parseProcs', () {
    test('reads pid, parent, ISO time and a name with spaces', () {
      final procs = parseProcs(
        '42 7 2026-10-31T12:05:00.0000000Z flutter_tester.exe\r\n'
        '43 7 2026-10-31T12:06:00.0000000Z Some App.exe\n',
      );
      expect(procs.map((p) => (p.pid, p.parentPid, p.name)), [
        (42, 7, 'flutter_tester.exe'),
        (43, 7, 'Some App.exe'),
      ]);
      expect(procs.first.created, DateTime.utc(2026, 10, 31, 12, 5));
    });

    test('skips lines that do not parse instead of throwing', () {
      final procs = parseProcs(
        '\n'
        'pid parent created name\n'
        '4 0  System\n'
        '0 0\n'
        '42 7 2026-10-31T12:05:00Z flutter_tester.exe\n',
      );
      expect(procs.map((p) => p.pid), [42]);
    });
  });

  test('descendants lists the whole tree under a pid, deepest first', () {
    // 10 -> 11 -> 13, 10 -> 12; 20 is unrelated; 1 is init.
    final tree = {10: 1, 11: 10, 12: 10, 13: 11, 20: 1};
    final out = descendants(10, tree);
    expect(out.toSet(), {11, 12, 13});
    expect(out.indexOf(13), lessThan(out.indexOf(11)));
    expect(descendants(20, tree), isEmpty);
  });

  test('descendants survives a parent cycle', () {
    expect(descendants(1, {2: 3, 3: 2, 4: 1}), [4]);
  });

  test('parsePpids reads ps pid/ppid columns and skips junk', () {
    expect(parsePpids('  10     1\n  11    10\nPID PPID\n\n'), {10: 1, 11: 10});
  });
}
