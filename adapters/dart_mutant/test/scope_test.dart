import 'package:test/test.dart';

import '../lib/src/scope.dart';

const _files = [
  'lib/a/x.dart',
  'lib/a/y.dart',
  'lib/a/sub/z.dart',
  'lib/b/w.dart',
];

List<String> _under(String dir) => [
  for (final f in _files)
    if (f.startsWith('$dir/')) f,
];

void main() {
  test('a file runs on its folder with siblings and subfolders excluded', () {
    final s = scopeOf(
      ['lib/a/x.dart'],
      lib: 'lib',
      nested: true,
      dartFilesUnder: _under,
    );
    expect(s.path, 'lib/a');
    expect(s.excludes, unorderedEquals(['lib/a/y.dart', 'lib/a/sub/z.dart']));
    expect(s.label, 'file');
  });

  test('a folder runs nested by default and own files only on request', () {
    expect(
      scopeOf(
        ['lib/a'],
        lib: 'lib',
        nested: true,
        dartFilesUnder: _under,
      ).excludes,
      isEmpty,
    );
    final own = scopeOf(
      ['lib/a'],
      lib: 'lib',
      nested: false,
      dartFilesUnder: _under,
    );
    expect(own.excludes, ['lib/a/sub/z.dart']);
    expect(own.label, 'own files only');
  });

  test(
    'files in two folders run on their common folder, the rest excluded',
    () {
      final s = scopeOf(
        ['lib/a/x.dart', 'lib/b/w.dart'],
        lib: 'lib',
        nested: true,
        dartFilesUnder: _under,
      );
      expect(s.path, 'lib');
      expect(s.excludes, unorderedEquals(['lib/a/y.dart', 'lib/a/sub/z.dart']));
    },
  );

  test('a target outside the lib dir is rejected', () {
    expect(
      () => scopeOf(
        ['test/a_test.dart'],
        lib: 'lib',
        nested: true,
        dartFilesUnder: _under,
      ),
      throwsFormatException,
    );
  });
}
