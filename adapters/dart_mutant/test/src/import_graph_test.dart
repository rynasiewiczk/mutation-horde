import 'dart:io';

import 'package:test/test.dart';

import '../../lib/src/import_graph.dart';

void main() {
  late Directory root;
  setUp(() => root = Directory.systemTemp.createTempSync('import_graph'));
  tearDown(() => root.deleteSync(recursive: true));

  void write(String path, String body) => File('${root.path}/$path')
    ..createSync(recursive: true)
    ..writeAsStringSync(body);

  group('reverseImportGraph', () {
    test('records package, relative, export and part edges', () {
      write('lib/a.dart', "import 'package:pkg/b.dart';\n");
      write('lib/b.dart', "export 'sub/c.dart';\n");
      write('lib/sub/c.dart', "part '../d.dart';\n");
      write('lib/d.dart', '');
      write('test/a_test.dart', "import '../lib/a.dart';\n");
      final g = reverseImportGraph(root.path, package: 'pkg');
      expect(g['lib/b.dart'], {'lib/a.dart'});
      expect(g['lib/sub/c.dart'], {'lib/b.dart'});
      expect(g['lib/d.dart'], {'lib/sub/c.dart'});
      expect(g['lib/a.dart'], {'test/a_test.dart'});
    });

    test('ignores dart: and other-package imports', () {
      write(
        'lib/a.dart',
        "import 'dart:io';\nimport 'package:other/x.dart';\n",
      );
      expect(reverseImportGraph(root.path, package: 'pkg'), isEmpty);
    });

    test('handles double quotes and indentation', () {
      write('lib/a.dart', '  import "b.dart";\n');
      write('lib/b.dart', '');
      expect(reverseImportGraph(root.path, package: 'pkg')['lib/b.dart'], {
        'lib/a.dart',
      });
    });

    test('a root without lib or test gives an empty graph', () {
      expect(reverseImportGraph(root.path, package: 'pkg'), isEmpty);
    });
  });

  group('forwardImportGraph', () {
    test('maps each file to the in-package files it imports', () {
      write('lib/a.dart', "import 'package:pkg/b.dart';\nimport 'dart:io';\n");
      write('lib/b.dart', "export 'sub/c.dart';\n");
      write('lib/sub/c.dart', '');
      write('test/a_test.dart', "import '../lib/a.dart';\n");
      expect(forwardImportGraph(root.path, package: 'pkg'), {
        'lib/a.dart': {'lib/b.dart'},
        'lib/b.dart': {'lib/sub/c.dart'},
        'lib/sub/c.dart': <String>{},
        'test/a_test.dart': {'lib/a.dart'},
      });
    });

    test('drops an edge to a file that does not exist', () {
      write('lib/a.dart', "import 'gone.g.dart';\n");
      expect(forwardImportGraph(root.path, package: 'pkg'), {
        'lib/a.dart': <String>{},
      });
    });
  });

  group('dependentsOf', () {
    final graph = {
      'lib/b.dart': {'lib/a.dart'},
      'lib/a.dart': {'test/a_test.dart'},
    };

    test('includes the files themselves and transitive importers', () {
      expect(dependentsOf(graph, {'lib/b.dart'}), {
        'lib/b.dart',
        'lib/a.dart',
        'test/a_test.dart',
      });
    });

    test('terminates on an import cycle', () {
      final cyc = {
        'lib/a.dart': {'lib/b.dart'},
        'lib/b.dart': {'lib/a.dart'},
      };
      expect(dependentsOf(cyc, {'lib/a.dart'}), {'lib/a.dart', 'lib/b.dart'});
    });

    test('a file nobody imports yields just itself', () {
      expect(dependentsOf(graph, {'lib/x.dart'}), {'lib/x.dart'});
    });
  });

  test('testsAmong keeps only sorted test/**_test.dart files', () {
    expect(
      testsAmong([
        'test/z_test.dart',
        'lib/a_test.dart',
        'test/helper.dart',
        'test/sub/a_test.dart',
      ]),
      ['test/sub/a_test.dart', 'test/z_test.dart'],
    );
  });
}
