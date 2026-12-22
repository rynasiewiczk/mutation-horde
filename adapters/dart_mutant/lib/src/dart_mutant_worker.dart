import 'dart:convert';
import 'dart:io';

import 'diff.dart';
import 'event_merge.dart' show warningEvent;
import 'file_queue.dart';
import 'flaky.dart';
import 'lcov.dart';
import 'mutant_timeout.dart';
import 'no_mutants.dart';
import 'options.dart';
import 'reconcile.dart';
import 'scope.dart';
import 'shard_cancel.dart';
import 'shim_coverage.dart';
import 'shim_ignore.dart';

/// One shard as a real dart_mutant process: each [run] mutates one target
/// file inside the shard's package root, never the real tree.
class DartMutantWorker implements ShardWorker {
  DartMutantWorker({
    required this.index,
    required this.packageRoot,
    required this.eventsPath,
    required this.scratch,
    required this.options,
    required this.excludes,
    required this.shimDir,
    required this.testConcurrency,
    required this.resync,
    required this.processes,
    this.ignoreFile,
    this.audit = false,
    this.testsNarrowed = false,
    SharedBaseline? baselines,
    FlakyRegistry? flakyTests,
    TestRegistry? testIds,
    this.baselineRuns = 2,
  }) : assert(baselineRuns >= 1, 'baselineRuns must be at least 1'),
       baselines = baselines ?? SharedBaseline(),
       flakyTests = flakyTests ?? FlakyRegistry(),
       testIds = testIds ?? TestRegistry();

  final int index;

  /// The shard's copy of the package the adapter was started in.
  final String packageRoot;

  /// This shard's own events file; the adapter tails it.
  final String eventsPath;
  final String scratch;
  final Options options;

  /// Caller excludes (generated code, the test dir), as dart_mutant globs.
  final List<String> excludes;
  final String shimDir;
  final int testConcurrency;

  /// Resets the shard to the real tree and verifies it; throws when it can't.
  final Future<void> Function() resync;
  final ShardProcesses processes;

  /// Absolute path of the real tree's rules file; null disables ignores.
  final String? ignoreFile;

  /// An audit run: the shim tests every mutant, reconcile relabels matches.
  final bool audit;

  /// An audit run over a narrowed test set; see [testsNarrowedEnv].
  final bool testsNarrowed;
  var _runs = 0;

  /// Baseline runs per shard, at least 1; two or more flag flaky tests.
  final int baselineRuns;

  /// Shared by every shard of a run; see [SharedBaseline].
  final SharedBaseline baselines;

  /// Shared by every shard of a run so a flaky test is warned about once.
  final FlakyRegistry flakyTests;

  /// Shared by every shard of a run: the tests its baselines saw.
  final TestRegistry testIds;

  /// The slowest green baseline recorded across the shards; null until one
  /// is measured. Setting it records this shard's baseline.
  Duration? get measuredBaseline => baselines.value;
  set measuredBaseline(Duration? d) {
    if (d != null) baselines.record(d);
  }

  /// The per-mutant timeout in seconds, derived from [measuredBaseline] and
  /// capped by the configured timeout.
  int get timeoutSeconds => mutantTimeoutSeconds(
    baseline: measuredBaseline,
    ceilingSeconds: options.timeout,
  );

  /// dart_mutant's `-t`. It also bounds dart_mutant's own baseline check, so
  /// it stays at the ceiling; the shim enforces [timeoutSeconds] per mutant.
  int get dartMutantTimeoutSeconds => options.timeout;

  @override
  Future<bool> baseline() async {
    _lcovPath = null;
    _coverageUnavailable = false;
    // A leftover report from an earlier run must never pass for this one's.
    deleteStaleLcov(packageRoot);
    // Every file the baseline writes under the scratch directory needs it to exist.
    Directory(scratch).createSync(recursive: true);
    final runs = <BaselineRun>[];
    // Each run's lcov, copied before the next run overwrites it; null when
    // the run wrote none.
    final lcovCopies = <String?>[];
    final reported = baselineRuns > 1;
    for (var run = 0; run < baselineRuns; run++) {
      final reportPath = '$scratch/baseline_$index.$run.json';
      final clock = Stopwatch()..start();
      final r = await Process.run(
        'flutter',
        [
          'test',
          if (!audit) '--coverage',
          '--concurrency=$testConcurrency',
          if (reported) '--file-reporter=json:$reportPath',
          ...options.tests,
        ],
        workingDirectory: packageRoot,
        runInShell: true,
      );
      Map<String, TestOutcome>? outcomes;
      if (reported) {
        final f = File(reportPath);
        if (f.existsSync()) {
          outcomes = parseTestOutcomes(f.readAsStringSync(), root: packageRoot);
          f.deleteSync();
        }
      }
      if (outcomes == null) {
        testIds.markIncomplete();
      } else {
        testIds.record(outcomes.keys);
      }
      runs.add(BaselineRun(exitCode: r.exitCode, outcomes: outcomes));
      lcovCopies.add(
        stashLcov(packageRoot, '$scratch/baseline_$index.$run.lcov'),
      );
      if (r.exitCode != 0) {
        stderr.writeln(
          'shard $index baseline run ${run + 1} failed:'
          '\n${r.stdout}${r.stderr}',
        );
        if (!reported) return false;
        continue;
      }
      measuredBaseline = clock.elapsed;
      stdout.writeln('shard $index baseline ${clock.elapsed.inSeconds}s');
    }
    final verdict = reported
        ? combineBaselines(runs)
        : const BaselineVerdict(green: true);
    final newlyFlaky = newlyFlakyReport(flakyTests, verdict.flaky);
    if (newlyFlaky.event != null) _appendEvent(newlyFlaky.event!);
    for (final t in newlyFlaky.names) {
      _warn('flaky test: $t');
    }
    verdict.warnings.forEach(_warn);
    _flakyPath = null;
    if (verdict.green) {
      _flakyPath = writeFlakyList(
        File('$scratch/baseline_$index.flaky.json'),
        verdict.flaky,
      );
    }
    if (!verdict.green) {
      stderr.writeln(
        'shard $index baseline is red'
        '${verdict.failures.isEmpty ? '' : ': failed in every run: ${verdict.failures.join(', ')}'}',
      );
      return false;
    }
    if (!audit) {
      _readCoverage([
        for (var i = 0; i < runs.length; i++)
          if (!runs[i].crashed) lcovCopies[i],
      ]);
    }
    return true;
  }

  /// Reports a warning on stderr and as a protocol warning event in this
  /// shard's events file, which the adapter forwards to the run's events.
  void _warn(String message) {
    stderr.writeln('shard $index warning: $message');
    _appendEvent(warningEvent(message));
  }

  void _appendEvent(String line) =>
      File(eventsPath).writeAsStringSync('$line\n', mode: FileMode.append);

  /// Reads the coverage the baseline's `--coverage` runs wrote: [lcovs] is
  /// the report of every run that did not crash (null for a run that wrote
  /// none). A line counts as hit when any whole report hit it. This shard's
  /// coverage only: shards never share or union it. With no whole report
  /// [_lcovPath] stays null, so the shim tests every mutant.
  void _readCoverage(List<String?> lcovs) {
    final whole = [
      for (final l in lcovs)
        if (l != null && !loadCoverage(l, workspace: packageRoot).unavailable)
          l,
    ];
    final merged = whole.isEmpty ? null : unionLcov(whole);
    final load = loadCoverage(
      merged ?? (lcovs.whereType<String>().firstOrNull ?? ''),
      workspace: packageRoot,
    );
    if (load.unavailable) {
      _coverageUnavailable = true;
      stderr.writeln('shard $index warning: ${load.warning}');
      return;
    }
    final out = File('$scratch/baseline_$index.union.lcov');
    out.writeAsStringSync(merged!);
    _lcovPath = out.absolute.path.replaceAll(r'\', '/');
  }

  /// The lcov file the shim reads; null when coverage is unavailable or the
  /// run is an audit.
  String? _lcovPath;
  bool _coverageUnavailable = false;

  /// This shard's flaky test list for the shim; null when none was flagged.
  String? _flakyPath;

  @override
  Future<bool> recover() async {
    try {
      await resync();
      return true;
    } on Exception catch (e) {
      stderr.writeln('shard $index retired: $e');
      return false;
    }
  }

  @override
  Future<Map<String, dynamic>> run(String file) async {
    // The shim snapshots lib/ on dart_mutant's first (baseline) test run;
    // a fresh snapshot per file keeps it from comparing against a stale one.
    File('$eventsPath.baseline.json').deleteIfExistsSync();
    File('$eventsPath$outOfScopeSuffix').deleteIfExistsSync();
    final events = File(eventsPath);
    final from = events.existsSync() ? events.lengthSync() : 0;
    final out = Directory('$scratch/run${_runs++}')
      ..createSync(recursive: true);
    final scope = scopeOf(
      [file],
      lib: options.lib,
      nested: false,
      dartFilesUnder: (dir) => dartFilesUnder(packageRoot, dir),
    );
    final cmd = [
      '--path',
      scope.path,
      '-j',
      '${Options.perShardWorkers}',
      '-t',
      '$dartMutantTimeoutSeconds',
      for (final e in [...excludes, ...scope.excludes]) ...['--exclude', e],
      '-o',
      out.path,
      '--json',
      ...options.extra,
    ];
    final process = await Process.start(
      'dart_mutant',
      cmd,
      workingDirectory: packageRoot,
      runInShell: true,
      includeParentEnvironment: false,
      environment: childEnvironment(
        Platform.environment,
        shardEnvironment(
          path: Platform.environment['PATH'] ?? '',
          shimDir: shimDir,
          tests: options.tests,
          eventsPath: eventsPath,
          lib: options.lib,
          timeoutSeconds: timeoutSeconds,
          testConcurrency: testConcurrency,
          ignoreFile: ignoreFile,
          audit: audit,
          lcovPath: _lcovPath,
          flakyPath: _flakyPath,
        ),
      ),
    );
    processes.started(process.pid);
    final prefix = 'shard $index | ';
    final output = StringBuffer();
    final pipes = [
      process.stdout
          .transform(utf8.decoder)
          .transform(const LineSplitter())
          .forEach((l) {
            output.writeln(l);
            stdout.writeln('$prefix$l');
          }),
      process.stderr
          .transform(utf8.decoder)
          .transform(const LineSplitter())
          .forEach((l) => stderr.writeln('$prefix$l')),
    ];
    // dart_mutant also exits non-zero for survivors; only a missing report
    // fails the file.
    await process.exitCode;
    await Future.wait(pipes);
    processes.exited(process.pid);
    final raw = File('${out.path}/mutation-report.json');
    if (!raw.existsSync()) {
      final empty = noMutantsReport(
        output.toString(),
        file,
        () => File('$packageRoot/$file').readAsStringSync(),
      );
      if (empty == null) {
        throw StateError('dart_mutant wrote no report for $file');
      }
      stderr.writeln(
        '${prefix}warning: $file has no mutants; check dart_mutant parsed it',
      );
      return empty;
    }
    final r = reconcile(
      report: jsonDecode(raw.readAsStringSync()) as Map<String, dynamic>,
      events: _eventsSince(events, from),
      workspaceRoot: packageRoot,
      readSource: (path) => File('$packageRoot/$path').readAsStringSync(),
      ignores: _ignores(),
      audit: audit,
      testsNarrowed: testsNarrowed,
      outOfScope: _outOfScope(),
    );
    stdout.writeln(
      '${prefix}$file: ${r.matched} matched, ${r.reclassified} CompileError, '
      '${r.unmatchedEvents.length} unmatched events, '
      '${r.unmatchedMutants.length} unmatched mutants, '
      '${r.ignoreGuardTripped} ignored but tested',
    );
    if (r.auditIgnored > 0) {
      stderr.writeln(
        '${prefix}warning: $file has ${r.auditIgnored} Ignored mutants in an '
        'audit run; their verdict is inconclusive',
      );
    }
    return {
      ...r.report.cast<String, dynamic>(),
      if (_coverageUnavailable) 'coverageUnavailable': true,
    };
  }

  /// The edits the shim skipped as outside the changed lines in this run.
  List<Edit> _outOfScope() {
    final f = File('$eventsPath$outOfScopeSuffix');
    if (!f.existsSync()) return const [];
    return [
      for (final id in f.readAsLinesSync())
        if (Edit.fromId(id) case final e?) e,
    ];
  }

  /// The ignores the shim applied, so reconcile can guard them; null when
  /// the run has them disabled.
  ShimIgnores? _ignores() {
    final path = ignoreFile;
    return loadShimIgnores({
      if (path != null) ignoreFileEnv: path,
    }, read: (p) => File(p).existsSync() ? File(p).readAsStringSync() : null);
  }

  static List<Map<String, dynamic>> _eventsSince(File events, int from) {
    if (!events.existsSync()) return const [];
    final raf = events.openSync();
    try {
      final length = raf.lengthSync();
      if (length < from) return const [];
      raf.setPositionSync(from);
      final text = utf8.decode(
        raf.readSync(length - from),
        allowMalformed: true,
      );
      final out = <Map<String, dynamic>>[];
      for (final line in const LineSplitter().convert(text)) {
        if (line.trim().isEmpty) continue;
        try {
          final e = jsonDecode(line);
          if (e is Map<String, dynamic>) out.add(e);
        } on FormatException {
          // A half-written line; the report stays the authority.
        }
      }
      return out;
    } finally {
      raf.closeSync();
    }
  }
}

/// The environment a shard's dart_mutant (and so its shim) runs with.
/// [ignoreFile] is the real tree's rules file, the same absolute path for
/// every shard; null leaves [ignoreFileEnv] out, which disables ignores. An
/// [audit] run leaves it out too, so the shim tests every mutant; reconcile
/// still matches the ignores to report which are no longer needed, and the
/// shim sees [auditEnv]. The child never inherits a shim variable; see
/// [childEnvironment]. [lcovPath]
/// is this shard's own coverage report; the shim skips mutants it proves
/// unreached, so an audit run leaves it out too.
Map<String, String> shardEnvironment({
  required String path,
  required String shimDir,
  required List<String> tests,
  required String eventsPath,
  required String lib,
  required int timeoutSeconds,
  required int testConcurrency,
  required String? ignoreFile,
  bool audit = false,
  String? lcovPath,
  String? flakyPath,
}) {
  if (ignoreFile != null && !_isAbsolute(ignoreFile)) {
    throw ArgumentError.value(ignoreFile, 'ignoreFile', 'must be absolute');
  }
  final separator = Platform.isWindows ? ';' : ':';
  return {
    'PATH': '$shimDir$separator$path',
    'DART_MUTANT_TESTS': tests.join(';'),
    'MUTATION_EVENTS_FILE': eventsPath,
    'MUTATION_LIB': lib,
    'MUTATION_TIMEOUT': '$timeoutSeconds',
    'MUTATION_TEST_CONCURRENCY': '$testConcurrency',
    if (ignoreFile != null && !audit) ignoreFileEnv: ignoreFile,
    if (audit) auditEnv: '1',
    if (lcovPath != null && !audit) lcovEnv: lcovPath,
    if (flakyPath != null) flakyEnv: flakyPath,
  };
}

/// The shim's own variables: only [shardEnvironment] may set them, so an
/// inherited copy never skips a mutant (ADR 0001).
const shimEnv = {ignoreFileEnv, lcovEnv, auditEnv, flakyEnv};

/// The environment dart_mutant starts with: [parent] without any [shimEnv]
/// name and without a name [shard] sets (names compared ignoring case, as on
/// Windows), then [shard].
Map<String, String> childEnvironment(
  Map<String, String> parent,
  Map<String, String> shard,
) {
  final dropped = {
    for (final k in [...shimEnv, ...shard.keys]) k.toUpperCase(),
  };
  return {
    for (final e in parent.entries)
      if (!dropped.contains(e.key.toUpperCase())) e.key: e.value,
    ...shard,
  };
}

bool _isAbsolute(String p) =>
    p.startsWith('/') ||
    p.startsWith(r'\') ||
    RegExp(r'^[A-Za-z]:').hasMatch(p);

/// Every Dart file under [dir] of [root], as a root-relative `/` path.
List<String> dartFilesUnder(String root, String dir) {
  final base = Directory('$root/$dir');
  if (!base.existsSync()) return const [];
  final prefix = root.replaceAll(r'\', '/').length + 1;
  return [
    for (final f in base.listSync(recursive: true).whereType<File>())
      if (f.path.endsWith('.dart'))
        f.path.replaceAll(r'\', '/').substring(prefix),
  ];
}

extension on File {
  void deleteIfExistsSync() {
    if (existsSync()) deleteSync();
  }
}

/// Test id (suite path and name, root-relative when [root] is given) to outcome from `flutter test` JSON-reporter output. Hidden
/// (loading) and skipped entries are ignored; a failure or error is failed.
Map<String, TestOutcome> parseTestOutcomes(String jsonLines, {String? root}) {
  final suites = <int, String>{};
  final names = <int, String>{};
  final out = <String, TestOutcome>{};
  for (final line in const LineSplitter().convert(jsonLines)) {
    final Object? e;
    try {
      e = jsonDecode(line);
    } on FormatException {
      continue;
    }
    if (e is! Map) continue;
    if (e['type'] == 'suite') {
      final s = e['suite'];
      if (s is Map && s['id'] is int && s['path'] is String) {
        suites[s['id'] as int] = s['path'] as String;
      }
    } else if (e['type'] == 'testStart') {
      final t = e['test'];
      if (t is Map && t['id'] is int && t['name'] is String) {
        final suite = suites[t['suiteID']];
        final id = suite == null ? t['name'] as String : '$suite: ${t['name']}';
        names[t['id'] as int] = root == null ? id : relativeTestId(id, root);
      }
    } else if (e['type'] == 'testDone') {
      final name = names[e['testID']];
      if (name == null || e['hidden'] == true || e['skipped'] == true) {
        continue;
      }
      final failed = e['result'] != 'success';
      if (failed || out[name] == null) {
        out[name] = failed ? TestOutcome.failed : TestOutcome.passed;
      }
    }
  }
  return out;
}
