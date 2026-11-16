import 'dart:convert';

import 'package:test/test.dart';

import '../../lib/src/file_queue.dart';
import '../../lib/src/report_merge.dart';

Map<String, dynamic> _report(String key, List<String> statuses) => {
  'schemaVersion': '1',
  'thresholds': {'high': 80, 'low': 60},
  'files': {
    key: {
      'language': 'dart',
      'source': '',
      'mutants': [
        for (var i = 0; i < statuses.length; i++)
          {'id': '$key:$i:1:x', 'status': statuses[i]},
      ],
    },
  },
};

void main() {
  group('rebase', () {
    test('strips the shard root, case-insensitively, normalising slashes', () {
      expect(rebase(r'C:\Shard\lib\a.dart', 'c:/shard'), 'lib/a.dart');
      expect(rebase('/s/lib/a.dart', '/s/'), 'lib/a.dart');
    });

    test('keeps a relative key and rejects a foreign absolute one', () {
      expect(rebase('lib/a.dart', '/s'), 'lib/a.dart');
      expect(
        () => rebase('/other/a.dart', '/s'),
        throwsA(isA<ReportMergeException>()),
      );
    });
  });

  group('rebaseId', () {
    test('rebases the file part, keeping the rest', () {
      expect(rebaseId('/s/lib/a.dart:3:4:Kw==', '/s'), 'lib/a.dart:3:4:Kw==');
    });

    test('handles a drive-letter colon and an id without a separator', () {
      expect(rebaseId('C:/s/lib/a.dart:1:2:x', 'C:/s'), 'lib/a.dart:1:2:x');
      expect(rebaseId('plain', '/s'), 'plain');
    });
  });

  group('metricsOf', () {
    test('score counts timeout as killed and NoCoverage as survived', () {
      final m = metricsOf({
        'f': {
          'mutants': [
            for (final s in ['Killed', 'Timeout', 'Survived', 'NoCoverage'])
              {'status': s},
            {'status': 'CompileError'},
            {'status': 'Ignored'},
          ],
        },
      });
      expect(m['mutationScore'], 50.0);
      expect(m['survived'], 2);
      expect(m['totalMutants'], 6);
      expect(m['ignored'], 1);
      expect(m['compileErrors'], 1);
    });

    test('no scored mutants gives a null score', () {
      expect(metricsOf({})['mutationScore'], isNull);
    });
  });

  group('mergeReports', () {
    test('no outcomes yields the default head and an empty valid report', () {
      final r = mergeReports([]);
      expect(r['schemaVersion'], '1');
      expect(r['files'], isEmpty);
      expect(r.containsKey('testFiles'), isFalse);
      expect(() => jsonEncode(r), returnsNormally);
    });

    test('links tested mutants, not NoCoverage/Ignored, to the tests', () {
      final r = mergeReports(
        [
          FileOutcome(
            shardRoot: '/s',
            file: 'lib/a.dart',
            report: _report('/s/lib/a.dart', [
              'Killed',
              'NoCoverage',
              'Ignored',
            ]),
          ),
        ],
        tests: [r'test\a_test.dart'],
      );
      final mutants =
          ((r['files'] as Map)['lib/a.dart'] as Map)['mutants'] as List;
      expect(mutants[0]['coveredBy'], ['test/a_test.dart']);
      expect(mutants[1].containsKey('coveredBy'), isFalse);
      expect(mutants[2].containsKey('coveredBy'), isFalse);
      expect((r['testFiles'] as Map).keys, ['test/a_test.dart']);
    });

    test('a file with no report goes to failedFiles with its reason', () {
      final r = mergeReports([
        FileOutcome(shardRoot: '', file: 'lib/a.dart', failure: 'why'),
        FileOutcome(shardRoot: '', file: 'lib/b.dart'),
      ]);
      expect(r['failedFiles'], {
        'lib/a.dart': 'why',
        'lib/b.dart': 'no report',
      });
      expect((r['metrics'] as Map)['failedFiles'], 2);
      expect((r['metrics'] as Map)['partial'], isTrue);
    });

    test('a conflicting thresholds report fails only that file', () {
      final bad = _report('/s/lib/b.dart', ['Killed'])
        ..['thresholds'] = {'high': 90, 'low': 10};
      final r = mergeReports([
        FileOutcome(
          shardRoot: '/s',
          file: 'lib/a.dart',
          report: _report('/s/lib/a.dart', ['Killed']),
        ),
        FileOutcome(shardRoot: '/s', file: 'lib/b.dart', report: bad),
      ]);
      expect((r['files'] as Map).keys, ['lib/a.dart']);
      expect((r['failedFiles'] as Map)['lib/b.dart'], startsWith('merge: '));
    });
  });

  group('outcomesOf', () {
    test('names the reason for files that never ran', () {
      QueueResult q({bool aborted = false, List<int> red = const []}) =>
          QueueResult({}, {}, ['lib/a.dart'], red, aborted);
      expect(
        outcomesOf(q(aborted: true), []).single.failure,
        'not run: run aborted',
      );
      expect(
        outcomesOf(q(), []).single.failure,
        'not run: no healthy shard left',
      );
      expect(
        outcomesOf(q(red: [1, 2]), []).single.failure,
        'not run: red baseline in shard 1, 2',
      );
    });

    test('maps failed files with an empty shard root', () {
      final o = outcomesOf(
        QueueResult({}, {'lib/a.dart': 'x'}, [], [], false),
        [],
      ).single;
      expect(o.shardRoot, '');
      expect(o.failure, 'x');
    });
  });
}
