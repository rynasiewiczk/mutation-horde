// Spike: tool/mutation/dart_shim.dart plus live mutant events.
//
// dart_mutant mutates files in place and spawns `dart test` once for the
// baseline and once per mutant. The first call snapshots every .dart file under
// the working directory; each later call diffs the tree against that snapshot
// to find the applied mutant, writes mutantStarted{id}, runs the tests and
// writes mutantTested{file, mutant}. Events go as NDJSON to
// MUTATION_EVENTS_FILE. The id is the diff's own (file, offsets, replacement):
// dart_mutant's ids are not unique and its token range is not always the
// minimal diff, so reconcile.dart rewrites the report to these ids.
//
// dart_mutant does not kill the test process on timeout; it restores the file
// and moves on while the tests keep running. When they finish against a file
// that no longer holds this mutant, the result is reported as Timeout.
import 'dart:convert';
import 'dart:io';

Future<void> main(List<String> args) async {
  if (args.isEmpty || args.first != 'test') {
    final process = await Process.start(
      _realDart(),
      args,
      mode: ProcessStartMode.inheritStdio,
    );
    exit(await process.exitCode);
  }
  final eventsPath = Platform.environment['MUTATION_EVENTS_FILE'];
  final root = _packageRoot();
  Map<String, Object?>? started;
  String? mutatedText;
  if (eventsPath != null) {
    final baselineFile = File('$eventsPath.baseline.json');
    if (!baselineFile.existsSync()) {
      baselineFile.writeAsStringSync(jsonEncode(_snapshot(root)));
      _emit(eventsPath, {'type': 'baselineStarted'});
    } else {
      final baseline = (jsonDecode(baselineFile.readAsStringSync()) as Map)
          .cast<String, String>();
      final now = _snapshot(root);
      started = _diff(baseline, now);
      mutatedText = now[started['file']];
      _emit(eventsPath, {'type': 'mutantStarted', 'id': started['id']});
    }
  }
  if (eventsPath != null) _killOrphans(eventsPath);
  final hang = int.tryParse(Platform.environment['SPIKE_HANG_MUTANT'] ?? '');
  final mutantNumber = eventsPath == null
      ? 0
      : File(
          eventsPath,
        ).readAsLinesSync().where((l) => l.contains('"mutantStarted"')).length;
  final targets = [
    ...(Platform.environment['DART_MUTANT_TESTS'] ?? '')
        .split(';')
        .where((t) => t.isNotEmpty),
    if (started != null && hang == mutantNumber)
      'tool/mutation/spikes/dart_mutant/hang_test.dart',
  ];
  final process = await Process.start(
    'flutter',
    [
      'test',
      '-r',
      'failures-only',
      ...args.skip(1),
      ...targets,
    ],
    workingDirectory: root,
    runInShell: true,
  );
  if (eventsPath != null) {
    File('$eventsPath.pids').writeAsStringSync(
      '$pid ${process.pid}\n',
      mode: FileMode.append,
    );
  }
  // Output is forwarded and scanned: dart_mutant counts a mutant that does not
  // compile as Killed, the test output is the only place that tells them apart.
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
  final compileError = code != 0 && _compileError.hasMatch(output.toString());
  if (eventsPath != null) {
    if (started == null) {
      _emit(eventsPath, {'type': 'baselineFinished', 'exitCode': code});
    } else {
      final file = started['file'] as String?;
      final stillApplied =
          file != null && File('$root/$file').readAsStringSync() == mutatedText;
      _emit(eventsPath, {
        'type': 'mutantTested',
        'file': file,
        'mutant': {
          'id': started['id'],
          'location': started['location'],
          'replacement': started['replacement'],
          'status': !stillApplied
              ? 'Timeout'
              : compileError
              ? 'CompileError'
              : code == 0
              ? 'Survived'
              : 'Killed',
        },
        'compileError': compileError,
        'offsets': started['offsets'],
        'exitCode': code,
      });
    }
  }
  exit(code);
}

/// dart_mutant kills only this shim on a per-mutant timeout. The flutter tool
/// under it dies too, but its flutter_tester keeps running with no living
/// ancestor (and on Windows holds native DLLs open), so a pid file and
/// `taskkill /T` cannot reach it. Before each mutant, this kills every
/// flutter_tester with no living parent created since this run's baseline.
void _killOrphans(String eventsPath) {
  final baseline = File('$eventsPath.baseline.json');
  if (!baseline.existsSync()) return;
  final since = baseline.lastModifiedSync().toUtc().toIso8601String();
  final script =
      '\$since = [datetime]::Parse("$since").ToUniversalTime(); '
      '\$all = Get-CimInstance Win32_Process; \$ids = \$all.ProcessId; '
      '\$all | Where-Object { \$_.Name -eq "flutter_tester.exe" -and '
      '(\$ids -notcontains \$_.ParentProcessId) -and '
      '\$_.CreationDate.ToUniversalTime() -gt \$since } | '
      'ForEach-Object { Stop-Process -Id \$_.ProcessId -Force; \$_.ProcessId }';
  final r = Process.runSync('powershell.exe', [
    '-NoProfile',
    '-Command',
    script,
  ]);
  for (final pid in (r.stdout as String).split(RegExp(r'\s+'))) {
    if (pid.isNotEmpty) {
      _emit(eventsPath, {'type': 'orphanKilled', 'pid': int.parse(pid)});
    }
  }
}

final _compileError = RegExp(
  r'Compilation failed|Error: Compilation|: Error: ',
);

void _emit(String path, Map<String, Object?> event) =>
    File(path).writeAsStringSync(
      '${jsonEncode({...event, 't': DateTime.now().millisecondsSinceEpoch})}\n',
      mode: FileMode.append,
    );

/// Every .dart file under lib/ of [root], keyed by its root-relative path.
Map<String, String> _snapshot(String root) {
  final lib = Directory('$root/lib');
  return {
    for (final f in lib.listSync(recursive: true).whereType<File>())
      if (f.path.endsWith('.dart'))
        f.path.substring(root.length + 1).replaceAll(r'\', '/'): f
            .readAsStringSync(),
  };
}

/// The one changed file, the changed range in Stryker's 1-based line/column
/// form, and the inserted text. `changedFiles` other than 1 means the diff
/// could not identify a single mutant.
Map<String, Object?> _diff(
  Map<String, String> before,
  Map<String, String> now,
) {
  final changed = [
    for (final e in now.entries)
      if (before[e.key] != e.value) e.key,
  ];
  if (changed.length != 1) return {'changedFiles': changed.length};
  final file = changed.single;
  final a = before[file]!, b = now[file]!;
  var p = 0;
  while (p < a.length && p < b.length && a[p] == b[p]) {
    p++;
  }
  var s = 0;
  while (s < a.length - p &&
      s < b.length - p &&
      a[a.length - 1 - s] == b[b.length - 1 - s]) {
    s++;
  }
  final replacement = b.substring(p, b.length - s);
  return {
    'id':
        '$file:$p:${a.length - s}:${base64Url.encode(utf8.encode(replacement))}',
    'file': file,
    'location': {'start': _pos(a, p), 'end': _pos(a, a.length - s)},
    'offsets': [p, a.length - s],
    'replacement': replacement,
    'changedFiles': 1,
  };
}

Map<String, int> _pos(String text, int offset) {
  final before = text.substring(0, offset);
  final line = '\n'.allMatches(before).length + 1;
  return {'line': line, 'column': offset - (before.lastIndexOf('\n') + 1) + 1};
}

/// The nearest directory holding pubspec.yaml.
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
  for (final dir in (Platform.environment['PATH'] ?? '').split(';')) {
    if (File('$dir/flutter.bat').existsSync()) {
      return '$dir/cache/dart-sdk/bin/dart.exe';
    }
  }
  stderr.writeln('events_shim: flutter.bat not found on PATH');
  exit(127);
}
