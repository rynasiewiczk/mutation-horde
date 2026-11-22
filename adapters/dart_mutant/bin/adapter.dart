// Mutation Test Runner adapter for dart_mutant 0.5.1 (see ../README.md).
//
//   dart run <adapter>/bin/adapter.dart --lib lib --test-dir test --package NAME
//     --target lib/x[,lib/y.dart] --report OUT.json --tests 'a;b' [--timeout S]
//     [--events FILE] [--history HISTORY.md] [--exclude GLOB]... [--no-recursive]
//     [-- dart_mutant args]
//
// With MUTATION_RERUN naming a JSON file {id, original, flaky} (and --tests the
// mutant's coveredBy set) it instead tests that one mutant in place in the real tree: backs the file
// up, applies it, runs only those tests, restores the file, and reports the
// one `mutantTested` event. The controller's in-place guard covers a cancel
// or crash; the backup covers the adapter's own next start.
//
// Run from the package root. Mutates --jobs shard worktrees of the repo, never
// the real tree: one dart_mutant per target file, from a shared queue. Writes
// the merged report to --report, live events and one runFinished to --events,
// and a row to --history.
import 'dart:convert';
import 'dart:io';

import '../lib/src/dart_mutant_worker.dart';
import '../lib/src/event_merge.dart' show warningEvent;
import '../lib/src/failed_run.dart';
import '../lib/src/flaky.dart' show FlakyRegistry, TestRegistry;
import '../lib/src/history_row.dart';
import '../lib/src/ignore_rules.dart';
import '../lib/src/ignore_warnings.dart';
import '../lib/src/viability.dart';
import '../lib/src/mutant_timeout.dart';
import '../lib/src/options.dart';
import '../lib/src/orphans.dart';
import '../lib/src/parallel_run.dart';
import '../lib/src/reconcile.dart';
import '../lib/src/report_merge.dart' show defaultReportHead;
import '../lib/src/scope.dart';
import '../lib/src/shard_cancel.dart';
import '../lib/src/shard_lock.dart';
import '../lib/src/shard_session.dart';
import '../lib/src/shards.dart';
import '../lib/src/shim_args.dart';
import '../lib/src/shim_ignore.dart';
import '../lib/src/rerun_signal.dart';
import '../lib/src/single_mutant.dart';
import '../lib/src/diff.dart' show Edit;
import '../lib/src/timed_run.dart';

Future<void> main(List<String> args) async {
  final Options options;
  final Scope scope;
  final RerunSignal? rerun;
  try {
    options = Options.parse(args);
    rerun = RerunSignal.fromEnv(
      Platform.environment,
      read: (p) => File(p).existsSync() ? File(p).readAsStringSync() : null,
    );
    final pubspec = File('pubspec.yaml');
    if (!pubspec.existsSync() ||
        !pubspec.readAsStringSync().contains('name: ${options.package}')) {
      throw FormatException('Run from the ${options.package} package root.');
    }
    for (final t in options.targets) {
      if (!File(t).existsSync() && !Directory(t).existsSync()) {
        throw FormatException('No such file or folder: $t');
      }
    }
    baselineRunsFrom(Platform.environment);
    ChangedLines.fromEnv(
      Platform.environment,
      read: (p) => File(p).existsSync() ? File(p).readAsStringSync() : null,
    );
    scope = scopeOf(
      options.targets,
      lib: options.lib,
      nested: options.nested,
      dartFilesUnder: (dir) => dartFilesUnder('.', dir),
    );
  } on FormatException catch (e) {
    stderr.writeln(e.message);
    exit(64);
  }
  if (rerun != null) {
    await _runMutant(options, rerun);
    return;
  }
  final packageRoot = Directory.current.absolute.path.replaceAll(r'\', '/');
  final realRoot = _git(['rev-parse', '--show-toplevel']);
  final appRel = packageRoot.length > realRoot.length
      ? packageRoot.substring(realRoot.length + 1)
      : '.';
  final excludes = [...options.excludes, '**/${options.testDir}/**'];
  final files = targetFiles(
    scope,
    excludes,
    (dir) => dartFilesUnder(packageRoot, dir),
  );
  if (options.extra.contains('--dry-run')) {
    stdout.writeln('adapter: would mutate ${files.length} files:');
    files.forEach(stdout.writeln);
    return;
  }
  final shimDir = await _compileShim();
  final scratch = Directory.systemTemp.createTempSync('dart_mutant_adapter');
  final ignoreFile = snapshotIgnoreFile(
    '$packageRoot/$ignoreRulesFileName',
    scratch.path,
  );
  final events = File(
    options.events ?? '${scratch.path}/events.ndjson',
  ).absolute.path;
  final report = File(options.report).absolute;
  final concurrency = options.testConcurrency(physicalCores());
  final runStart = DateTime.now().toUtc();
  final processes = ShardProcesses(sweep: () async => killOrphans(runStart));
  final sync = ShardSync(
    realRoot: realRoot,
    sourceDirs: const ['.'],
    packageDirs: [appRel, ..._pathDependencies(packageRoot, appRel)],
    pubGet: (dir) async {
      final r = await Process.run(
        'flutter',
        ['pub', 'get'],
        workingDirectory: dir,
        runInShell: true,
      );
      if (r.exitCode != 0) {
        throw ShardSyncException('pub get in $dir: ${r.stdout}${r.stderr}');
      }
    },
  );
  stdout.writeln(
    'adapter: ${files.length} files over ${options.jobs} shards, '
    'flutter test --concurrency=$concurrency per shard',
  );
  _started = DateTime.now();
  ShardLock? held;
  final cancels = cancelOn(
    cancelSignals(),
    processes: processes,
    lock: () => held,
    onCancelled: () async {
      stderr.writeln('adapter: cancelled; shard trees killed');
      _fail(options, scope, files, report, events, 'cancelled', 130);
    },
  );
  final ParallelRun run;
  try {
    run = await withShards(
      realRoot: realRoot,
      count: options.jobs,
      sync: sync.sync,
      onLocked: (lock) => held = lock,
      body: (shards) {
        final roots = [
          for (final s in shards)
            '${s.replaceAll(r'\', '/')}${appRel == '.' ? '' : '/$appRel'}',
        ];
        final paths = [
          for (var k = 0; k < shards.length; k++)
            '${scratch.path}/shard$k.ndjson',
        ];
        final baselines = SharedBaseline();
        final flakyTests = FlakyRegistry();
        final testIds = TestRegistry();
        return runParallel(
          files: files,
          shardPackageRoots: roots,
          eventPaths: paths,
          tests: options.tests,
          testIds: testIds,
          workers: [
            for (var k = 0; k < shards.length; k++)
              DartMutantWorker(
                index: k,
                packageRoot: roots[k],
                eventsPath: paths[k],
                scratch: '${scratch.path}/shard$k',
                options: options,
                excludes: excludes,
                shimDir: shimDir,
                testConcurrency: concurrency,
                resync: () => sync.sync(shards[k]),
                processes: processes,
                ignoreFile: ignoreFile,
                audit: auditRequested(Platform.environment),
                baselines: baselines,
                flakyTests: flakyTests,
                testIds: testIds,
                baselineRuns: baselineRunsFrom(Platform.environment),
              ),
          ],
          forward: (line) =>
              File(events).writeAsStringSync('$line\n', mode: FileMode.append),
        );
      },
    );
  } on Exception catch (e) {
    stderr.writeln('adapter: $e');
    _fail(options, scope, files, report, events, 'failed:shards: $e', 1);
  } finally {
    for (final c in cancels) {
      await c.cancel();
    }
  }
  report.parent.createSync(recursive: true);
  report.writeAsStringSync(
    const JsonEncoder.withIndent('  ').convert(run.report),
  );
  final q = run.queue;
  final outcome = runOutcome(
    failedShards: [...q.redBaselines, ...q.retired],
    failedFiles: (run.report['failedFiles'] as Map).length,
    ignoreGuardTripped: ignoreGuardCount(run.report),
    unapplied: unappliedCount(run.report),
  );
  stdout.writeln(
    'adapter: ${q.done.length} files done, ${q.failed.length} failed, '
    '${q.notRun.length} not run, ${q.retired.length} shards retired, '
    'in ${DateTime.now().difference(_started).inSeconds}s; $outcome',
  );
  _history(options, scope, run.report, outcome);
  final selection = MutatorSelection.fromEnv(Platform.environment);
  final selectionProblem = MutatorSelection.problem(Platform.environment);
  final hits = <String>[
    for (final f in scratch.listSync().whereType<File>())
      if (f.path.endsWith(mutatorHitsSuffix)) ...f.readAsLinesSync(),
  ];
  final rulesFile = File(ignoreFile);
  final rules = parseIgnoreRules(
    rulesFile.existsSync() ? rulesFile.readAsStringSync() : null,
  );
  run.finish(
    jsonEncode(
      runFinishedEvent(
        report: report.path,
        failedFiles: (run.report['failedFiles'] as Map).length,
        failedShards: [...q.redBaselines, ...q.retired],
        baselineErrors: q.baselineErrors,
        // A rules file that cannot be read applies no rule, so the score is
        // not the one the user's ignores would give: fail closed.
        extraPartialReasons: [
          if (rules.malformed)
            '$ignoreRulesFileName is malformed; no ignore rule was applied',
        ],
      ),
    ),
    // Warnings never change the outcome: an invalid or stale ignore is
    // reported, the run still succeeds.
    warnings: [
      if (selectionProblem != null) warningEvent(selectionProblem),
      if (selection != null) ...unmatchedMutatorWarnings(selection, hits),
      ...ignoreWarnings(report: run.report, rules: rules),
      ...viabilityWarnings(run.report),
    ],
  );
  // The shards' timing sidecars live in scratch; keep them next to --events.
  final eventsOut = options.events;
  if (eventsOut != null) {
    for (final t in scratch.listSync().whereType<File>()) {
      if (t.path.endsWith('.timings')) {
        File(
          '$eventsOut.timings',
        ).writeAsStringSync(t.readAsStringSync(), mode: FileMode.append);
      }
    }
  }
  scratch.deleteSync(recursive: true);
  if (outcome != 'ok') exit(1);
}

/// Ends a run that produced no merged report: every target file is written
/// as failed with [outcome], one history row, one `runFinished` carrying the
/// error, then exits with [code]. A live consumer never waits for nothing.
/// When the run started; the history row's wall time is measured from it.
late final DateTime _started;

Never _fail(
  Options options,
  Scope scope,
  List<String> files,
  File report,
  String events,
  String outcome,
  int code,
) {
  writeFailedRun(
    files: files,
    outcome: outcome,
    report: report,
    events: events,
    history: (merged, outcome) => _history(options, scope, merged, outcome),
  );
  exit(code);
}

String _git(List<String> args) {
  final r = Process.runSync('git', args);
  if (r.exitCode != 0) {
    stderr.writeln('git ${args.join(' ')}: ${r.stderr}');
    exit(70);
  }
  return (r.stdout as String).trim().replaceAll(r'\', '/');
}

/// Repo-relative roots of the package's `path:` dependencies, so a shard
/// resolves and hashes them too.
List<String> _pathDependencies(String packageRoot, String appRel) {
  final out = <String>[];
  for (final m in RegExp(
    r'^\s+path:\s*(\S+)\s*$',
    multiLine: true,
  ).allMatches(File('$packageRoot/pubspec.yaml').readAsStringSync())) {
    final parts = [...appRel.split('/'), ...m[1]!.split('/')];
    final norm = <String>[];
    for (final p in parts) {
      if (p == '..') {
        if (norm.isNotEmpty) norm.removeLast();
      } else if (p != '.' && p.isNotEmpty) {
        norm.add(p);
      }
    }
    out.add(norm.join('/'));
  }
  return out;
}

void _history(
  Options options,
  Scope scope,
  Map<String, Object?>? report,
  String outcome,
) {
  final path = options.history;
  if (path == null) return;
  final file = File(path);
  if (!file.existsSync()) {
    file.writeAsStringSync(historyHeader);
  } else {
    final text = file.readAsStringSync();
    final migrated = migrateHistory(text);
    if (migrated != text) file.writeAsStringSync(migrated);
  }
  String git(List<String> args) =>
      (Process.runSync('git', args).stdout as String).trim();
  var commit = git(['rev-parse', '--short', 'HEAD']);
  final dirty = Process.runSync('git', [
    'diff',
    '--quiet',
    'HEAD',
    '--',
    ...options.targets,
  ]).exitCode;
  if (dirty != 0) commit += '+dirty';
  final row = historyRow(
    at: DateTime.now().toUtc(),
    folder: options.targets.join(','),
    nested: scope.label != 'own files only',
    commit: commit,
    tests: options.tests.length,
    report: report ?? const {'files': <String, Object?>{}},
    extra: options.extra.join(' '),
    outcome: outcome,
    shards: options.jobs,
    wall: DateTime.now().difference(_started),
    timeoutSeconds: options.timeoutSetting,
    sampleSize: options.sampleSetting,
    audit: auditRequested(Platform.environment),
    diff: Platform.environment.containsKey(changedLinesEnv),
  );
  file.writeAsStringSync('$row\n', mode: FileMode.append);
}

/// Compiles bin/shim.dart into build/shim/dart(.exe) when missing or older
/// than its sources; returns the folder to put first on PATH.
Future<String> _compileShim() async {
  final adapter = File.fromUri(Platform.script).parent.parent.path;
  final dir = '$adapter/build/shim';
  final exe = File('$dir/dart${Platform.isWindows ? '.exe' : ''}');
  final sources = [
    File('$adapter/bin/shim.dart'),
    ...Directory('$adapter/lib').listSync(recursive: true).whereType<File>(),
  ];
  final stale =
      !exe.existsSync() ||
      sources.any((s) => s.lastModifiedSync().isAfter(exe.lastModifiedSync()));
  if (stale) {
    Directory(dir).createSync(recursive: true);
    final r = await Process.run(Platform.resolvedExecutable, [
      'compile',
      'exe',
      '$adapter/bin/shim.dart',
      '-o',
      exe.path,
    ]);
    if (r.exitCode != 0) {
      stderr.writeln('${r.stdout}${r.stderr}');
      exit(70);
    }
  }
  return dir;
}

/// Tests the one mutant named by [rerunEnv] in place; see the file header.
Future<void> _runMutant(Options options, RerunSignal rerun) async {
  final id = rerun.id;
  final parsed = Edit.fromId(id)!;
  final edit = Edit(
    parsed.file,
    parsed.start,
    parsed.end,
    rerun.original,
    parsed.replacement,
  );
  final filePath = File(edit.file).absolute.path;
  final eventsFile = options.events == null ? null : File(options.events!);
  void emit(Map<String, Object?> event) {
    final line = jsonEncode(event);
    if (eventsFile == null) {
      stdout.writeln(line);
    } else {
      eventsFile.writeAsStringSync('$line\n', mode: FileMode.append);
    }
  }

  int? livePid;
  final cancels = cancelOn(
    cancelSignals(),
    processes: ShardProcesses(sweep: () async {}),
    lock: () => null,
    onCancelled: () async {
      final pid = livePid;
      if (pid != null) await killTree(pid);
      recoverBackup(filePath);
      stderr.writeln('adapter: cancelled; mutant removed');
      exit(130);
    },
  );
  final timeout = Duration(seconds: options.timeout);
  Future<TestRun> run(List<String> tests, Duration? limit) async {
    final process = await Process.start(
      'flutter',
      flutterTestArgs(['test'], tests, Platform.environment),
      runInShell: true,
    );
    livePid = process.pid;
    final output = StringBuffer();
    final eventOut = StringBuffer();
    final done = [
      process.stdout.transform(utf8.decoder).forEach((s) {
        output.write(s);
        eventOut.write(s);
      }),
      process.stderr.transform(utf8.decoder).forEach(output.write),
    ];
    final r = await timedRun(
      pid: process.pid,
      exitCode: process.exitCode,
      limit: limit,
      kill: killTree,
    );
    await Future.wait(done);
    livePid = null;
    return (
      exitCode: r.timedOut && r.exitCode == 0 ? 1 : r.exitCode,
      output: output.toString(),
      stdoutOnly: eventOut.toString(),
      timedOut: r.timedOut,
    );
  }

  var code = 0;
  String? error;
  try {
    final event = await runSingleMutant(
      edit: edit,
      filePath: filePath,
      tests: options.tests,
      run: run,
      emit: emit,
      timeout: timeout,
      root: Directory.current.path,
      flaky: rerun.flaky,
    );
    final report = File(options.report).absolute;
    report.parent.createSync(recursive: true);
    report.writeAsStringSync(
      const JsonEncoder.withIndent('  ').convert({
        ...defaultReportHead,
        'files': {
          edit.file: {
            'language': 'dart',
            'source': File(filePath).readAsStringSync(),
            'mutants': [reportMutant(event)],
          },
        },
      }),
    );
  } on FormatException catch (e) {
    error = e.message;
    code = 64;
  } on MutantApplyException catch (e) {
    error = e.message;
    code = 1;
  } finally {
    for (final c in cancels) {
      await c.cancel();
    }
  }
  if (error != null) stderr.writeln('adapter: $error');
  emit({
    ...runFinishedEvent(
      report: File(options.report).absolute.path,
      failedFiles: 0,
      failedShards: const [],
      error: error,
    ),
    if (error != null) 'partial': true,
    if (error != null) 'partialReason': error,
  });
  exit(code);
}
