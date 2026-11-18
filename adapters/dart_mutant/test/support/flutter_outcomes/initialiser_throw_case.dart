import 'package:flutter_test/flutter_test.dart';

final int broken = _boom();
int _boom() => throw StateError('initialiser');
void main() {
  test('uses broken', () {
    expect(broken, 1);
  });
}
