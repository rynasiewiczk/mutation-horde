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
}
