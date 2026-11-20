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
    ...args.skip(1),
    // After dart_mutant's own `--reporter=compact`: the last reporter flag
    // wins, and classification needs the json event stream.
    '-r',
    'json',
    ...tests,
  ];
}
