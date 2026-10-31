// Stand-in `dart.exe` that dart_mutant spawns; adapter.dart compiles it and
// puts it first on PATH.
//
// dart_mutant 0.5.1 ignores --test-command and always runs `dart test`, which
// cannot run a flutter_test suite: `dart test ...` becomes `flutter test` on
// DART_MUTANT_TESTS (`;`-separated), anything else goes to the real SDK.
//
// With MUTATION_EVENTS_FILE set it also emits live protocol events. dart_mutant
// mutates files in place and runs the tests once for the baseline and once per
// mutant, so the first call snapshots every Dart file under MUTATION_LIB and
// each later call diffs against that snapshot to find the applied mutant.
import 'dart:convert';
import 'dart:io';

import '../lib/src/diff.dart';
import '../lib/src/orphans.dart';

Future<void> main(List<String> args) async {
  if (args.isEmpty || args.first != 'test') {
    final process = await Process.start(
      _realDart(),
      args,
      mode: ProcessStartMode.inheritStdio,
    );
    exit(await process.exitCode);
  }
  final env = Platform.environment;
  final eventsPath = env['MUTATION_EVENTS_FILE'];
  final root = _packageRoot();
  final lib = env['MUTATION_LIB'] ?? 'lib';
  Edit? edit;
  String? before, mutated;
  if (eventsPath != null) {
    final baselineFile = File('$eventsPath.baseline.json');
    if (!baselineFile.existsSync()) {
      baselineFile.writeAsStringSync(jsonEncode(_snapshot(root, lib)));
    } else {
      final baseline = (jsonDecode(baselineFile.readAsStringSync()) as Map)
          .cast<String, String>();
      final now = _snapshot(root, lib);
      final changed = [
        for (final e in now.entries)
          if (baseline[e.key] != e.value) e.key,
      ];
      // Anything but one changed file cannot be tied to a mutant; the report
      // still carries it, with no live event.
      if (changed.length == 1) {
        final file = changed.single;
        before = baseline[file]!;
        mutated = now[file]!;
        edit = minimalEdit(file, before, mutated);
        _emit(eventsPath, {'type': 'mutantStarted', 'id': edit.id});
      }
      _killOrphans(baselineFile.lastModifiedSync().toUtc());
    }
  }
  final tests = (env['DART_MUTANT_TESTS'] ?? '')
      .split(';')
      .where((t) => t.isNotEmpty);
  final process = await Process.start(
    'flutter',
    ['test', '-r', 'failures-only', ...args.skip(1), ...tests],
    workingDirectory: root,
    runInShell: true,
  );
  // dart_mutant counts a mutant that does not compile as Killed; the test
  // output is the only place that tells them apart.
  final output = StringBuffer();
  final done = [
    process.stdout.transform(utf8.decoder).forEach((s) {
      output.write(s);
      stdout.write(s);
    }),
    process.stderr.transform(utf8.decoder).forEach((s) {
      output.write(s);
      stderr.write(s);
    }),
  ];
  final code = await process.exitCode;
  await Future.wait(done);
  if (eventsPath != null && edit != null) {
    // dart_mutant restores the file and moves on after its timeout without
    // waiting for the tests; a result arriving after that is a Timeout.
    final stillApplied =
        File('$root/${edit.file}').readAsStringSync() == mutated;
    final status = !stillApplied
        ? 'Timeout'
        : code != 0 && _compileError.hasMatch(output.toString())
        ? 'CompileError'
        : code == 0
        ? 'Survived'
        : 'Killed';
    _emit(eventsPath, {
      'type': 'mutantTested',
      'file': edit.file,
      'mutant': edit.mutant(before!, status),
    });
  }
  exit(code);
}

final _compileError = RegExp(
  r'Compilation failed|Error: Compilation|: Error: ',
);

void _emit(String path, Map<String, Object?> event) => File(
  path,
).writeAsStringSync('${jsonEncode(event)}\n', mode: FileMode.append);

/// Kills flutter_tester processes orphaned by an earlier mutant's timeout.
/// Windows only: the orphans and the DLL locks they hold were seen there.
void _killOrphans(DateTime baseline) {
  if (!Platform.isWindows) return;
  final r = Process.runSync('powershell.exe', [
    '-NoProfile',
    '-Command',
    'Get-CimInstance Win32_Process | ForEach-Object { '
        '"{0} {1} {2} {3}" -f \$_.ProcessId, \$_.ParentProcessId, '
        '\$_.CreationDate.ToUniversalTime().ToString("o"), \$_.Name }',
  ]);
  final all = [
    for (final line in LineSplitter.split(r.stdout as String))
      if (line.trim().split(' ') case [
        final pid,
        final parent,
        final created,
        ...final name,
      ])
        Proc(
          int.parse(pid),
          int.parse(parent),
          name.join(' '),
          DateTime.parse(created),
        ),
  ];
  for (final pid in orphans(all, baseline)) {
    Process.killPid(pid, ProcessSignal.sigkill);
    stderr.writeln('shim: killed orphaned flutter_tester $pid');
  }
}

/// Every Dart file under [lib] of [root], keyed by its root-relative `/` path.
Map<String, String> _snapshot(String root, String lib) => {
  for (final f in Directory(
    '$root/$lib',
  ).listSync(recursive: true).whereType<File>())
    if (f.path.endsWith('.dart'))
      f.path.substring(root.length + 1).replaceAll(r'\', '/'): f
          .readAsStringSync(),
};

/// The nearest directory holding pubspec.yaml: dart_mutant runs tests from
/// its --path, a folder under lib.
String _packageRoot() {
  var dir = Directory.current;
  while (!File('${dir.path}/pubspec.yaml').existsSync()) {
    if (dir.parent.path == dir.path) return Directory.current.path;
    dir = dir.parent;
  }
  return dir.path;
}

/// The SDK's own dart executable, next to the first `flutter` on PATH.
String _realDart() {
  final windows = Platform.isWindows;
  for (final dir in (Platform.environment['PATH'] ?? '').split(
    windows ? ';' : ':',
  )) {
    if (File('$dir/${windows ? 'flutter.bat' : 'flutter'}').existsSync()) {
      return '$dir/cache/dart-sdk/bin/dart${windows ? '.exe' : ''}';
    }
  }
  stderr.writeln('shim: flutter not found on PATH');
  exit(127);
}
