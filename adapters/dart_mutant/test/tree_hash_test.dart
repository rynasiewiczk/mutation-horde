import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/tree_hash.dart';

void main() {
  late Directory tmp;

  setUp(() => tmp = Directory.systemTemp.createTempSync('tree_hash_'));
  tearDown(() => tmp.deleteSync(recursive: true));

  Directory tree(String name, Map<String, String> files) {
    final root = Directory('${tmp.path}/$name')..createSync();
    files.forEach((path, body) {
      File('${root.path}/$path')
        ..createSync(recursive: true)
        ..writeAsStringSync(body);
    });
    return root;
  }

  const base = {
    'lib/a.dart': 'int a = 1;',
    'lib/src/b.dart': 'int b = 2;',
    'test/a_test.dart': 'void main() {}',
  };

  test('identical trees hash equal', () {
    expect(treeHash([tree('x', base).path]), treeHash([tree('y', base).path]));
  });

  test('one changed byte changes the hash', () {
    final changed = {...base, 'lib/a.dart': 'int a = 2;'};
    expect(
      treeHash([tree('x', base).path]),
      isNot(treeHash([tree('y', changed).path])),
    );
  });

  test('one added file changes the hash', () {
    final added = {...base, 'test/b_test.dart': ''};
    expect(
      treeHash([tree('x', base).path]),
      isNot(treeHash([tree('y', added).path])),
    );
  });

  test('one deleted file changes the hash', () {
    final deleted = Map.of(base)..remove('lib/src/b.dart');
    expect(
      treeHash([tree('x', base).path]),
      isNot(treeHash([tree('y', deleted).path])),
    );
  });

  test('files outside lib and test are ignored', () {
    final extra = {...base, 'README.md': 'x', 'pubspec.yaml': 'name: x'};
    expect(treeHash([tree('x', base).path]), treeHash([tree('y', extra).path]));
  });

  test('.dart_tool and build directories are ignored', () {
    final noisy = {
      ...base,
      'lib/.dart_tool/x.dart': 'junk',
      'test/build/y.dart': 'junk',
      'lib/src/build/z.dart': 'junk',
    };
    expect(treeHash([tree('x', base).path]), treeHash([tree('y', noisy).path]));
  });

  test('path separators are normalised', () {
    final a = tree('x', base);
    final withBackslashes = a.path.replaceAll('/', r'\');
    final withSlashes = a.path.replaceAll(r'\', '/');
    expect(treeHash([withBackslashes]), treeHash([withSlashes]));
  });

  test('sibling packages contribute to the hash', () {
    final app = tree('app', base);
    final sib1 = tree('sib1', {'lib/p.dart': 'int p = 1;'});
    final sib2 = tree('sib2', {'lib/p.dart': 'int p = 2;'});
    expect(
      treeHash([app.path, sib1.path]),
      isNot(treeHash([app.path, sib2.path])),
    );
  });

  test('moving a file between packages changes the hash', () {
    final app1 = tree('app1', {'lib/a.dart': 'x'});
    final sib1 = tree('sib1', {});
    final app2 = tree('app2', {});
    final sib2 = tree('sib2', {'lib/a.dart': 'x'});
    expect(
      treeHash([app1.path, sib1.path]),
      isNot(treeHash([app2.path, sib2.path])),
    );
  });

  test('dirs selects which subtrees are hashed', () {
    final a = tree('dirs_a', {...base, 'bin/x.dart': 'one'}).path;
    final b = tree('dirs_b', {...base, 'bin/x.dart': 'two'}).path;
    expect(treeHash([a]), treeHash([b]));
    expect(
      treeHash([a], dirs: ['bin', 'lib']),
      isNot(treeHash([b], dirs: ['bin', 'lib'])),
    );
  });

  group('hex64', () {
    test('a value with the top bit set renders as 16 unsigned hex digits', () {
      expect(hex64(-1), 'ffffffffffffffff');
      expect(hex64(0x8000000000000000), '8000000000000000');
      expect(hex64(0xcbf29ce484222325), 'cbf29ce484222325');
    });

    test(
      'a non-negative value renders as before, so stored manifests still compare equal',
      () {
        for (final v in [0, 1, 0x100000001b3, 0x7fffffffffffffff]) {
          expect(hex64(v), v.toRadixString(16).padLeft(16, '0'));
        }
      },
    );

    test('every manifest value and the tree hash are 16 hex digits', () {
      final root = tree('x', base);
      final values = [
        ...treeManifest([root.path]).values,
        treeHash([root.path]),
      ];
      for (final v in values) {
        expect(v, matches(RegExp(r'^[0-9a-f]{16}$')));
      }
    });
  });
}
