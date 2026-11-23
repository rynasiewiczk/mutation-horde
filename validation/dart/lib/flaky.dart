import 'dart:io';

/// Alternates true/false across runs through a counter file, deterministically.
bool tick(String counterPath) {
  final file = File(counterPath);
  final n = file.existsSync() ? int.parse(file.readAsStringSync()) : 0;
  file.writeAsStringSync('${n + 1}');
  return n.isEven;
}
