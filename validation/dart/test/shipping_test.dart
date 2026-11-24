import 'package:flutter_test/flutter_test.dart';
import 'package:shop/limits.dart';
import 'package:shop/shipping.dart';

void main() {
  test('fee is free at the threshold, 49 below', () {
    expect(fee(threshold), 0);
    expect(fee(threshold - 1), 49);
    expect(fee(threshold + 1), 0);
  });
}

//comment to edit 2
