import 'package:flutter_test/flutter_test.dart';
import 'package:shop/pricing.dart';

void main() {
  test('total sums items', () {
    expect(total([]), 0);
    expect(total([5]), 5);
    expect(total([1, 2, 3]), 6);
    expect(total([-4, 4]), 0);
  });
}
