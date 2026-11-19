import 'dart:io';

import 'package:test/test.dart';

import '../../lib/src/path_dependencies.dart';

void main() {
  late Directory tmp;
  late String app;
  setUp(() {
    tmp = Directory.systemTemp.createTempSync('path_deps');
    app = '${tmp.path}/app';
  });
  tearDown(() => tmp.deleteSync(recursive: true));

  void write(String path, String body) => File('${tmp.path}/$path')
    ..createSync(recursive: true)
    ..writeAsStringSync(body);

  test('reads block and inline path dependencies, skips hosted ones', () {
    write('app/pubspec.yaml', '''
name: app
dependencies:
  flutter:
    sdk: flutter
  hosted: ^1.0.0
  dep:
    path: ../dep
  inline: {path: ../inline}
dev_dependencies:
  dev_dep:
    path: "../dev"
''');
    expect(declaredPathDependencies(app), {
      'dep': '../dep',
      'inline': '../inline',
      'dev_dep': '../dev',
    });
  });

  group('pubspec parsing', () {
    test('four-space block indent and quoted paths', () {
      write('app/pubspec.yaml', '''
name: app
dependencies:
    wide:
        path: ../wide
    quoted:
        path: '../quoted'
''');
      expect(declaredPathDependencies(app), {
        'wide': '../wide',
        'quoted': '../quoted',
      });
    });

    test('dependency_overrides path wins over a dependencies entry', () {
      write('app/pubspec.yaml', '''
name: app
dependencies:
  dep:
    path: ../old
  other: ^1.0.0
dependency_overrides:
  dep:
    path: ../new
  other:
    path: ../other
''');
      expect(declaredPathDependencies(app), {
        'dep': '../new',
        'other': '../other',
      });
    });

    test('git and sdk dependencies are ignored', () {
      write('app/pubspec.yaml', '''
name: app
dependencies:
  g:
    git:
      url: https://example.invalid/g.git
      path: sub/dir
  s:
    sdk: flutter
''');
      expect(declaredPathDependencies(app), isEmpty);
    });

    test('malformed pubspec yields nothing and warns on stderr', () {
      write('app/pubspec.yaml', 'name: app\ndependencies: [unclosed\n  x: {');
      final warnings = <String>[];
      final result = declaredPathDependencies(app, warn: warnings.add);
      expect(result, isEmpty);
      expect(warnings, hasLength(1));
      expect(warnings.single, contains('pubspec.yaml'));
    });

    test('missing pubspec yields empty', () {
      expect(declaredPathDependencies(app), isEmpty);
    });
  });

  test('importing files get edges into the dependency lib files', () {
    write(
      'app/pubspec.yaml',
      'name: app\ndependencies:\n  dep:\n    path: ../dep\n',
    );
    write('app/lib/a.dart', "import 'package:dep/x.dart';\n");
    write('dep/pubspec.yaml', 'name: dep\n');
    write('dep/lib/x.dart', "import 'y.dart';\n");
    write('dep/lib/y.dart', '');
    write('dep/test/t_test.dart', '');
    final g = forwardGraphWithPathDependencies(app, package: 'app');
    expect(g['lib/a.dart'], {'../dep/lib/x.dart'});
    expect(g['../dep/lib/x.dart'], {'../dep/lib/y.dart'});
    expect(g['../dep/lib/y.dart'], <String>{});
    expect(g.containsKey('../dep/test/t_test.dart'), isFalse);
  });

  test('transitive path dependencies are followed', () {
    write(
      'app/pubspec.yaml',
      'name: app\ndependencies:\n  dep:\n    path: ../dep\n',
    );
    write('app/lib/a.dart', "import 'package:dep/x.dart';\n");
    write(
      'dep/pubspec.yaml',
      'name: dep\ndependencies:\n  deeper:\n    path: ../deeper\n',
    );
    write('dep/lib/x.dart', "import 'package:deeper/z.dart';\n");
    write('deeper/lib/z.dart', '');
    final g = forwardGraphWithPathDependencies(app, package: 'app');
    expect(g['../dep/lib/x.dart'], {'../deeper/lib/z.dart'});
    expect(g['../deeper/lib/z.dart'], <String>{});
  });

  test('a hosted dependency import emits no edge', () {
    write('app/pubspec.yaml', 'name: app\ndependencies:\n  hosted: ^1.0.0\n');
    write('app/lib/a.dart', "import 'package:hosted/h.dart';\n");
    expect(forwardGraphWithPathDependencies(app, package: 'app'), {
      'lib/a.dart': <String>{},
    });
  });

  test(
    'a missing path dependency directory emits no edge and does not crash',
    () {
      write(
        'app/pubspec.yaml',
        'name: app\ndependencies:\n  gone:\n    path: ../gone\n',
      );
      write('app/lib/a.dart', "import 'package:gone/g.dart';\n");
      expect(forwardGraphWithPathDependencies(app, package: 'app'), {
        'lib/a.dart': <String>{},
      });
    },
  );

  test('overrides declared by a depended-on package are ignored', () {
    write(
      'app/pubspec.yaml',
      'name: app\ndependencies:\n  dep:\n    path: ../dep\n',
    );
    write('app/lib/a.dart', "import 'package:dep/x.dart';\n");
    write(
      'dep/pubspec.yaml',
      'name: dep\ndependencies:\n  deeper:\n    path: ../deeper\n'
          'dependency_overrides:\n  deeper:\n    path: ../other\n',
    );
    write('dep/lib/x.dart', "import 'package:deeper/z.dart';\n");
    write('deeper/lib/z.dart', '');
    write('other/lib/z.dart', '');
    expect(declaredPathDependencies('${tmp.path}/dep', overrides: false), {
      'deeper': '../deeper',
    });
    final g = forwardGraphWithPathDependencies(app, package: 'app');
    expect(g['../dep/lib/x.dart'], {'../deeper/lib/z.dart'});
    expect(g.containsKey('../other/lib/z.dart'), isFalse);
  });

  test('the root override applies to a dependency of a dependency', () {
    write(
      'app/pubspec.yaml',
      'name: app\ndependencies:\n  dep:\n    path: ../dep\n'
          'dependency_overrides:\n  deeper:\n    path: ../other\n',
    );
    write('app/lib/a.dart', "import 'package:dep/x.dart';\n");
    write(
      'dep/pubspec.yaml',
      'name: dep\ndependencies:\n  deeper:\n    path: ../deeper\n',
    );
    write('dep/lib/x.dart', "import 'package:deeper/z.dart';\n");
    write('deeper/lib/z.dart', '');
    write('other/lib/z.dart', '');
    final g = forwardGraphWithPathDependencies(app, package: 'app');
    expect(g['../dep/lib/x.dart'], {'../other/lib/z.dart'});
    expect(g.containsKey('../deeper/lib/z.dart'), isFalse);
  });
}
