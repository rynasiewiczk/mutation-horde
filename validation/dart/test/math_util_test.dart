import 'package:flutter_test/flutter_test.dart';
import 'package:shop/math_util.dart';

void main() {
  test('abs', () {
    expect(abs(-3), 3);
    expect(abs(3), 3);
    expect(abs(0), 0);
  });
}
