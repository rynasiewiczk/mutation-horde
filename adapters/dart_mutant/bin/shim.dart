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

import '../lib/src/classify.dart';
import '../lib/src/dart_mutant_worker.dart' show parseTestOutcomes;
import '../lib/src/diff.dart';
import '../lib/src/flaky.dart';
import '../lib/src/orphans.dart';
import '../lib/src/pre_test.dart';
import '../lib/src/scope.dart';
import '../lib/src/lcov.dart';
import '../lib/src/shard_cancel.dart';
import '../lib/src/shim_coverage.dart';
import '../lib/src/shim_ignore.dart';
import '../lib/src/shim_args.dart';
import '../lib/src/timed_run.dart';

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
  var firstRun = false;
  String? before, mutated;
  if (eventsPath != null) {
    final baselineFile = File('$eventsPath.baseline.json');
    if (!baselineFile.existsSync()) {
      firstRun = true;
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
        // A diff run drops a mutant outside the changed lines before it is
        // tested and before any event: reconcile removes it from the report
        // using the sidecar, and dart_mutant sees only the failing exit.
        // A mutator the workspace excludes is dropped the same way: never
        // tested, never reported.
        final selection = MutatorSelection.fromEnv(env);
        if (selection != null) {
          final hits = mutatorHits(edit, before, selection);
          if (hits.isNotEmpty) {
            File(
              '$eventsPath$mutatorHitsSuffix',
            ).writeAsStringSync('${hits.join('\n')}\n', mode: FileMode.append);
          }
        }
        final decision = preTest(
          edit,
          before,
          selection: selection,
          changed: ChangedLines.fromEnv(env, read: _readIfExists),
          ignores: () => loadShimIgnores(env, read: _readIfExists),
          coverage: () => _coverage(env, root),
        );
        if (decision is DropMutant) {
          File(
            '$eventsPath$outOfScopeSuffix',
          ).writeAsStringSync('${edit.id}\n', mode: FileMode.append);
          exit(1);
        }
        _emit(eventsPath, {'type': 'mutantStarted', 'id': edit.id});
        if (decision is SkipMutant) {
          // dart_mutant records the non-zero exit as Killed; reconcile turns
          // it into the event's status.
          final skip = decision.event;
          final status = (skip['mutant'] as Map)['status'] as String;
          _emit(eventsPath, skip);
          _timing(eventsPath, edit.id, Duration.zero, null, status);
          exit(1);
        }
      }
      killOrphans(baselineFile.lastModifiedSync().toUtc(), who: 'shim');
    }
  }
  final tests = (env['DART_MUTANT_TESTS'] ?? '')
      .split(';')
      .where((t) => t.isNotEmpty);
  final started = DateTime.now();
  final process = await Process.start(
    'flutter',
    flutterTestArgs(args, tests, env),
    workingDirectory: root,
    runInShell: true,
  );
  // dart_mutant counts a mutant that does not compile as Killed; the test
  // output is the only place that tells them apart.
  final output = StringBuffer();
  // JSON events are parsed from stdout alone: a stderr chunk interleaved
  // into `output` can split an event line.
  final eventOut = StringBuffer();
  final done = [
    process.stdout.transform(utf8.decoder).forEach((s) {
      output.write(s);
      eventOut.write(s);
      stdout.write(s);
    }),
    process.stderr.transform(utf8.decoder).forEach((s) {
      output.write(s);
      stderr.write(s);
    }),
  ];
  final seconds = int.tryParse(env['MUTATION_TIMEOUT'] ?? '');
  final limit = seconds == null ? null : Duration(seconds: seconds);
  // Only a mutant's run is bounded; dart_mutant's baseline run (no edit yet)
  // must finish however slow a loaded machine makes it.
  final run = await timedRun(
    pid: process.pid,
    exitCode: process.exitCode,
    limit: edit == null ? null : limit,
    kill: killTree,
  );
  var code = run.timedOut && run.exitCode == 0 ? 1 : run.exitCode;
  await Future.wait(done);
  // dart_mutant's baseline check must not abort a file over tests the adapter
  // already flagged flaky; mutant runs keep their real exit code.
  if (firstRun && code != 0 && !run.timedOut) {
    final flaky = _flakySet(env[flakyEnv]);
    if (flaky.isNotEmpty) {
      code = baselineExitCode(
        code,
        parseTestOutcomes(eventOut.toString(), root: root),
        flaky,
      );
    }
  }
  final elapsed = DateTime.now().difference(started);
  if (eventsPath != null && edit == null) {
    _timing(eventsPath, 'baseline', elapsed, null, 'exit $code');
  }
  if (eventsPath != null && edit != null) {
    final result = classifyRun(
      stillApplied: File('$root/${edit.file}').readAsStringSync() == mutated,
      elapsed: elapsed,
      timeout: limit,
      exitCode: code,
      output: output.toString(),
      stdoutOnly: eventOut.toString(),
      shimTimedOut: run.timedOut,
    );
    final status = result.status;
    _emit(eventsPath, {
      'type': 'mutantTested',
      'file': edit.file,
      'mutant': {
        ...edit.mutant(before!, status),
        if (result.reason != null) 'statusReason': result.reason,
      },
    });
    _timing(eventsPath, edit.id, elapsed, limit, status);
  }
  exit(code);
}

/// The shard's coverage from [lcovEnv]; null when unset or unreadable, so
/// every mutant is tested.
LcovCoverage? _coverage(Map<String, String> env, String root) {
  final text = _readIfExists(env[lcovEnv] ?? '');
  if (text == null) return null;
  return loadCoverage(text, workspace: root).coverage;
}

Set<String> _flakySet(String? path) {
  final text = _readIfExists(path ?? '');
  if (text == null) return const {};
  try {
    return (jsonDecode(text) as List).cast<String>().toSet();
  } on Object {
    return const {};
  }
}

String? _readIfExists(String path) {
  final f = File(path);
  return f.existsSync() ? f.readAsStringSync() : null;
}

void _emit(String path, Map<String, Object?> event) => File(
  path,
).writeAsStringSync('${jsonEncode(event)}\n', mode: FileMode.append);

void _timing(
  String eventsPath,
  String id,
  Duration elapsed,
  Duration? limit,
  String status,
) => File('$eventsPath.timings').writeAsStringSync(
  '${timingLine(id: id, elapsed: elapsed, limit: limit, status: status)}\n',
  mode: FileMode.append,
);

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
