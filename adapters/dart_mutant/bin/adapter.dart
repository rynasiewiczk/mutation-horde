// Mutation Test Runner adapter for dart_mutant 0.5.1 (see ../README.md).
//
//   dart run <adapter>/bin/adapter.dart --lib lib --test-dir test --package NAME
//     --target lib/x[,lib/y.dart] --report OUT.json --tests 'a;b' [--timeout S]
//     [--events FILE] [--history HISTORY.md] [--exclude GLOB]... [--no-recursive]
//     [-- dart_mutant args]
//
// Run from the package root. Writes the reconciled report to --report, live
// events and runFinished to --events, and a row to --history.
import 'dart:convert';
import 'dart:io';

import '../lib/src/history_row.dart';
import '../lib/src/options.dart';
import '../lib/src/reconcile.dart';
import '../lib/src/scope.dart';

Future<void> main(List<String> args) async {
  final Options options;
  final Scope scope;
  try {
    options = Options.parse(args);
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
    scope = scopeOf(
      options.targets,
      lib: options.lib,
      nested: options.nested,
      dartFilesUnder: _dartFilesUnder,
    );
  } on FormatException catch (e) {
    stderr.writeln(e.message);
    exit(64);
  }
  final root = Directory.current.path;
  final shimDir = await _compileShim();
  final scratch = Directory.systemTemp.createTempSync('dart_mutant_adapter');
  final events = options.events ?? '${scratch.path}/events.ndjson';
  final baseline = File('$events.baseline.json')..deleteIfExistsSync();

  final excludes = [
    ...options.excludes,
    '**/${options.testDir}/**',
    ...scope.excludes,
  ];
  final cmd = [
    '--path',
    scope.path,
    '-j',
    '${Options.perShardWorkers}',
    '-t',
    '${options.timeout}',
    for (final e in excludes) ...['--exclude', e],
    '-o',
    scratch.path,
    '--json',
    ...options.extra,
  ];
  stdout.writeln('+ dart_mutant ${cmd.join(' ')}');
  final separator = Platform.isWindows ? ';' : ':';
  final process = await Process.start(
    'dart_mutant',
    cmd,
    environment: {
      'PATH': '$shimDir$separator${Platform.environment['PATH']}',
      'DART_MUTANT_TESTS': options.tests.join(';'),
      'MUTATION_EVENTS_FILE': events,
      'MUTATION_LIB': options.lib,
      'MUTATION_TIMEOUT': '${options.timeout}',
      'MUTATION_TEST_CONCURRENCY':
          '${options.testConcurrency(Platform.numberOfProcessors)}',
    },
    mode: ProcessStartMode.inheritStdio,
  );
  // dart_mutant also exits non-zero for survivors; only a missing report fails the run.
  await process.exitCode;
  if (options.extra.contains('--dry-run')) return;

  final raw = File('${scratch.path}/mutation-report.json');
  if (!raw.existsSync()) {
    _history(options, scope, null, 'failed:no report');
    stderr.writeln('dart_mutant wrote no report.');
    exit(1);
  }
  final r = reconcile(
    report: jsonDecode(raw.readAsStringSync()) as Map<String, dynamic>,
    events: [
      for (final line
          in File(events).existsSync()
              ? File(events).readAsLinesSync()
              : const <String>[])
        if (line.isNotEmpty) jsonDecode(line) as Map<String, dynamic>,
    ],
    workspaceRoot: root,
    readSource: (path) => File(path).readAsStringSync(),
  );
  final report = File(options.report).absolute;
  report.parent.createSync(recursive: true);
  report.writeAsStringSync(
    const JsonEncoder.withIndent('  ').convert(r.report),
  );
  stdout.writeln(
    'adapter: ${r.matched} mutants matched to live events, '
    '${r.reclassified} reclassified as CompileError, '
    '${r.unmatchedEvents.length} events matched no report mutant'
    '${r.unmatchedEvents.isEmpty ? '' : ': ${r.unmatchedEvents.join(', ')}'}, '
    '${r.unmatchedMutants.length} report mutants matched no event'
    '${r.unmatchedMutants.isEmpty ? '' : ': ${r.unmatchedMutants.join(', ')}'}',
  );
  _history(options, scope, r.report, 'ok');
  File(events).writeAsStringSync(
    '${jsonEncode({'type': 'runFinished', 'report': report.path})}\n',
    mode: FileMode.append,
  );
  baseline.deleteIfExistsSync();
  scratch.deleteSync(recursive: true);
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
  if (!file.existsSync()) file.writeAsStringSync(historyHeader);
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
  );
  file.writeAsStringSync('$row\n', mode: FileMode.append);
}

List<String> _dartFilesUnder(String dir) => [
  for (final f in Directory(dir).listSync(recursive: true).whereType<File>())
    if (f.path.endsWith('.dart')) f.path.replaceAll(r'\', '/'),
];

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

extension on File {
  void deleteIfExistsSync() {
    if (existsSync()) deleteSync();
  }
}
