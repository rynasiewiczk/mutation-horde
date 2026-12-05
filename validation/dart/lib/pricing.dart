/// Fully killed: every mutant of [total] is detected by pricing_test.dart.
int total(List<int> items) {
  var sum = 0;
  for (final item in items) {
    sum = sum + item;
  }
  return sum;
}

/// Deliberately never called by any test (NoCoverage).
String legacyFormat(int amount) {
  return 'SEK ' + amount.toString(); // ignore: prefer_interpolation_to_compose_strings
}
