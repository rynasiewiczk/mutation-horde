import 'event_merge.dart';

/// A file is warned about when strictly more than this share of its mutants
/// are non-viable (CompileError) or runner failures (RuntimeError).
const viabilityThreshold = 0.25;

const _topMutators = 3;

/// The `warning` event lines for a merged [report]: per file, one when the
/// CompileError share of its mutants exceeds [viabilityThreshold] (naming the
/// mutators behind most of them), and one when the RuntimeError share does
/// (those mutants leave the score's denominator).
List<String> viabilityWarnings(Map<String, Object?> report) {
  final out = <String>[];
  final files = (report['files'] as Map? ?? const {}).cast<String, Object?>();
  for (final MapEntry(key: path, value: raw) in files.entries) {
    final mutants = ((raw as Map)['mutants'] as List? ?? const [])
        .cast<Map<String, Object?>>();
    if (mutants.isEmpty) continue;
    final total = mutants.length;
    final invalid = mutants.where((m) => m['status'] == 'CompileError');
    final broken = mutants.where((m) => m['status'] == 'RuntimeError');
    if (invalid.length / total > viabilityThreshold) {
      final counts = <String, int>{};
      for (final m in invalid) {
        final name = '${m['mutatorName'] ?? m['replacement'] ?? 'unknown'}';
        counts[name] = (counts[name] ?? 0) + 1;
      }
      final ranked = counts.entries.toList()
        ..sort((a, b) {
          final c = b.value.compareTo(a.value);
          return c != 0 ? c : a.key.compareTo(b.key);
        });
      final names = ranked
          .take(_topMutators)
          .map((e) => '${e.key} (${e.value})')
          .join(', ');
      out.add(
        warningEvent(
          '${invalid.length}/$total mutants do not compile; most from $names',
          source: path,
        ),
      );
    }
    if (broken.length / total > viabilityThreshold) {
      out.add(
        warningEvent(
          '${broken.length}/$total mutants hit runner failures and are '
          'excluded from the score',
          source: path,
        ),
      );
    }
  }
  return out;
}
