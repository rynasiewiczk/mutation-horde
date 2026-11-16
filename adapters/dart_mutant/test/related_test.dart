import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/related.dart';

void main() {
  late Directory app;

  void write(String path, String body) {
    final f = File('${app.path}/$path')..createSync(recursive: true);
    f.writeAsStringSync(body);
  }

  Map<String, List<String>> run() => {
    for (final t in listTargets(app.path, package: 'pkg'))
      t['target']! as String: (t['tests']! as List).cast<String>(),
  };

  setUp(() {
    app = Directory.systemTemp.createTempSync('related_test');
    write('lib/a.dart', '');
    write('lib/b.dart', "import 'a.dart';");
    write('lib/sub/c.dart', '');
    write('lib/lonely.dart', '');
    write('test/one_test.dart', "import 'package:pkg/a.dart';");
    write('test/two_test.dart', "import '../lib/a.dart';");
    write('test/three_test.dart', "import 'package:pkg/b.dart';");
    write('test/sub_test.dart', "import 'package:pkg/sub/c.dart';");
  });
  tearDown(() => app.deleteSync(recursive: true));

  test('a file imported by two tests lists both', () {
    expect(
      run()['lib/a.dart'],
      containsAll(['test/one_test.dart', 'test/two_test.dart']),
    );
  });

  test('a package import of another package name is not traced', () {
    write('test/other_test.dart', "import 'package:other/a.dart';");
    expect(run()['lib/a.dart'], isNot(contains('test/other_test.dart')));
  });

  test('a transitive importer test is listed', () {
    expect(run()['lib/a.dart'], contains('test/three_test.dart'));
    expect(run()['lib/b.dart'], ['test/three_test.dart']);
  });

  test('no importing test gives an empty list', () {
    expect(run()['lib/lonely.dart'], isEmpty);
  });

  test('a folder is the union over its files', () {
    expect(run()['lib/sub'], ['test/sub_test.dart']);
    expect(run()['lib'], hasLength(4));
  });

  test('output is a JSON array of target and tests objects', () {
    final json =
        jsonDecode(jsonEncode(listTargets(app.path, package: 'pkg')))
            as List<Object?>;
    for (final e in json) {
      expect((e! as Map<String, Object?>).keys.toSet(), {'target', 'tests'});
    }
  });
}
