import 'package:test/test.dart';

import '../../lib/src/options.dart';

void main() {
  group('baselineRunsFrom', () {
    test('defaults to two when unset or blank', () {
      expect(baselineRunsFrom({}), defaultBaselineRuns);
      expect(baselineRunsFrom({baselineRunsEnv: '  '}), 2);
    });

    test('reads a whole number >= 1', () {
      expect(baselineRunsFrom({baselineRunsEnv: ' 1 '}), 1);
      expect(baselineRunsFrom({baselineRunsEnv: '5'}), 5);
    });

    test('rejects zero, negatives and non-numbers', () {
      for (final bad in ['0', '-1', 'two', '1.5']) {
        expect(
          () => baselineRunsFrom({baselineRunsEnv: bad}),
          throwsFormatException,
          reason: bad,
        );
      }
    });
  });
}
