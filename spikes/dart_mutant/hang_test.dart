// Spike: a test that never finishes, added to one mutant's run through
// SPIKE_HANG_MUTANT to force dart_mutant's per-mutant timeout.
import 'dart:async';

import 'package:flutter_test/flutter_test.dart';

void main() {
  test('hangs', () => Completer<void>().future, timeout: Timeout.none);
}
