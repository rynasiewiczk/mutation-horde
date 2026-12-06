// Assembles the JSON document tool/mutation/tree.dart prints: the lib/ folder
// tree, each folder's related tests and its last mutation run.
import 'dart:io';

import 'history.dart';
import 'import_graph.dart';
import 'stryker_report.dart';

/// Where tree.dart reads run results from.
class TreeOptions {
  const TreeOptions({required this.history, required this.reportsDir});

  final String history;
  final String reportsDir;
}

/// `--history FILE` and `--reports-dir DIR`, with run.sh's defaults.
TreeOptions parseTreeArgs(List<String> args) {
  var history = 'mutation-reports/HISTORY.md';
  var reportsDir = 'mutation-reports/runs';
  for (var i = 0; i < args.length; i++) {
    final flag = args[i];
    if (flag != '--history' && flag != '--reports-dir') {
      throw FormatException('Unknown arg: $flag');
    }
    if (i + 1 >= args.length) throw FormatException('$flag needs a value.');
    final value = args[++i];
    if (flag == '--history') {
      history = value;
    } else {
      reportsDir = value;
    }
  }
  return TreeOptions(history: history, reportsDir: reportsDir);
}

/// The `lib` folder node of [appRoot]. Each node is
/// `{path, tests: {nested, own}, lastRun, children, files}`; children are sorted
/// by path and only folders holding Dart files (at any depth) appear. `files`
/// lists the folder's own Dart files that have related tests, each as
/// `{path, tests, lastRun}`, sorted by path.
Map<String, Object?> buildMutationTree({
  required String appRoot,
  required String package,
  required String historyMarkdown,
  required String reportsDir,
}) {
  final base = appRoot.replaceAll(r'\', '/');
  final graph = reverseImportGraph(base, package: package);
  final lastRuns = latestPerFolder(parseHistory(historyMarkdown));
  final reports = Directory(reportsDir);
  final reportNames = reports.existsSync()
      ? [
          for (final f in reports.listSync().whereType<File>())
            f.uri.pathSegments.last,
        ]
      : const <String>[];

  // Mutable files per folder, keyed by folder path relative to appRoot.
  final ownFiles = <String, Set<String>>{};
  for (final entity in Directory('$base/lib').listSync(recursive: true)) {
    final path = entity.path.replaceAll(r'\', '/').substring(base.length + 1);
    if (entity is! File || !_isMutable(path)) continue;
    final dir = path.substring(0, path.lastIndexOf('/'));
    (ownFiles[dir] ??= <String>{}).add(path);
    // Every ancestor exists as a node even without files of its own.
    for (var d = dir; d.contains('/'); d = d.substring(0, d.lastIndexOf('/'))) {
      ownFiles.putIfAbsent(d.substring(0, d.lastIndexOf('/')), () => {});
    }
  }

  // A file without related tests can't be mutation-tested, so it gets no node.
  Map<String, Object?>? fileNode(String file) {
    final tests = testsAmong(dependentsOf(graph, {file}));
    if (tests.isEmpty) return null;
    return {
      'path': file,
      'tests': tests,
      'lastRun': _lastRun(lastRuns[file], file, reportsDir, reportNames),
    };
  }

  Map<String, Object?> node(String dir) {
    final children =
        ownFiles.keys
            .where(
              (d) =>
                  d.startsWith('$dir/') &&
                  !d.substring(dir.length + 1).contains('/'),
            )
            .toList()
          ..sort();
    final nestedFiles = {
      for (final e in ownFiles.entries)
        if (e.key == dir || e.key.startsWith('$dir/')) ...e.value,
    };
    return {
      'path': dir,
      'tests': {
        'nested': testsAmong(dependentsOf(graph, nestedFiles)),
        'own': testsAmong(dependentsOf(graph, ownFiles[dir] ?? const {})),
      },
      'lastRun': _lastRun(lastRuns[dir], dir, reportsDir, reportNames),
      'children': [for (final c in children) node(c)],
      'files': [
        for (final file in (ownFiles[dir] ?? const <String>{}).toList()..sort())
          ?fileNode(file),
      ],
    };
  }

  return node('lib');
}

Map<String, Object?>? _lastRun(
  HistoryRow? row,
  String dir,
  String reportsDir,
  List<String> reportNames,
) {
  if (row == null) return null;
  final report = newestReportFor(dir, reportNames);
  final survivors = report == null
      ? const <Survivor>[]
      : survivorsIn(File('$reportsDir/$report').readAsStringSync());
  return {
    'date': row.date.toIso8601String(),
    'nested': row.nested,
    'commit': row.commit,
    'dirty': row.dirty,
    'tests': row.tests,
    'mutants': row.mutants,
    'killed': row.killed,
    'survived': row.survived,
    'timeout': row.timeout,
    'errors': row.errors,
    'score': row.score,
    'extraArgs': row.extraArgs,
    'sampled': row.sampled,
    'failed': row.failed,
    'outcome': row.outcome,
    'report': report,
    'survivors': [
      for (final s in survivors)
        {
          'file': s.file,
          'line': s.line,
          'column': s.column,
          'mutator': s.mutator,
          'replacement': s.replacement,
          'description': s.description,
        },
    ],
  };
}

/// The files run.sh mutates: Dart, not generated.
bool _isMutable(String path) =>
    path.endsWith('.dart') &&
    !RegExp(r'\.(g|freezed|mocks)\.dart$').hasMatch(path);
