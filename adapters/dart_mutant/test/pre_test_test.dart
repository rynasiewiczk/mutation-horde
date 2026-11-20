import 'package:test/test.dart';

import '../lib/src/diff.dart';
import '../lib/src/pre_test.dart';
import '../lib/src/shim_ignore.dart';

const _file = 'lib/a.dart';
const _source = '''
bool f(int a, int b) {
  // mutation-ignore next-line : log only
  log(a < b);
  return a > b;
}
''';

Edit _edit(String from, String to) {
  final at = _source.indexOf(from);
  return minimalEdit(
    _file,
    _source,
    _source.substring(0, at) + to + _source.substring(at + from.length),
  );
}

MutatorSelection _sel(String json) => MutatorSelection.parse(json);

ShimIgnores _ignores() => loadShimIgnores({
  ignoreFileEnv: '/abs/mutation-ignore.json',
}, read: (path) => '{"rules": []}')!;

void main() {
  final lt = _edit('<', '<=');
  final gt = _edit(' > ', ' >= ');

  test('an excluded mutator is dropped before its tests run', () {
    final s = _sel('{"exclude":["<→<="]}');
    expect(preTest(lt, _source, selection: s), isA<DropMutant>());
    expect(preTest(gt, _source, selection: s), isA<RunMutant>());
  });

  test('an include matching nothing drops every mutant', () {
    final s = _sel('{"include":["Nonsense"]}');
    expect(preTest(lt, _source, selection: s), isA<DropMutant>());
    expect(preTest(gt, _source, selection: s), isA<DropMutant>());
  });

  test('no selection runs every mutant', () {
    expect(preTest(lt, _source), isA<RunMutant>());
    expect(preTest(gt, _source), isA<RunMutant>());
  });

  test('an excluded mutant is dropped even where an ignore covers it', () {
    final s = _sel('{"exclude":["<→<="]}');
    expect(
      preTest(lt, _source, selection: s, ignores: _ignores()),
      isA<DropMutant>(),
    );
  });

  test('ignore markers still apply to the mutants the selection keeps', () {
    final s = _sel('{"include":["<→*"]}');
    final decision = preTest(lt, _source, selection: s, ignores: _ignores());
    expect(decision, isA<SkipMutant>());
    final mutant = (decision as SkipMutant).event['mutant'] as Map;
    expect(mutant['status'], 'Ignored');
  });
}
