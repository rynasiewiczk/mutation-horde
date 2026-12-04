import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

import '../../lib/src/diff.dart';
import '../../lib/src/ignore_rules.dart';
import '../../lib/src/reconcile.dart';
import '../../lib/src/shim_ignore.dart';

const _file = 'lib/a.dart';
const _source = 'bool f(int x) => (x < 1) && g();\n';

Map<String, dynamic> _reportMutant(
  int start,
  int end,
  String replacement, {
  String status = 'Killed',
  String mutator = 'Comparison: < → <=',
}) => {
  'id': 'same',
  'mutatorName': mutator,
  'replacement': replacement,
  'status': status,
  'location': {
    'start': position(_source, start),
    'end': position(_source, end),
  },
  'description': '$mutator: detail',
};

Map<String, dynamic> _report(List<Map<String, dynamic>> mutants) => {
  'schemaVersion': '1',
  'thresholds': {'high': 80, 'low': 60},
  'projectRoot': r'C:\work\app',
  'files': {
    r'lib\a.dart': {'language': 'dart', 'mutants': mutants},
  },
};

Map<String, dynamic> _tested(Edit edit, String status) => {
  'type': 'mutantTested',
  'file': edit.file,
  'mutant': edit.mutant(_source, status),
};

Edit _edit(String mutated) => minimalEdit(_file, _source, mutated);

String _mutated(int start, int end, String replacement) =>
    _source.substring(0, start) + replacement + _source.substring(end);

Reconciled _run(
  List<Map<String, dynamic>> mutants,
  List<Map<String, dynamic>> events, {
  ShimIgnores? ignores,
  String source = _source,
  bool audit = false,
  bool testsNarrowed = false,
}) => reconcile(
  report: _report(mutants),
  events: events,
  workspaceRoot: r'C:\work\app',
  readSource: (path) => path == _file ? source : throw StateError(path),
  ignores: ignores,
  audit: audit,
  testsNarrowed: testsNarrowed,
);

Map<String, dynamic> _only(Reconciled r) =>
    ((r.report['files'] as Map)[_file] as Map)['mutants'][0]
        as Map<String, dynamic>;

void main() {
  final lt = _source.indexOf('<');

  test('a matched report mutant takes the event id, location and mutator', () {
    final edit = _edit(_mutated(lt, lt + 1, '<='));
    final r = _run(
      [_reportMutant(lt, lt + 1, '<=')],
      [_tested(edit, 'Killed')],
    );
    final m = _only(r);
    expect(m['id'], edit.id);
    expect(m['mutatorName'], ' → =');
    expect(m['location'], edit.mutant(_source, 'Killed')['location']);
    expect(m['replacement'], '=');
    expect(m['status'], 'Killed');
    expect(m['description'], 'Comparison: < → <=: detail');
    expect(r.unmatchedEvents, isEmpty);
  });

  test('a Killed event carries its killedBy into the report mutant', () {
    final edit = _edit(_mutated(lt, lt + 1, '<='));
    final event = _tested(edit, 'Killed');
    (event['mutant'] as Map)['killedBy'] = ['test/a_test.dart: adds'];
    final m = _only(_run([_reportMutant(lt, lt + 1, '<=')], [event]));
    expect(m['killedBy'], ['test/a_test.dart: adds']);
  });

  test('report mutants sharing an edit each take their own killedBy', () {
    final edit = _edit(_mutated(lt, lt + 1, '<='));
    Map<String, dynamic> killed(String test) => {
      'type': 'mutantTested',
      'file': edit.file,
      'mutant': {
        ...edit.mutant(_source, 'Killed'),
        'killedBy': [test],
      },
    };
    final r = _run(
      [_reportMutant(lt, lt + 1, '<='), _reportMutant(lt, lt + 1, '<=')],
      [killed('test/a_test.dart: one'), killed('test/a_test.dart: two')],
    );
    final mutants = [
      for (final m
          in ((r.report['files'] as Map)[_file] as Map)['mutants'] as List)
        m as Map<String, dynamic>,
    ];
    expect(mutants.map((m) => m['killedBy']), [
      ['test/a_test.dart: one'],
      ['test/a_test.dart: two'],
    ]);
  });

  test('a Killed event without killedBy leaves the report mutant without', () {
    final edit = _edit(_mutated(lt, lt + 1, '<='));
    final m = _only(
      _run([_reportMutant(lt, lt + 1, '<=')], [_tested(edit, 'Killed')]),
    );
    expect(m.containsKey('killedBy'), isFalse);
  });

  test('a range that includes kept text matches in minimal-diff form', () {
    final open = _source.indexOf('(x');
    final close = _source.indexOf(')', open) + 1;
    // dart_mutant reports `(x < 1)` -> `(true)`; the shim sees `x < 1` -> `true`.
    final edit = _edit(_mutated(open, close, '(true)'));
    final r = _run(
      [
        _reportMutant(
          open,
          close,
          '(true)',
          mutator: 'Control: if(x) → if(true)',
        ),
      ],
      [_tested(edit, 'Survived')],
    );
    expect(_only(r)['id'], edit.id);
    expect(edit.replacement, 'true');
  });

  test(
    'a Killed mutant whose event saw a compile failure becomes CompileError',
    () {
      final edit = _edit(_mutated(lt, lt + 1, '<='));
      final m = _only(
        _run(
          [_reportMutant(lt, lt + 1, '<=')],
          [_tested(edit, 'CompileError')],
        ),
      );
      expect(m['status'], 'CompileError');
      expect(m['statusReason'], isNotEmpty);
    },
  );

  test('a Killed mutant the shim stopped at its timeout becomes Timeout', () {
    final edit = _edit(_mutated(lt, lt + 1, '<='));
    final m = _only(
      _run([_reportMutant(lt, lt + 1, '<=')], [_tested(edit, 'Timeout')]),
    );
    expect(m['status'], 'Timeout');
    expect(m['statusReason'], isNotEmpty);
  });

  test('a Survived mutant keeps its status whatever the event says', () {
    final edit = _edit(_mutated(lt, lt + 1, '<='));
    final m = _only(
      _run(
        [_reportMutant(lt, lt + 1, '<=', status: 'Survived')],
        [_tested(edit, 'Timeout')],
      ),
    );
    expect(m['status'], 'Survived');
  });

  test('a mutant with only mutantStarted matches through its id', () {
    final edit = _edit(_mutated(lt, lt + 1, '<='));
    final r = _run(
      [_reportMutant(lt, lt + 1, '<=', status: 'Timeout')],
      [
        {'type': 'mutantStarted', 'id': edit.id},
      ],
    );
    expect(_only(r)['id'], edit.id);
    expect(_only(r)['status'], 'Timeout');
  });

  test('an unmatched report mutant keeps its values and gets a unique id', () {
    final r = _run([
      _reportMutant(lt, lt + 1, '<='),
      _reportMutant(lt, lt + 1, '>'),
    ], []);
    final mutants =
        ((r.report['files'] as Map)[_file] as Map)['mutants'] as List;
    final ids = mutants.map((m) => (m as Map)['id']).toSet();
    expect(ids, hasLength(2));
    expect(ids, isNot(contains('same')));
    expect((mutants.first as Map)['mutatorName'], ' → =');
  });

  test('an event matching no report mutant is reported, not dropped', () {
    final edit = _edit(_mutated(lt, lt + 1, '>'));
    final r = _run(
      [_reportMutant(lt, lt + 1, '<=')],
      [_tested(edit, 'Killed')],
    );
    expect(r.unmatchedEvents, [edit.id]);
  });

  test(
    'normalisation adds source and / keys, keeps schemaVersion and projectRoot',
    () {
      final r = _run([_reportMutant(lt, lt + 1, '<=')], []);
      final files = r.report['files'] as Map;
      expect(files.keys, [_file]);
      expect((files[_file] as Map)['source'], _source);
      expect(r.report['schemaVersion'], '1');
      expect(r.report['projectRoot'], r'C:\work\app');
    },
  );

  test('an absolute file key becomes workspace-relative', () {
    final report = _report([_reportMutant(lt, lt + 1, '<=')]);
    report['files'] = {
      r'C:\work\app\lib\a.dart': (report['files'] as Map).values.single,
    };
    final r = reconcile(
      report: report,
      events: const [],
      workspaceRoot: r'C:\work\app',
      readSource: (_) => _source,
    );
    expect((r.report['files'] as Map).keys, [_file]);
  });

  test('a missing end location is derived from the matching event', () {
    final edit = _edit(_mutated(lt, lt + 1, '<='));
    final m = _reportMutant(lt, lt + 1, '<=');
    (m['location'] as Map).remove('end');
    final r = _run([m], [_tested(edit, 'Killed')]);
    expect(_only(r)['id'], edit.id);
    expect(r.unmatchedMutants, isEmpty);
  });

  test('a missing end with no event is filled and flagged', () {
    final m = _reportMutant(lt, lt + 1, '<=', status: 'Survived');
    (m['location'] as Map).remove('end');
    final r = _run([m], []);
    final out = _only(r);
    expect((out['location'] as Map)['end'], isNotNull);
    expect(out['statusReason'], contains('no end location'));
    expect(r.unmatchedMutants, [out['id']]);
  });

  test(
    'an unmatched Killed mutant becomes RuntimeError with no live result',
    () {
      final r = _run([_reportMutant(lt, lt + 1, '<=')], []);
      final out = _only(r);
      expect(out['status'], 'RuntimeError');
      expect(out['statusReason'], noLiveResultReason);
      expect(noLiveResultReason, 'no live result');
      expect(r.unmatchedMutants, [out['id']]);
    },
  );

  test('an unmatched Survived mutant stays Survived', () {
    final out = _only(
      _run([_reportMutant(lt, lt + 1, '<=', status: 'Survived')], []),
    );
    expect(out['status'], 'Survived');
  });

  test('a mutant gets the same mutatorName matched or unmatched', () {
    final edit = _edit(_mutated(lt, lt + 1, '<='));
    final matched = _only(
      _run([_reportMutant(lt, lt + 1, '<=')], [_tested(edit, 'Killed')]),
    );
    final unmatched = _only(_run([_reportMutant(lt, lt + 1, '<=')], []));
    expect(unmatched['mutatorName'], matched['mutatorName']);
    expect(unmatched['description'], matched['description']);
  });

  test('an unmatched Survived mutant is listed without a reason', () {
    final r = _run([_reportMutant(lt, lt + 1, '<=', status: 'Survived')], []);
    expect(_only(r)['statusReason'], isNull);
    expect(r.unmatchedMutants, hasLength(1));
  });

  group('two report mutants with the same edit', () {
    // dart_mutant emits some literal mutants twice with identical edits; the
    // shim tests each and gives both attempts the same id.
    late Edit edit;
    late Reconciled r;
    late List<Map<String, dynamic>> mutants;

    setUp(() {
      edit = _edit(_mutated(lt, lt + 1, '<='));
      r = _run(
        [
          _reportMutant(lt, lt + 1, '<='),
          _reportMutant(lt, lt + 1, '<=', status: 'Survived'),
        ],
        [_tested(edit, 'Timeout'), _tested(edit, 'Survived')],
      );
      mutants = [
        for (final m
            in ((r.report['files'] as Map)[_file] as Map)['mutants'] as List)
          m as Map<String, dynamic>,
      ];
    });

    test('take the shim attempts in report order', () {
      expect(mutants.map((m) => m['status']), ['Timeout', 'Survived']);
    });

    test('both count as matched, the second with a distinct id', () {
      expect(r.matched, 2);
      expect(mutants.map((m) => m['id']), [edit.id, '${edit.id}#2']);
      expect(r.unmatchedMutants, isEmpty);
      expect(r.unmatchedEvents, isEmpty);
    });

    test('neither is labelled as having no live event', () {
      final both = _run(
        [_reportMutant(lt, lt + 1, '<='), _reportMutant(lt, lt + 1, '<=')],
        [_tested(edit, 'Timeout'), _tested(edit, 'CompileError')],
      );
      final out =
          ((both.report['files'] as Map)[_file] as Map)['mutants'] as List;
      expect(out.map((m) => (m as Map)['status']), ['Timeout', 'CompileError']);
      for (final m in out) {
        expect(
          (m as Map)['statusReason'] ?? '',
          isNot(contains('no live event')),
        );
      }
    });
  });

  test('a single-mutant edit reconciles to its one attempt', () {
    final edit = _edit(_mutated(lt, lt + 1, '<='));
    final r = _run(
      [_reportMutant(lt, lt + 1, '<=')],
      [_tested(edit, 'Timeout')],
    );
    expect(r.matched, 1);
    expect(_only(r)['id'], edit.id);
    expect(_only(r)['status'], 'Timeout');
    expect(r.unmatchedEvents, isEmpty);
  });

  test('the report round-trips through JSON', () {
    final edit = _edit(_mutated(lt, lt + 1, '<='));
    final r = _run(
      [_reportMutant(lt, lt + 1, '<=')],
      [_tested(edit, 'Killed')],
    );
    expect(() => jsonEncode(r.report), returnsNormally);
  });

  test('non-ASCII mutator and description text is written as UTF-8', () {
    final edit = _edit(_mutated(lt, lt + 1, '<='));
    final mutant = _reportMutant(lt, lt + 1, '<=', mutator: 'Kraków: < → <=');
    final r = _run([mutant], [_tested(edit, 'Killed')]);

    // Written the way bin/adapter.dart writes the report file.
    final dir = Directory.systemTemp.createTempSync('reconcile_utf8');
    addTearDown(() => dir.deleteSync(recursive: true));
    final file = File('${dir.path}/report.json')
      ..writeAsStringSync(const JsonEncoder.withIndent('  ').convert(r.report));
    final bytes = file.readAsBytesSync();
    bool has(List<int> seq) {
      for (var i = 0; i + seq.length <= bytes.length; i++) {
        var all = true;
        for (var j = 0; j < seq.length && all; j++) {
          all = bytes[i + j] == seq[j];
        }
        if (all) return true;
      }
      return false;
    }

    expect(has([0xE2, 0x86, 0x92]), isTrue, reason: 'U+2192 as UTF-8');
    expect(has([0xC3, 0xB3]), isTrue, reason: 'U+00F3 as UTF-8');
    expect(has([0xC3, 0xA2, 0xE2, 0x80]), isFalse, reason: 'no mojibake');
    expect(_only(r)['description'], 'Kraków: < → <=: detail');
  });

  group('ignored mutants', () {
    // The marker covers line 2, the `<` comparison.
    const marked =
        'void f(int x) {\n  // mutation-ignore next-line : log only\n  g(x < 1);\n}\n';
    final at = marked.indexOf('<');
    final ignores = ShimIgnores(const []);
    Edit edit() => minimalEdit(
      _file,
      marked,
      marked.substring(0, at) + '<=' + marked.substring(at + 1),
    );
    Map<String, dynamic> reportMutant({String status = 'Killed'}) => {
      'id': 'same',
      'mutatorName': 'Comparison: < → <=',
      'replacement': '<=',
      'status': status,
      'location': {
        'start': position(marked, at),
        'end': position(marked, at + 1),
      },
    };
    Map<String, dynamic> ignoredEventFor(Edit e) =>
        ignoredEvent(e, marked, ignores)!.cast<String, dynamic>();
    Map<String, dynamic> tested(Edit e, String status) => {
      'type': 'mutantTested',
      'file': e.file,
      'mutant': e.mutant(marked, status),
    };
    Reconciled run(
      List<Map<String, dynamic>> mutants,
      List<Map<String, dynamic>> events, {
      ShimIgnores? with_,
    }) => _run(mutants, events, ignores: with_, source: marked);
    List<Map<String, dynamic>> all(Reconciled r) => [
      for (final m
          in ((r.report['files'] as Map)[_file] as Map)['mutants'] as List)
        m as Map<String, dynamic>,
    ];

    test('Killed with an Ignored event becomes Ignored with its reason', () {
      final r = run(
        [reportMutant()],
        [ignoredEventFor(edit())],
        with_: ignores,
      );
      final m = all(r).single;
      expect(m['status'], 'Ignored');
      expect(m['statusReason'], 'log only (ignored by $_file:2)');
      expect(r.ignoreGuardTripped, 0);
    });

    test('a duplicate edit takes Ignored for both copies', () {
      final e = ignoredEventFor(edit());
      final r = run([reportMutant(), reportMutant()], [e, e], with_: ignores);
      expect(all(r).map((m) => m['status']), ['Ignored', 'Ignored']);
      expect(all(r).map((m) => m['id']), [edit().id, '${edit().id}#2']);
    });

    test('a matched ignore with no Ignored event trips the guard', () {
      final r = run(
        [reportMutant(status: 'Survived')],
        [tested(edit(), 'Survived')],
        with_: ignores,
      );
      final m = all(r).single;
      expect(m['status'], 'RuntimeError');
      expect(m['statusReason'], startsWith(ignoreGuardReason));
      expect(m['statusReason'], contains('$_file:2'));
      expect(r.ignoreGuardTripped, 1);
    });

    test(
      'an unmatched report mutant that matches an ignore trips the guard',
      () {
        final r = run([reportMutant()], const [], with_: ignores);
        final m = all(r).single;
        expect(r.unmatchedMutants, hasLength(1));
        expect(m['status'], 'RuntimeError');
        expect(r.ignoreGuardTripped, 1);
      },
    );

    test(
      'a shim that started the mutant but sent no result trips the guard',
      () {
        // The shim emits no mutantTested when it could not tie the run to
        // one edit, or crashed; a covered mutant is then unverified.
        final r = run(
          [reportMutant()],
          [
            {'type': 'mutantStarted', 'id': edit().id},
          ],
          with_: ignores,
        );
        expect(all(r).single['status'], 'RuntimeError');
        expect(r.ignoreGuardTripped, 1);
      },
    );

    test('an Ignored event wins over a non-Killed report status', () {
      // The shim exits non-zero without running tests, so a report status
      // other than Killed (e.g. dart_mutant's own Timeout) is not a result.
      final r = run(
        [reportMutant(status: 'Timeout')],
        [ignoredEventFor(edit())],
        with_: ignores,
      );
      expect(all(r).single['status'], 'Ignored');
    });

    test(
      'audit: a matched Killed mutant says its ignore is no longer needed',
      () {
        final r = _run(
          [reportMutant()],
          [tested(edit(), 'Killed')],
          ignores: ignores,
          source: marked,
          audit: true,
        );
        final m = all(r).single;
        expect(m['status'], 'Killed');
        expect(m['statusReason'], 'ignore $_file:2 no longer needed');
        expect(r.ignoreGuardTripped, 0);
      },
    );

    test(
      'audit: a matched Timeout mutant keeps Timeout and is not proven',
      () {
        final r = _run(
          [reportMutant()],
          [tested(edit(), 'Timeout')],
          ignores: ignores,
          source: marked,
          audit: true,
        );
        final m = all(r).single;
        expect(m['status'], 'Timeout');
        expect(
          m['statusReason'],
          'ignore $_file:2 (timed out, not proven)',
        );
        expect(r.ignoreGuardTripped, 0);
      },
    );

    test('audit: a matched NoCoverage mutant is not reached', () {
      final r = _run(
        [reportMutant(status: 'Survived')],
        [tested(edit(), 'NoCoverage')],
        ignores: ignores,
        source: marked,
        audit: true,
      );
      final m = all(r).single;
      expect(m['status'], 'NoCoverage');
      expect(m['statusReason'], isNot(contains('still needed')));
    });

    test(
      'audit: a matched CompileError or RuntimeError mutant is not audited',
      () {
        for (final status in ['CompileError', 'RuntimeError']) {
          final r = _run(
            [reportMutant()],
            [tested(edit(), status)],
            ignores: ignores,
            source: marked,
            audit: true,
          );
          final m = all(r).single;
          expect(m['status'], status, reason: status);
          expect(
            '${m['statusReason'] ?? ''}',
            allOf(contains('not audited'), isNot(contains('still needed'))),
            reason: status,
          );
          expect(r.ignoreGuardTripped, 0, reason: status);
        }
      },
    );

    test('audit: a matched Survived mutant stays Survived, still needed', () {
      final r = _run(
        [reportMutant(status: 'Survived')],
        [tested(edit(), 'Survived')],
        ignores: ignores,
        source: marked,
        audit: true,
      );
      final m = all(r).single;
      expect(m['status'], 'Survived');
      expect(m['statusReason'], 'ignore $_file:2 still needed');
      expect(r.ignoreGuardTripped, 0);
    });

    for (final c in const [
      ['Killed', 'noLongerNeeded'],
      ['Survived', 'stillNeeded'],
      ['NoCoverage', 'uncovered'],
      ['CompileError', 'inconclusive'],
      ['RuntimeError', 'inconclusive'],
      ['Timeout', 'inconclusive'],
    ]) {
      test('audit: a matched ${c[0]} mutant gets verdict ${c[1]}', () {
        final r = _run(
          [reportMutant(status: c[0] == 'Survived' ? 'Survived' : 'Killed')],
          [tested(edit(), c[0])],
          ignores: ignores,
          source: marked,
          audit: true,
        );
        final m = all(r).single;
        expect(m['status'], c[0]);
        expect(m['auditVerdict'], c[1]);
        expect(r.ignoreGuardTripped, 0);
      });
    }

    test('audit: a Killed with no live event is inconclusive', () {
      final r = _run(
        [reportMutant()],
        const [],
        ignores: ignores,
        source: marked,
        audit: true,
      );
      final m = all(r).single;
      expect(m['status'], 'RuntimeError');
      expect(m['auditVerdict'], 'inconclusive');
      expect(m['statusReason'], isNot(contains('no longer needed')));
      expect(m['statusReason'], startsWith('ignore '));
      expect(m['statusReason'], endsWith(noLiveResultReason));
    });

    test('audit: a rule id ignores mutator order and empty patterns', () {
      String idOf(String mutators) => parseIgnoreRules(
        '{"rules": [{"path": "lib/a.dart", "mutators": $mutators, "reason": "r"}]}',
      ).rules.single.auditId;
      expect(idOf('["b", "a"]'), idOf('["a", " b ", ""]'));
      expect(idOf('["b", "a"]'), endsWith('mutators=a,b'));
    });

    test('audit with narrowed tests: Survived is inconclusive', () {
      final r = _run(
        [reportMutant(status: 'Survived')],
        [tested(edit(), 'Survived')],
        ignores: ignores,
        source: marked,
        audit: true,
        testsNarrowed: true,
      );
      final m = all(r).single;
      expect(m['status'], 'Survived');
      expect(m['auditVerdict'], 'inconclusive');
      expect(m['statusReason'], isNot(contains('still needed')));
    });

    test('audit with narrowed tests: Killed stays noLongerNeeded', () {
      final r = _run(
        [reportMutant()],
        [tested(edit(), 'Killed')],
        ignores: ignores,
        source: marked,
        audit: true,
        testsNarrowed: true,
      );
      expect(all(r).single['auditVerdict'], 'noLongerNeeded');
    });

    test('audit: an Ignored mutant is inconclusive and counted', () {
      final r = _run(
        [reportMutant()],
        [ignoredEventFor(edit())],
        ignores: ignores,
        source: marked,
        audit: true,
      );
      final m = all(r).single;
      expect(m['status'], 'Ignored');
      expect(m['auditVerdict'], 'inconclusive');
      expect(r.auditIgnored, 1);
    });

    test('audit: a Pending mutant has no verdict', () {
      final r = _run(
        [reportMutant(status: 'Pending')],
        const [],
        ignores: ignores,
        source: marked,
        audit: true,
      );
      expect(all(r).single.containsKey('auditVerdict'), isFalse);
    });

    test('audit: a matched mutant names its marker as auditIgnore', () {
      final r = _run(
        [reportMutant()],
        [tested(edit(), 'Killed')],
        ignores: ignores,
        source: marked,
        audit: true,
      );
      expect(all(r).single['auditIgnore'], '$_file:2');
    });

    test('audit: a backslash workspace path with spaces gives a / id', () {
      final r = reconcile(
        report: {
          'files': {
            r'C:\my ws\lib\a.dart': {
              'language': 'dart',
              'mutants': [reportMutant()],
            },
          },
        },
        events: [tested(edit(), 'Killed')],
        workspaceRoot: r'C:\my ws',
        readSource: (path) => marked,
        ignores: ignores,
        audit: true,
      );
      expect(all(r).single['auditIgnore'], '$_file:2');
    });

    test('audit: a config rule id survives a rule inserted above it', () {
      final ruleText = (String extra) =>
          '{"rules": [$extra{"path": "lib/a.dart", "reason": "generated"}]}';
      String idWith(String extra) {
        final rules = parseIgnoreRules(ruleText(extra)).rules;
        final r = _run(
          [_reportMutant(lt, lt + 1, '<=')],
          [_tested(_edit(_mutated(lt, lt + 1, '<=')), 'Killed')],
          ignores: ShimIgnores(rules),
          audit: true,
        );
        return _only(r)['auditIgnore'] as String;
      }

      final before = idWith('');
      expect(before, startsWith(ignoreRulesFileName));
      expect(idWith('{"path": "other/**", "reason": "x"},'), before);
    });

    test('non-audit run: no mutant carries an auditIgnore', () {
      final r = run(
        [reportMutant(status: 'Survived')],
        [ignoredEventFor(edit())],
        with_: ignores,
      );
      expect(all(r).single.containsKey('auditIgnore'), isFalse);
    });

    test('non-audit run: no mutant carries an auditVerdict', () {
      final r = run(
        [reportMutant(status: 'Survived')],
        [ignoredEventFor(edit())],
        with_: ignores,
      );
      expect(all(r).single.containsKey('auditVerdict'), isFalse);
    });

    test('audit: an unmatched mutant is left alone', () {
      final r = _run(
        [_reportMutant(lt, lt + 1, '<=')],
        [_tested(_edit(_mutated(lt, lt + 1, '<=')), 'Killed')],
        ignores: ignores,
        audit: true,
      );
      expect(_only(r)['statusReason'], isNull);
      expect(_only(r).containsKey('auditVerdict'), isFalse);
    });

    test('ignores disabled: no guard and no override', () {
      final r = run(
        [reportMutant(status: 'Survived')],
        [tested(edit(), 'Survived')],
      );
      expect(all(r).single['status'], 'Survived');
      expect(r.ignoreGuardTripped, 0);
    });

    test('CompileError and Timeout overrides are unchanged', () {
      final r = run(
        [reportMutant()],
        [tested(edit(), 'CompileError')],
        with_: ShimIgnores(const []),
      );
      // Matched by the marker but carries a CompileError event: still the
      // guard, since an ignored mutant must never reach the tests.
      expect(all(r).single['status'], 'RuntimeError');
      final plain = _run(
        [_reportMutant(lt, lt + 1, '<=')],
        [_tested(_edit(_mutated(lt, lt + 1, '<=')), 'CompileError')],
        ignores: ShimIgnores(const []),
      );
      expect(_only(plain)['status'], 'CompileError');
    });
  });

  test('ignoreGuardCount counts only guard RuntimeErrors', () {
    expect(
      ignoreGuardCount({
        'files': {
          'a': {
            'mutants': [
              {
                'status': 'RuntimeError',
                'statusReason': '$ignoreGuardReason x:1',
              },
              {'status': 'RuntimeError', 'statusReason': 'other'},
              {'status': 'Ignored', 'statusReason': 'r'},
            ],
          },
        },
      }),
      1,
    );
  });

  test('a NoCoverage event no report mutant takes does not leave a Killed', () {
    final edit = _edit(_mutated(lt, lt + 1, '<='));
    final event = {
      'type': 'mutantTested',
      'file': _file,
      'mutant': {...edit.mutant(_source, 'NoCoverage')},
    };
    // The report entry sits elsewhere, so the event is never matched.
    final r = _run([_reportMutant(lt + 5, lt + 6, '<=')], [event]);
    final m = _only(r);
    expect(m['status'], isNot('Killed'));
    expect(m['status'], 'RuntimeError');
    expect(m['statusReason'], unappliedReason);
    expect(unappliedCount(r.report), 1);
  });

  group('out-of-scope mutants', () {
    test(
      'a report mutant the shim skipped as outside the hunks is dropped',
      () {
        final skipped = _edit(_mutated(lt, lt + 1, '<='));
        final amp = _source.indexOf('&&');
        final kept = _edit(_mutated(amp, amp + 2, '||'));
        final r = reconcile(
          report: _report([
            _reportMutant(lt, lt + 1, '<='),
            _reportMutant(amp, amp + 2, '||'),
          ]),
          events: [_tested(kept, 'Survived')],
          outOfScope: [skipped],
          workspaceRoot: r'C:\work\app',
          readSource: (_) => _source,
        );
        final ms =
            ((r.report['files'] as Map)[_file] as Map)['mutants'] as List;
        expect(ms, hasLength(1));
        expect((ms.single as Map)['id'], kept.id);
        expect(r.unmatchedMutants, isEmpty);
      },
    );
  });
}
