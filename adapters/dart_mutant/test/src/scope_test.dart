import 'package:test/test.dart';

import '../../lib/src/diff.dart';
import '../../lib/src/scope.dart';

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

  test('matchesGlob: ** spans folders, * stays in one', () {
    expect(matchesGlob('**/*.g.dart', 'lib/a/m.g.dart'), isTrue);
    expect(matchesGlob('**/*.g.dart', 'm.g.dart'), isTrue);
    expect(matchesGlob('**/generated/**', 'lib/generated/x.dart'), isTrue);
    expect(matchesGlob('lib/*.dart', 'lib/a/x.dart'), isFalse);
    expect(matchesGlob('**/*.g.dart', 'lib/a/x.dart'), isFalse);
  });

  test('targetFiles keeps scoped files and drops excluded globs', () {
    final s = scopeOf(
      ['lib/a'],
      lib: 'lib',
      nested: true,
      dartFilesUnder: (d) => [..._under(d), 'lib/a/m.g.dart'],
    );
    expect(
      targetFiles(s, const [
        '**/*.g.dart',
      ], (d) => [..._under(d), 'lib/a/m.g.dart']),
      ['lib/a/sub/z.dart', 'lib/a/x.dart', 'lib/a/y.dart'],
    );
  });

  group('ChangedLines', () {
    const src = 'a;\nb;\nc;\nd;\ne;\n';
    final changed = ChangedLines.parse(
      '{"lib/a.dart": [[2, 3]], "lib/empty.dart": []}',
    );

    Edit edit(String from, String to) {
      final at = src.indexOf(from);
      return minimalEdit(
        'lib/a.dart',
        src,
        src.substring(0, at) + to + src.substring(at + from.length),
      );
    }

    test('a mutant inside a hunk is kept', () {
      expect(outsideChangedLines(edit('b', 'x'), src, changed), isFalse);
    });

    test('a mutant outside every hunk is dropped', () {
      expect(outsideChangedLines(edit('d', 'x'), src, changed), isTrue);
      expect(outsideChangedLines(edit('a', 'x'), src, changed), isTrue);
    });

    test('a multi-line mutant overlapping a hunk is kept', () {
      expect(outsideChangedLines(edit('a;\nb', 'x'), src, changed), isFalse);
      expect(outsideChangedLines(edit('c;\nd', 'x'), src, changed), isFalse);
    });

    test('a file absent from the map or with no ranges is all outside', () {
      final other = minimalEdit('lib/z.dart', src, 'b;\n');
      expect(outsideChangedLines(other, src, changed), isTrue);
      final e = minimalEdit('lib/empty.dart', src, 'x');
      expect(outsideChangedLines(e, src, changed), isTrue);
    });

    test('no changed-lines file means no filtering', () {
      expect(ChangedLines.fromEnv({}, read: (_) => 'unused'), isNull);
      expect(outsideChangedLines(edit('d', 'x'), src, null), isFalse);
    });

    test('the env var names a file that is read and parsed', () {
      final c = ChangedLines.fromEnv(
        {changedLinesEnv: '/abs/lines.json'},
        read: (p) => p == '/abs/lines.json' ? '{"lib/a.dart": [[1,1]]}' : null,
      );
      expect(c!.overlaps('lib/a.dart', 1, 1), isTrue);
      expect(c.overlaps('lib/a.dart', 2, 4), isFalse);
    });

    test('an unreadable file fails loudly rather than testing everything', () {
      expect(
        () => ChangedLines.fromEnv({
          changedLinesEnv: '/missing',
        }, read: (_) => null),
        throwsFormatException,
      );
    });
  });
}
