import 'package:flutter_test/flutter_test.dart';
import 'package:shop/loops.dart';

void main() {
  test('spin sums 0..n-1', () {
    expect(spin(5), 10);
    expect(spin(0), 0);
  });
}
