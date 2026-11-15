import 'dart:convert';

import 'package:test/test.dart';

import '../../lib/src/viability.dart';

Map<String, Object?> _report(Map<String, int> counts, {String? mutator}) => {
  'files': {
    'lib/a.dart': {
      'mutants': [
        for (final e in counts.entries)
          for (var i = 0; i < e.value; i++)
            {
              'status': e.key,
              'mutatorName': mutator ?? (i.isEven ? '+ → -' : '< → >'),
            },
      ],
    },
  },
};

List<Map<String, dynamic>> _w(Map<String, Object?> r) => [
  for (final l in viabilityWarnings(r)) jsonDecode(l) as Map<String, dynamic>,
];

void main() {
  test('18/30 invalid warns and names the top mutators', () {
    final w = _w(_report({'CompileError': 18, 'Killed': 12}));
    expect(w, hasLength(1));
    expect(w.single['type'], 'warning');
    expect(w.single['source'], 'lib/a.dart');
    expect(w.single['message'], contains('18/30'));
    expect(w.single['message'], contains('+ → - (9)'));
  });

  test('7/30 invalid does not warn', () {
    expect(_w(_report({'CompileError': 7, 'Killed': 23})), isEmpty);
  });

  test('exactly 25% does not warn', () {
    expect(_w(_report({'CompileError': 5, 'Killed': 15})), isEmpty);
  });

  test('no mutants does not warn', () {
    expect(_w(_report({})), isEmpty);
    expect(viabilityWarnings({}), isEmpty);
  });

  test('all invalid warns', () {
    expect(_w(_report({'CompileError': 4})), hasLength(1));
  });

  test('RuntimeError and Timeout are not invalid', () {
    final w = _w(_report({'Timeout': 10, 'Killed': 10}));
    expect(w, isEmpty);
    final r = _w(_report({'RuntimeError': 10, 'Killed': 10}));
    expect(r, hasLength(1));
    expect(r.single['message'], contains('runner failures'));
    expect(r.single['message'], isNot(contains('compile')));
  });
}
