import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/dart_mutant_worker.dart';
import '../lib/src/diff.dart';
import '../lib/src/shim_ignore.dart';

const _file = 'lib/a.dart';
const _baseline = '''
void f(int a, int b) {
  // mutation-ignore next-line : log only
  log(a < b);
  g(a > b);
}
''';

Edit _edit(String source, String from, String to) {
  final at = source.indexOf(from);
  return minimalEdit(
    _file,
    source,
    source.substring(0, at) + to + source.substring(at + from.length),
  );
}

ShimIgnores _load(String? rules) => loadShimIgnores({
  ignoreFileEnv: '/abs/mutation-ignore.json',
}, read: (path) => rules)!;

void main() {
  group('an inherited rules file in an audit run', () {
    String? read(String path) => '{"version": 1, "rules": []}';

    test('is not loaded when the run is an audit', () {
      final env = {ignoreFileEnv: '/inherited/i.json', auditEnv: '1'};
      expect(loadShimIgnores(env, read: read), isNull);
    });

    test('is loaded as before on a normal run', () {
      final env = {ignoreFileEnv: '/inherited/i.json'};
      expect(loadShimIgnores(env, read: read), isNotNull);
    });

    test('absent, nothing is loaded', () {
      expect(loadShimIgnores({auditEnv: '1'}, read: read), isNull);
      expect(loadShimIgnores(const {}, read: read), isNull);
    });

    test('the shard environment marks an audit run for the shim', () {
      Map<String, String> env({required bool audit}) => shardEnvironment(
        path: '',
        shimDir: '/shim',
        tests: const [],
        eventsPath: '/tmp/e',
        lib: 'lib',
        timeoutSeconds: 1,
        testConcurrency: 1,
        ignoreFile: null,
        audit: audit,
      );
      expect(auditRequested(env(audit: true)), isTrue);
      expect(env(audit: false).containsKey(auditEnv), isFalse);
    });
  });

  group('shardEnvironment', () {
    Map<String, String> env(String? ignoreFile, {bool audit = false}) =>
        shardEnvironment(
          path: '/usr/bin',
          shimDir: '/shim',
          tests: const ['test/a_test.dart'],
          eventsPath: '/tmp/shard0.ndjson',
          lib: 'lib',
          timeoutSeconds: 30,
          testConcurrency: 2,
          ignoreFile: ignoreFile,
          audit: audit,
        );

    test('an audit run leaves the rules file out, so every test runs', () {
      final e = env('C:/work/app/mutation-ignore.json', audit: true);
      expect(e.containsKey(ignoreFileEnv), isFalse);
    });

    test('auditRequested reads MUTATION_AUDIT=1 only', () {
      expect(auditRequested({auditEnv: '1'}), isTrue);
      expect(auditRequested({auditEnv: '0'}), isFalse);
      expect(auditRequested(const {}), isFalse);
    });

    test('carries the rules file as an absolute path', () {
      expect(
        env('C:/work/app/mutation-ignore.json')[ignoreFileEnv],
        'C:/work/app/mutation-ignore.json',
      );
    });

    test('a relative rules path is rejected', () {
      expect(() => env('mutation-ignore.json'), throwsArgumentError);
    });

    test('no rules file leaves the variable out', () {
      expect(env(null).containsKey(ignoreFileEnv), isFalse);
    });

    test('every shard copy gets the same real-tree path', () {
      String? forShard(int k) => shardEnvironment(
        path: '',
        shimDir: '/shim',
        tests: const [],
        eventsPath: '/tmp/shard$k.ndjson',
        lib: 'lib',
        timeoutSeconds: 30,
        testConcurrency: 1,
        ignoreFile: '/work/app/mutation-ignore.json',
      )[ignoreFileEnv];
      expect([
        forShard(0),
        forShard(1),
      ], everyElement('/work/app/mutation-ignore.json'));
    });
  });

  group('loadShimIgnores', () {
    test('variable absent: ignores disabled', () {
      expect(loadShimIgnores(const {}, read: (_) => '{}'), isNull);
    });

    test('variable set but file missing: no rules, markers still apply', () {
      final s = loadShimIgnores({
        ignoreFileEnv: '/abs/mutation-ignore.json',
      }, read: (_) => null)!;
      expect(s.rules, isEmpty);
    });
  });

  group('ignoredEvent', () {
    test(
      'a marked mutant yields mutantTested Ignored with reason and source',
      () {
        final edit = _edit(_baseline, 'a < b', 'a <= b');
        final e = ignoredEvent(edit, _baseline, _load(null))!;
        expect(e['type'], 'mutantTested');
        expect(e['file'], _file);
        expect(e['source'], '$_file:2');
        final m = e['mutant'] as Map<String, Object?>;
        expect(m['id'], edit.id);
        expect(m['status'], 'Ignored');
        expect(m['statusReason'], 'log only (ignored by $_file:2)');
        expect(jsonDecode(jsonEncode(e)), isA<Map<String, dynamic>>());
      },
    );

    test('a rule-matched mutant names the rule', () {
      final edit = _edit(_baseline, 'a > b', 'a >= b');
      final s = _load(
        jsonEncode({
          'rules': [
            {'path': 'lib/**', 'reason': 'whole lib'},
          ],
        }),
      );
      final e = ignoredEvent(edit, _baseline, s)!;
      expect(e['source'], 'mutation-ignore.json#0');
    });

    test('an unmatched mutant yields no event, so its tests run', () {
      final edit = _edit(_baseline, 'a > b', 'a >= b');
      expect(ignoredEvent(edit, _baseline, _load(null)), isNull);
    });

    test('ignores disabled: no event even on a marked line', () {
      final edit = _edit(_baseline, 'a < b', 'a <= b');
      expect(ignoredEvent(edit, _baseline, null), isNull);
    });

    test('markers come from the baseline, not the mutated text', () {
      // A mutant that rewrites the marker comment (the shim sees the file
      // on disk mid-mutation) must not change which ignore applies.
      final edit = _edit(_baseline, 'a < b', 'a <= b');
      final stripped = _baseline.replaceFirst('mutation-ignore', 'note');
      expect(ignoredEvent(edit, _baseline, _load(null)), isNotNull);
      expect(ignoredEvent(edit, stripped, _load(null)), isNull);
    });
  });

  group('snapshotIgnoreFile', () {
    late Directory dir;
    setUp(() => dir = Directory.systemTemp.createTempSync('snapshot_ignore'));
    tearDown(() => dir.deleteSync(recursive: true));

    test('an edit to the real file after the snapshot changes nothing', () {
      final real = File('${dir.path}/mutation-ignore.json')
        ..writeAsStringSync('{"rules": []}');
      final scratch = Directory('${dir.path}/scratch')..createSync();
      final copy = snapshotIgnoreFile(real.path, scratch.path);
      real.writeAsStringSync('{"rules": [{"path": "lib/**", "reason": "r"}]}');
      expect(File(copy).readAsStringSync(), '{"rules": []}');
      expect(copy, isNot(startsWith('mutation-ignore')));
    });

    test('a missing real file gives a path with no file', () {
      final scratch = Directory('${dir.path}/scratch')..createSync();
      final copy = snapshotIgnoreFile('${dir.path}/absent.json', scratch.path);
      expect(File(copy).existsSync(), isFalse);
    });
  });

  group('mutator selection', () {
    const source = 'bool f(int a, int b) => a < b && a > b;\n';
    final lt = _edit(source, '<', '<=');
    final gt = _edit(source, ' > ', ' >= ');

    MutatorSelection sel(String json) => MutatorSelection.parse(json);

    test('no selection keeps every mutant', () {
      expect(mutatorExcluded(lt, source, null), isFalse);
      expect(mutatorExcluded(lt, source, sel('{}')), isFalse);
    });

    test('an excluded mutator is dropped and the others stay', () {
      final s = sel('{"exclude":["<→<="]}');
      expect(mutatorExcluded(lt, source, s), isTrue);
      expect(mutatorExcluded(gt, source, s), isFalse);
    });

    test('an include list keeps only matching mutators', () {
      final s = sel('{"include":[">→*"]}');
      expect(mutatorExcluded(gt, source, s), isFalse);
      expect(mutatorExcluded(lt, source, s), isTrue);
    });

    test('exclude wins over include', () {
      final s = sel('{"include":["*"],"exclude":["<→<="]}');
      expect(mutatorExcluded(lt, source, s), isTrue);
      expect(mutatorExcluded(gt, source, s), isFalse);
    });

    test('an include list matching nothing excludes every mutant', () {
      final s = sel('{"include":["nothing→nothing"]}');
      expect(mutatorExcluded(lt, source, s), isTrue);
      expect(mutatorExcluded(gt, source, s), isTrue);
    });

    test('fromEnv reads MUTATION_MUTATORS and is null when unset', () {
      expect(MutatorSelection.fromEnv(const {}), isNull);
      final s = MutatorSelection.fromEnv({mutatorsEnv: '{"exclude":["a"]}'});
      expect(s!.exclude, ['a']);
      expect(s.include, isEmpty);
    });

    test('a non-string glob is a FormatException, not a cast error', () {
      expect(
        () => MutatorSelection.parse('{"exclude":[1]}'),
        throwsFormatException,
      );
      expect(
        () => MutatorSelection.parse('{"include":"x"}'),
        throwsFormatException,
      );
    });

    test('malformed JSON throws rather than testing every mutant', () {
      expect(() => MutatorSelection.parse('[]'), throwsFormatException);
    });

    test('an unreadable MUTATION_MUTATORS filters nothing and is reported', () {
      for (final bad in ['{', '[]', '{"exclude":[1]}', '{"include":"x"}']) {
        final env = {mutatorsEnv: bad};
        expect(MutatorSelection.fromEnv(env), isNull, reason: bad);
        expect(MutatorSelection.problem(env), contains(mutatorsEnv));
        expect(
          mutatorExcluded(lt, source, MutatorSelection.fromEnv(env)),
          isFalse,
        );
      }
      expect(MutatorSelection.problem(const {}), isNull);
      expect(MutatorSelection.problem({mutatorsEnv: '{}'}), isNull);
    });

    test('mutatorHits names the globs a mutant matches', () {
      final s = sel('{"include":["<→*","x→y"],"exclude":["<→<="]}');
      expect(mutatorHits(lt, source, s), ['include:<→*', 'exclude:<→<=']);
      expect(mutatorHits(gt, source, s), isEmpty);
    });

    test('a glob that matched no mutant is a warning, the others are not', () {
      final s = sel('{"include":["<→*","Nonsense"],"exclude":["nope"]}');
      final warnings = unmatchedMutatorWarnings(s, [
        ...mutatorHits(lt, source, s),
      ]).map((w) => jsonDecode(w) as Map).toList();
      expect(warnings.map((w) => w['type']).toSet(), {'warning'});
      expect(warnings, hasLength(2));
      expect(
        warnings[0]['message'],
        "mutator 'Nonsense' in mutators.include: "
        'it matched no mutant in this run',
      );
      expect(
        warnings[1]['message'],
        "mutator 'nope' in mutators.exclude: "
        'it matched no mutant in this run',
      );
    });

    test('ignore rules still apply to the mutants that remain', () {
      final ignores = _load('{"rules":[{"path":"lib/**","reason":"r"}]}');
      final s = sel('{"exclude":["<→<="]}');
      expect(mutatorExcluded(gt, source, s), isFalse);
      expect(ignoredEvent(gt, source, ignores), isNotNull);
    });
  });
}
