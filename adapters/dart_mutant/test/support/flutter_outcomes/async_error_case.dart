import 'dart:async';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('t', () async {
    Timer(Duration.zero, () => throw StateError('async'));
    await Future.delayed(const Duration(milliseconds: 50));
  });
}
