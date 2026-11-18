import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  test('asset', () async {
    await rootBundle.load('assets/definitely_missing.bin');
  });
}
