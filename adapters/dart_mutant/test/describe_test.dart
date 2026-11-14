import 'dart:convert';

import 'package:test/test.dart';

import '../lib/src/describe.dart';

void main() {
  group('toolVersionFrom', () {
    test('reads the version from `dart_mutant --version`', () {
      expect(toolVersionFrom('dart_mutant 0.5.1\n'), '0.5.1');
    });
    test('is null for output without a version', () {
      expect(toolVersionFrom(''), isNull);
      expect(toolVersionFrom('command not found'), isNull);
    });
  });

  test('sdkVersionFrom keeps the version of Platform.version', () {
    expect(
      sdkVersionFrom('3.12.2 (stable) (Tue Jun 9 2026) on "windows_x64"'),
      '3.12.2',
    );
  });

  group('mutatorsFrom', () {
    test('is all when dart_mutant gets no --operators', () {
      expect(mutatorsFrom([]), ['all']);
    });
    test('sorts the --operators list in either form', () {
      expect(mutatorsFrom(['--operators', 'b,a']), ['a', 'b']);
      expect(mutatorsFrom(['--operators=b,a']), ['a', 'b']);
    });
  });

  group('describeJson', () {
    Map<String, Object?> decode(String s) =>
        jsonDecode(s) as Map<String, Object?>;

    test('reports adapter, tool, sdk, mutators and inputs', () {
      final json = decode(
        describeJson(
          adapterVersion: 'abc',
          toolVersion: '0.5.1',
          sdkVersion: '3.12.2',
          mutators: ['all'],
          inputs: ['/bin/dart', '/bin/dart_mutant'],
        ),
      );
      expect(json, {
        'adapter': {'id': 'dart_mutant', 'version': 'abc'},
        'tool': {'name': 'dart_mutant', 'version': '0.5.1'},
        'sdk': {'name': 'dart', 'version': '3.12.2'},
        'mutators': ['all'],
        'inputs': ['/bin/dart', '/bin/dart_mutant'],
      });
    });

    test('leaves the tool out when its version is unknown', () {
      final json = decode(
        describeJson(
          adapterVersion: 'abc',
          toolVersion: null,
          sdkVersion: '3.12.2',
          mutators: ['all'],
          inputs: const [],
        ),
      );
      expect(json.containsKey('tool'), isFalse);
    });
  });

  group('ignoreFingerprint', () {
    test('a missing rules file is a stable value', () {
      expect(ignoreFingerprint(null), 'none');
      expect(ignoreFingerprint(null), ignoreFingerprint(null));
    });

    test('an unchanged file keeps its value', () {
      final text = utf8.encode('{"rules": []}');
      expect(ignoreFingerprint(text), ignoreFingerprint(List.of(text)));
      expect(ignoreFingerprint(text), isNot('none'));
    });

    test('an edited file changes it', () {
      expect(
        ignoreFingerprint(utf8.encode('{"rules": []}')),
        isNot(ignoreFingerprint(utf8.encode('{"rules": [{}]}'))),
      );
    });

    test('describe carries it as a fingerprint entry', () {
      final json =
          jsonDecode(
                describeJson(
                  adapterVersion: 'abc',
                  toolVersion: null,
                  sdkVersion: '3',
                  mutators: const ['all'],
                  inputs: const [],
                  fingerprint: {ignoreFingerprintKey: 'none'},
                  inputGlobs: const ['mutation-ignore.json'],
                ),
              )
              as Map<String, Object?>;
      expect(json['fingerprint'], {ignoreFingerprintKey: 'none'});
      // Listed so the controller's describe cache re-runs on an edit.
      expect(json['inputGlobs'], ['mutation-ignore.json']);
    });
  });
}
