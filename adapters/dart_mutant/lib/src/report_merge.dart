/// One shard's contribution to a parallel run: the files it was assigned and
/// its reconciled report, or null with a [failure] reason when it crashed.
class ShardReport {
  ShardReport({
    required this.shardRoot,
    required this.files,
    required this.report,
    this.failure,
  });

  final String shardRoot;

  /// Real-root-relative `/` paths this shard was assigned.
  final List<String> files;
  final Map<String, dynamic>? report;
  final String? failure;
}

class ReportMergeException implements Exception {
  ReportMergeException(this.message);
  final String message;
  @override
  String toString() => 'ReportMergeException: $message';
}

/// Merges disjoint shard reports into one report keyed by real-root-relative
/// paths. Metrics are recomputed from the merged mutants, never summed. Files
/// of a shard without a report are kept with status `failed`, so a crash is
/// never mistaken for a file with no mutants.
Map<String, dynamic> mergeReports(List<ShardReport> shards) {
  Map<String, dynamic>? head;
  final files = <String, Object?>{};
  final failed = <String>[];
  for (final shard in shards) {
    final report = shard.report;
    if (report == null) {
      for (final path in shard.files) {
        files[path] = {
          'language': 'dart',
          'source': '',
          'mutants': const <Object?>[],
          'status': 'failed',
          'statusReason': shard.failure ?? 'shard produced no report',
        };
        failed.add(path);
      }
      continue;
    }
    if (head == null) {
      head = report;
    } else {
      for (final key in ['schemaVersion', 'thresholds']) {
        if (!_equal(head[key], report[key])) {
          throw ReportMergeException(
            'shard ${shard.shardRoot} has $key ${report[key]}, '
            'expected ${head[key]}',
          );
        }
      }
    }
    for (final MapEntry(:key, :value)
        in (report['files'] as Map<String, dynamic>).entries) {
      final path = rebase(key, shard.shardRoot);
      if (files.containsKey(path)) {
        throw ReportMergeException('$path is reported by two shards');
      }
      files[path] = value;
    }
  }
  return {
    ...?head,
    'files': files,
    'metrics': metricsOf(files),
    'failedFiles': failed,
  };
}

/// [key] as a `/` path relative to [shardRoot] when it lies under it.
String rebase(String key, String shardRoot) {
  final path = key.replaceAll(r'\', '/');
  final root = shardRoot.replaceAll(r'\', '/');
  final prefix = root.endsWith('/') ? root : '$root/';
  return path.toLowerCase().startsWith(prefix.toLowerCase())
      ? path.substring(prefix.length)
      : path;
}

/// Status counts and the mutation score over [files]. Score =
/// (killed + timeout) / (killed + survived + timeout), Survived including
/// NoCoverage, as in HISTORY.md.
Map<String, Object> metricsOf(Map<String, Object?> files) {
  final counts = <String, int>{};
  for (final file in files.values) {
    for (final m in (file as Map)['mutants'] as List) {
      counts.update(
        (m as Map)['status'] as String,
        (n) => n + 1,
        ifAbsent: () => 1,
      );
    }
  }
  int n(String s) => counts[s] ?? 0;
  final killed = n('Killed'),
      survived = n('Survived') + n('NoCoverage'),
      timeout = n('Timeout');
  final scored = killed + survived + timeout;
  return {
    'killed': killed,
    'survived': survived,
    'timeout': timeout,
    'compileErrors': n('CompileError'),
    'runtimeErrors': n('RuntimeError'),
    'totalMutants': counts.values.fold<int>(0, (a, b) => a + b),
    'mutationScore': scored == 0
        ? double.nan
        : (killed + timeout) * 100 / scored,
  };
}

bool _equal(Object? a, Object? b) {
  if (a is Map && b is Map) {
    return a.length == b.length &&
        a.keys.every((k) => b.containsKey(k) && _equal(a[k], b[k]));
  }
  return a == b;
}
