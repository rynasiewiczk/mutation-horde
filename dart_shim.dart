// Stand-in `dart.exe` for dart_mutant on Windows (see README.md here).
//
// dart_mutant v0.5.1 ignores --test-command and always spawns `dart test`,
// which can't run this app's flutter_test suite. Put the compiled shim first on
// PATH: `dart test ...` becomes `flutter test`, everything else goes to the real
// Dart SDK. DART_MUTANT_TESTS (';'-separated test paths) narrows the run.
import 'dart:io';

Future<void> main(List<String> args) async {
  final isTest = args.isNotEmpty && args.first == 'test';
  final Process process;
  if (isTest) {
    // run.sh tails this file: line 1 is the baseline run, every later line one mutant.
    final progress = Platform.environment['DART_MUTANT_PROGRESS'];
    if (progress != null) {
      File(progress).writeAsStringSync('test\n', mode: FileMode.append);
    }
    final targets = (Platform.environment['DART_MUTANT_TESTS'] ?? '')
        .split(';')
        .where((t) => t.isNotEmpty);
    process = await Process.start(
      'flutter',
      ['test', '-r', 'failures-only', ...args.skip(1), ...targets],
      workingDirectory: _packageRoot(),
      mode: ProcessStartMode.inheritStdio,
      runInShell: true,
    );
  } else {
    process = await Process.start(
      _realDart(),
      args,
      mode: ProcessStartMode.inheritStdio,
    );
  }
  exit(await process.exitCode);
}

/// The nearest directory holding pubspec.yaml: dart_mutant runs tests from its
/// --path, which may be a subdirectory such as lib/navigation.
String _packageRoot() {
  var dir = Directory.current;
  while (!File('${dir.path}/pubspec.yaml').existsSync()) {
    if (dir.parent.path == dir.path) return Directory.current.path;
    dir = dir.parent;
  }
  return dir.path;
}

/// The SDK's own dart.exe, found next to the first `flutter` on PATH.
String _realDart() {
  final pathDirs = (Platform.environment['PATH'] ?? '').split(';');
  for (final dir in pathDirs) {
    if (File('$dir/flutter.bat').existsSync()) {
      return '$dir/cache/dart-sdk/bin/dart.exe';
    }
  }
  stderr.writeln('dart_shim: flutter.bat not found on PATH');
  exit(127);
}
