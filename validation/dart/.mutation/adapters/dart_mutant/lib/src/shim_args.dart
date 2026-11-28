/// The `flutter` argv the shim runs for dart_mutant's `dart test` [args].
/// `MUTATION_TEST_CONCURRENCY` in [env] caps flutter test's own parallelism
/// so N shards side by side do not oversubscribe the cores.
List<String> flutterTestArgs(
  List<String> args,
  Iterable<String> tests,
  Map<String, String> env,
) {
  final concurrency = int.tryParse(env['MUTATION_TEST_CONCURRENCY'] ?? '');
  return [
    'test',
    if (concurrency != null && concurrency >= 1) '--concurrency=$concurrency',
    ..._withoutReporter(args.skip(1)),
    // After dart_mutant's own `--reporter=compact` (dropped above): the last
    // reporter flag wins, and classification needs the json event stream.
    '-r',
    'json',
    ...tests,
  ];
}

/// [args] minus any reporter option: dart_mutant passes `--reporter=compact`,
/// which would override the json reporter the shim parses.
Iterable<String> _withoutReporter(Iterable<String> args) sync* {
  final it = args.iterator;
  while (it.moveNext()) {
    final a = it.current;
    if (a == '--reporter' || a == '-r') {
      it.moveNext();
    } else if (!a.startsWith('--reporter=') &&
        !(a.startsWith('-r') && !a.startsWith('--') && a.length > 2)) {
      yield a;
    }
  }
}
