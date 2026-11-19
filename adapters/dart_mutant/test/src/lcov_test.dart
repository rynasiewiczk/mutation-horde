import 'package:test/test.dart';

import '../../lib/src/lcov.dart';

String rec(String sf, List<String> da) =>
    'SF:$sf\n${da.map((d) => 'DA:$d').join('\n')}\nend_of_record\n';

void main() {
  const ws = 'C:/work/app';

  test('hits above zero are kept and zero hits are recorded as unhit', () {
    final c = parseLcov(rec('lib/a.dart', ['1,3', '2,0']), workspace: ws);
    expect(c.hit['lib/a.dart'], {1});
    expect(c.unhit['lib/a.dart'], {2});
    expect(c.isUnhit('lib/a.dart', 2), isTrue);
    expect(c.isUnhit('lib/a.dart', 1), isFalse);
  });

  test('a line absent from DA is unknown, not unhit', () {
    final c = parseLcov(rec('lib/a.dart', ['1,1', '3,0']), workspace: ws);
    expect(c.isUnhit('lib/a.dart', 2), isFalse);
  });

  test('a file absent from the report is unknown', () {
    final c = parseLcov(rec('lib/a.dart', ['1,0']), workspace: ws);
    expect(c.isUnhit('lib/b.dart', 1), isFalse);
    expect(c.rangeUnreached('lib/b.dart', 1, 3), isFalse);
  });

  test('multiple SF records are all read', () {
    final c = parseLcov(
      rec('lib/a.dart', ['1,1']) + rec('lib/b.dart', ['5,0']),
      workspace: ws,
    );
    expect(c.hit.keys, ['lib/a.dart']);
    expect(c.unhit.keys, ['lib/b.dart']);
  });

  test('Windows and POSIX paths become workspace-relative', () {
    final c = parseLcov(
      rec(r'lib\tours\a.dart', ['1,1']) +
          rec(r'C:\work\app\lib\b.dart', ['1,1']) +
          rec('c:/work/app/lib/c.dart', ['1,1']),
      workspace: r'C:\work\app',
    );
    expect(c.hit.keys, ['lib/tours/a.dart', 'lib/b.dart', 'lib/c.dart']);
    final p = parseLcov(
      rec('/home/u/app/lib/a.dart', ['1,1']),
      workspace: '/home/u/app',
    );
    expect(p.hit.keys, ['lib/a.dart']);
  });

  test('drive-letter case is normalised', () {
    final c = parseLcov(
      rec('D:/Work/app/lib/a.dart', ['1,1']),
      workspace: 'd:/Work/app',
    );
    expect(c.hit.keys, ['lib/a.dart']);
  });

  test('package: and outside-workspace paths are ignored', () {
    final c = parseLcov(
      rec('package:foo/foo.dart', ['1,1']) +
          rec('/elsewhere/x.dart', ['1,1']) +
          rec('C:/other/x.dart', ['1,1']),
      workspace: ws,
    );
    expect(c.hit, isEmpty);
    expect(c.unhit, isEmpty);
    expect(c.failed, isFalse);
  });

  test('empty content yields an empty map that is not failed', () {
    final c = parseLcov('', workspace: ws);
    expect(c.hit, isEmpty);
    expect(c.failed, isFalse);
  });

  test('a truncated record marks the report failed', () {
    final c = parseLcov('SF:lib/a.dart\nDA:1,0\n', workspace: ws);
    expect(c.failed, isTrue);
    expect(c.isUnhit('lib/a.dart', 1), isFalse);
  });

  test('malformed lines are skipped without throwing', () {
    final c = parseLcov(
      'SF:lib/a.dart\nDA:x,1\nDA:3\nDA:4,y\nGARBAGE\nDA:5,0\nend_of_record\n',
      workspace: ws,
    );
    expect(c.unhit['lib/a.dart'], {5});
    expect(c.hit, isEmpty);
  });

  test('CRLF line endings are accepted', () {
    final c = parseLcov(
      'SF:lib/a.dart\r\nDA:1,0\r\nend_of_record\r\n',
      workspace: ws,
    );
    expect(c.unhit['lib/a.dart'], {1});
    expect(c.failed, isFalse);
  });

  test('a range is unreached only when no line in it is hit', () {
    final c = parseLcov(
      rec('lib/a.dart', ['1,0', '2,1', '4,0']),
      workspace: ws,
    );
    expect(c.rangeUnreached('lib/a.dart', 1, 1), isTrue);
    expect(c.rangeUnreached('lib/a.dart', 3, 4), isTrue);
    expect(c.rangeUnreached('lib/a.dart', 1, 2), isFalse);
    expect(c.rangeUnreached('lib/a.dart', 3, 3), isFalse);
  });

  group('unionLcov', () {
    test('a line hit in any report is hit in the union', () {
      final u = unionLcov([
        rec('lib/a.dart', ['1,0', '2,4']),
        rec('lib/a.dart', ['1,2', '2,0']),
      ]);
      final c = parseLcov(u, workspace: ws);
      expect(c.hit['lib/a.dart'], {1, 2});
      expect(c.unhit['lib/a.dart'], isNull);
    });

    test('a line unhit in every report stays unhit', () {
      final u = unionLcov([
        rec('lib/a.dart', ['1,0']),
        rec('lib/a.dart', ['1,0']),
      ]);
      final c = parseLcov(u, workspace: ws);
      expect(c.isUnhit('lib/a.dart', 1), isTrue);
    });

    test('files and lines present in only some reports are all kept', () {
      final u = unionLcov([
        rec('lib/a.dart', ['1,1']),
        rec('lib/b.dart', ['5,0']),
      ]);
      final c = parseLcov(u, workspace: ws);
      expect(c.hit['lib/a.dart'], {1});
      expect(c.unhit['lib/b.dart'], {5});
    });

    test('the union is a whole report', () {
      expect(
        parseLcov(
          unionLcov([
            rec('lib/a.dart', ['1,1']),
          ]),
          workspace: ws,
        ).failed,
        isFalse,
      );
      expect(unionLcov([]), isEmpty);
    });
  });
}
