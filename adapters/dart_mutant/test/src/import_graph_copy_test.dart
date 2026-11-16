import 'dart:io';

import 'package:test/test.dart';

String _norm(String path) =>
    File(path).readAsStringSync().replaceAll('\r\n', '\n');

void main() {
  // The adapter is its own package and cannot import tool/mutation/ (the
  // analyzer rejects a relative import out of the package), so lib/src keeps
  // a verbatim copy of the shared import tracer. Edit the original, then copy.
  test(
    'lib/src/import_graph.dart is a verbatim copy of tool/mutation/import_graph.dart',
    () {
      expect(
        _norm('lib/src/import_graph.dart'),
        _norm('../../import_graph.dart'),
      );
    },
  );
}
