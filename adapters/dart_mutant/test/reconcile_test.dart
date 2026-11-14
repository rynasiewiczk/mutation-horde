import 'dart:convert';
import 'dart:io';

import 'package:test/test.dart';

import '../lib/src/diff.dart';
import '../lib/src/reconcile.dart';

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
  List<Map<String, dynamic>> events,
) => reconcile(
  report: _report(mutants),
  events: events,
  workspaceRoot: r'C:\work\app',
  readSource: (path) => path == _file ? _source : throw StateError(path),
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
    expect((mutants.first as Map)['mutatorName'], 'Comparison: < → <=');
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

  test('an unmatched Killed mutant is listed and flagged as unverified', () {
    final r = _run([_reportMutant(lt, lt + 1, '<=')], []);
    final out = _only(r);
    expect(out['status'], 'Killed');
    expect(out['statusReason'], contains('compile error is not ruled out'));
    expect(r.unmatchedMutants, [out['id']]);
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
}
