import 'package:flutter_test/flutter_test.dart';
import 'package:shop/nested/deep/tax.dart';

void main() {
  test('rate is 25 percent', () {
    expect(rate(200), 50);
    expect(rate(0), 0);
  });
}
