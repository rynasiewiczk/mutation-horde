import 'diff.dart';

class Reconciled {
  Reconciled(
    this.report,
    this.matched,
    this.reclassified,
    this.unmatchedEvents,
  );

  final Map<String, Object?> report;
  final int matched;
  final int reclassified;

  /// Ids of shim events no report mutant matched.
  final List<String> unmatchedEvents;
}

/// Rewrites dart_mutant's [report] so it validates and agrees with the shim's
/// [events] (protocol `mutantStarted` / `mutantTested` lines, decoded).
///
/// A report mutant matches the event whose edit has the same file, start
/// offset and replacement, both in minimal-diff form: dart_mutant's range can
/// include text it keeps (`(x)` -> `(true)`). A matched mutant takes the
/// event's id, location, replacement and mutator name, so events and report
/// agree; dart_mutant's own mutator name stays in `description`. dart_mutant
/// counts a mutant that does not compile as Killed; the shim's CompileError
/// overrides that. Unmatched mutants keep their values and get unique ids.
Reconciled reconcile({
  required Map<String, dynamic> report,
  required List<Map<String, dynamic>> events,
  required String workspaceRoot,
  required String Function(String path) readSource,
}) {
  final edits = <String, (Edit, String?)>{};
  for (final e in events) {
    switch (e['type']) {
      case 'mutantTested':
        final mutant = e['mutant'] as Map<String, dynamic>;
        final id = mutant['id'] as String;
        final edit = Edit.fromId(id);
        if (edit != null) edits[id] = (edit, mutant['status'] as String?);
      case 'mutantStarted':
        final id = e['id'] as String;
        final edit = Edit.fromId(id);
        if (edit != null) edits.putIfAbsent(id, () => (edit, null));
    }
  }
  final taken = <String>{};
  final files = <String, Object?>{};
  var matched = 0, reclassified = 0;
  for (final MapEntry(key: rawKey, value: rawFile)
      in (report['files'] as Map<String, dynamic>).entries) {
    final path = _relative(rawKey, workspaceRoot);
    final source = readSource(path);
    final file = rawFile as Map<String, dynamic>;
    final mutants = <Map<String, Object?>>[];
    for (final raw in file['mutants'] as List<dynamic>) {
      final mutant = Map<String, dynamic>.of(raw as Map<String, dynamic>);
      final location = Map<String, dynamic>.of(
        mutant['location'] as Map<String, dynamic>,
      );
      location['end'] ??= location['start'];
      mutant['location'] = location;
      final want = minimalEdit(path, source, applyMutant(source, mutant));
      final hit = edits.entries
          .where(
            (e) =>
                !taken.contains(e.key) &&
                e.value.$1.file == path &&
                e.value.$1.start == want.start &&
                e.value.$1.replacement == want.replacement,
          )
          .firstOrNull;
      if (hit != null) {
        matched++;
        final edit = Edit(
          path,
          want.start,
          want.end,
          want.original,
          want.replacement,
        );
        final status = mutant['status'] as String;
        final compileError =
            hit.value.$2 == 'CompileError' && status == 'Killed';
        if (compileError) reclassified++;
        mutant
          ..['description'] ??= mutant['mutatorName']
          ..addAll(edit.mutant(source, compileError ? 'CompileError' : status))
          ..['id'] = hit.key;
        if (compileError) {
          mutant['statusReason'] = 'compile error in the test output';
        }
      } else {
        final start = location['start'] as Map<String, dynamic>;
        var id =
            '$path:${start['line']}:${start['column']}:${mutant['replacement']}';
        for (var n = 2; taken.contains(id); n++) {
          id =
              '$path:${start['line']}:${start['column']}:${mutant['replacement']}#$n';
        }
        mutant['id'] = id;
      }
      taken.add(mutant['id'] as String);
      mutants.add(mutant);
    }
    files[path] = {...file, 'source': source, 'mutants': mutants};
  }
  return Reconciled(
    {...report, 'files': files},
    matched,
    reclassified,
    [
      for (final id in edits.keys)
        if (!taken.contains(id)) id,
    ],
  );
}

/// A report file key as a workspace-relative `/` path.
String _relative(String key, String workspaceRoot) {
  final path = key.replaceAll(r'\', '/');
  final root = workspaceRoot.replaceAll(r'\', '/');
  final prefix = root.endsWith('/') ? root : '$root/';
  return path.toLowerCase().startsWith(prefix.toLowerCase())
      ? path.substring(prefix.length)
      : path;
}
