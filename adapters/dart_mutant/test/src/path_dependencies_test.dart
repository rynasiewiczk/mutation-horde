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
}
