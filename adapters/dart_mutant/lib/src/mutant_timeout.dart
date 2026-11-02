/// Per-mutant timeout derived from a shard's measured green baseline, as
/// Stryker does (timeoutFactor 1.5, timeoutMS 5000): parallel shards slow
/// every test run, so a fixed timeout would turn survivors into Timeouts,
/// which count as detected. The configured timeout is the ceiling, and the
/// fallback when no baseline was measured.
const timeoutFactor = 1.5;
const timeoutConstant = Duration(seconds: 5);

Duration mutantTimeout({
  required Duration? baseline,
  required Duration ceiling,
}) {
  if (baseline == null) return ceiling;
  final derived = baseline * timeoutFactor + timeoutConstant;
  return derived < ceiling ? derived : ceiling;
}

/// [mutantTimeout] in whole seconds for dart_mutant's `-t`, rounded up so
/// the timeout is never shorter than derived.
int mutantTimeoutSeconds({
  required Duration? baseline,
  required int ceilingSeconds,
}) {
  final t = mutantTimeout(
    baseline: baseline,
    ceiling: Duration(seconds: ceilingSeconds),
  );
  return (t.inMilliseconds + 999) ~/ 1000;
}

/// The slowest green baseline across a run's shards. Shards measure their
/// baselines concurrently and the results vary widely (14 s next to 61 s on
/// the same tests), so every shard derives its timeout from the slowest one
/// rather than its own: a lucky fast baseline would otherwise give a tight
/// limit that a loaded mutant run crosses.
class SharedBaseline {
  Duration? _max;

  Duration? get value => _max;

  void record(Duration baseline) {
    final max = _max;
    if (max == null || baseline > max) _max = baseline;
  }
}
