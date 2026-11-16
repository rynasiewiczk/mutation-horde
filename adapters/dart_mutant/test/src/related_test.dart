import 'dart:io';

import 'package:test/test.dart';

import '../../lib/src/related.dart';

void main() {
  group('relatedTestsFor', () {
    final graph = {
      'lib/x/a.dart': {'lib/y/b.dart', 'test/a_test.dart'},
      'lib/y/b.dart': {'test/b_test.dart'},
      'lib/xx/c.dart': {'test/c_test.dart'},
    };
    final libFiles = ['lib/x/a.dart', 'lib/xx/c.dart', 'lib/y/b.dart'];

    test('a file target yields tests reaching it transitively', () {
      expect(relatedTestsFor(graph, 'lib/x/a.dart', libFiles), [
        'test/a_test.dart',
        'test/b_test.dart',
      ]);
    });

    test('a folder target is the union beneath it, not a name prefix', () {
      expect(relatedTestsFor(graph, 'lib/x', libFiles), [
        'test/a_test.dart',
        'test/b_test.dart',
      ]);
      expect(relatedTestsFor(graph, 'lib/x/', libFiles), [
        'test/a_test.dart',
        'test/b_test.dart',
      ]);
    });

    test('an unknown target has no tests', () {
      expect(relatedTestsFor(graph, 'lib/none', libFiles), isEmpty);
    });
  });

  group('listTargets', () {
    late Directory app;
    setUp(() => app = Directory.systemTemp.createTempSync('related'));
    tearDown(() => app.deleteSync(recursive: true));

    test('lists folders then files with their related tests', () {
      void write(String p, String b) => File('${app.path}/$p')
        ..createSync(recursive: true)
        ..writeAsStringSync(b);
      write('lib/m/a.dart', '');
      write('test/a_test.dart', "import 'package:pkg/m/a.dart';\n");
      final out = {
        for (final t in listTargets(app.path, package: 'pkg'))
          t['target']! as String: t['tests'],
      };
      expect(out.keys.toList(), ['lib', 'lib/m', 'lib/m/a.dart']);
      expect(out['lib/m/a.dart'], ['test/a_test.dart']);
      expect(out['lib'], ['test/a_test.dart']);
    });

    test('an app without lib/ lists nothing', () {
      expect(listTargets(app.path, package: 'pkg'), isEmpty);
    });
  });
}
