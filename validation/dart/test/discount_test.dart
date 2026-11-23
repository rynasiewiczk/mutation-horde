import 'package:flutter_test/flutter_test.dart';
import 'package:shop/discount.dart';

void main() {
  test('rate is 10 well above 100 and 0 well below', () {
    expect(rate(500), 10);
    expect(rate(10), 0);
  });
}
