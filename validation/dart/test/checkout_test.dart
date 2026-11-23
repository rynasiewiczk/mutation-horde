import 'package:flutter_test/flutter_test.dart';
import 'package:shop/audit.dart' as audit;
import 'package:shop/checkout.dart';

void main() {
  test('run returns amount plus one and audits', () {
    audit.entries.clear();
    expect(run(9), 10);
    expect(audit.entries, ['checkout']);
  });
}
