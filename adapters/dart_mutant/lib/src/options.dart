import 'diff.dart';

/// The adapter's argv. The layout (lib dir, test dir, package name, excludes)
/// comes from the caller's config, never from literals here.
class Options {
  Options._(this._values, this.excludes, this.nested, this.extra);

  final Map<String, String> _values;
  final List<String> excludes;
  final bool nested;

  /// dart_mutant arguments after `--`.
  final List<String> extra;

  String get lib => _values['--lib']!;
  String get testDir => _values['--test-dir']!;
  String get package => _values['--package']!;
  String get report => _values['--report']!;
  String? get events => _values['--events'];
  String? get history => _values['--history'];
  int get timeout => int.parse(_values['--timeout'] ?? '120');

  /// The `--timeout` cap the caller passed, or null when it left it to the
  /// adapter default; recorded in HISTORY.md so scores stay comparable.
  int? get timeoutSetting => int.tryParse(_values['--timeout'] ?? '');

  /// The last `--sample N` (or `--sample=N`) among the dart_mutant arguments
  /// (a per-file sample size), or null when the run is not sampled or the value is not a whole number.
  int? get sampleSetting {
    int? found;
    for (var i = 0; i < extra.length; i++) {
      final arg = extra[i];
      if (arg == '--sample') {
        found = i + 1 < extra.length ? int.tryParse(extra[i + 1]) : null;
      } else if (arg.startsWith('--sample=')) {
        found = int.tryParse(arg.substring('--sample='.length));
      }
    }
    return found;
  }

  /// Shard count: how many dart_mutant processes run side by side.
  int get jobs => int.parse(_values['--jobs'] ?? '1');

  /// Each shard runs dart_mutant single-threaded; parallelism comes from
  /// [jobs] shards, never from dart_mutant's own workers.
  static const perShardWorkers = 1;

  /// flutter test concurrency per shard: the [cores] split across [jobs]
  /// shards, at least 1.
  int testConcurrency(int cores) => cores ~/ jobs < 1 ? 1 : cores ~/ jobs;

  /// The id of the one mutant to test (`--mutant`), or null for a whole run.
  /// With it set the run mutates the real tree in place.
  String? get mutantId => _values['--mutant'];

  /// The text the mutant's span must still hold (`--original`); required
  /// with `--mutant` so a file edited since the run is refused.
  String? get mutantOriginal => _values['--original'];

  /// The JSON file of flaky test ids the run before this one found
  /// (`--flaky`), for a single-mutant run whose baseline must tolerate them.
  String? get flakyFile => _values['--flaky'];

  /// Comma-separated files or folders, workspace-relative.
  List<String> get targets => _split(_values['--target']!, ',');

  /// `;`-separated test files. Never empty: [parse] rejects a run without
  /// tests rather than fall back to the whole test dir.
  List<String> get tests => _split(_values['--tests'] ?? '', ';');

  static const _valued = {
    '--lib',
    '--test-dir',
    '--package',
    '--target',
    '--tests',
    '--timeout',
    '--jobs',
    '--events',
    '--report',
    '--history',
    '--mutant',
    '--original',
    '--flaky',
  };
  static const _required = [
    '--lib',
    '--test-dir',
    '--package',
    '--target',
    '--tests',
    '--report',
  ];

  static Options parse(List<String> args) {
    final values = <String, String>{};
    final excludes = <String>[];
    var nested = true;
    var extra = <String>[];
    for (var i = 0; i < args.length; i++) {
      final arg = args[i];
      if (arg == '--') {
        extra = args.sublist(i + 1);
        break;
      }
      if (arg == '--no-recursive') {
        nested = false;
        continue;
      }
      if (arg != '--exclude' && !_valued.contains(arg)) {
        throw FormatException('Unknown arg: $arg');
      }
      if (i + 1 >= args.length) throw FormatException('$arg needs a value.');
      final value = args[++i];
      if (arg == '--exclude') {
        excludes.add(value);
      } else {
        values[arg] = value;
      }
    }
    for (final name in _required) {
      if (!values.containsKey(name))
        throw FormatException('$name is required.');
    }
    if (_split(values['--tests'] ?? '', ';').isEmpty) {
      throw FormatException(
        values.containsKey('--mutant')
            ? '--tests: the mutant has no coveredBy tests, nothing to run (never falls back to the whole suite).'
            : '--tests: no related tests, nothing to run (never falls back to the whole suite).',
      );
    }
    if (values.containsKey('--mutant')) {
      if (!values.containsKey('--original')) {
        throw const FormatException(
          '--original is required with --mutant (the text the span must hold).',
        );
      }
      final file = Edit.fromId(values['--mutant']!)?.file;
      if (file == null) {
        throw const FormatException('--mutant: not a mutant id.');
      }
      if (file.startsWith('/') ||
          file.contains(r'\') ||
          file.contains(':') ||
          file.split('/').contains('..')) {
        throw const FormatException(
          '--mutant: the file must be a relative path inside the package.',
        );
      }
    }
    final timeout = values['--timeout'];
    if (timeout != null && int.tryParse(timeout) == null) {
      throw const FormatException('--timeout: need whole seconds.');
    }
    final jobs = values['--jobs'];
    if (jobs != null && (int.tryParse(jobs) ?? 0) < 1) {
      throw const FormatException('--jobs: need a whole number >= 1.');
    }
    return Options._(values, excludes, nested, extra);
  }

  static List<String> _split(String s, String sep) => [
    for (final p in s.split(sep))
      if (p.trim().isNotEmpty) p.trim(),
  ];
}

/// Environment variable carrying the baseline runs per shard.
const baselineRunsEnv = 'MUTATION_BASELINE_RUNS';

/// Default baseline runs per shard; two let flaky tests show.
const defaultBaselineRuns = 2;

/// Baseline runs per shard from [env]: [defaultBaselineRuns] when unset,
/// otherwise a whole number >= 1. Throws [FormatException] otherwise, rather
/// than run no baseline and report green.
int baselineRunsFrom(Map<String, String> env) {
  final raw = env[baselineRunsEnv];
  if (raw == null || raw.trim().isEmpty) return defaultBaselineRuns;
  final n = int.tryParse(raw.trim());
  if (n == null || n < 1) {
    throw FormatException('$baselineRunsEnv: need a whole number >= 1.');
  }
  return n;
}
