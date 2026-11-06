import 'diff.dart';

class Reconciled {
  Reconciled(
    this.report,
    this.matched,
    this.reclassified,
    this.unmatchedEvents,
    this.unmatchedMutants,
  );

  final Map<String, Object?> report;
  final int matched;
  final int reclassified;

  /// Ids of shim events no report mutant matched.
  final List<String> unmatchedEvents;

  /// Ids of report mutants no shim event matched; their status is
  /// dart_mutant's own, so a Killed one may hide a compile error.
  final List<String> unmatchedMutants;
}

/// Rewrites dart_mutant's [report] so it validates and agrees with the shim's
/// [events] (protocol `mutantStarted` / `mutantTested` lines, decoded).
///
/// A report mutant matches the event whose edit has the same file, start
/// offset and replacement, both in minimal-diff form: dart_mutant's range can
/// include text it keeps (`(x)` -> `(true)`). A matched mutant takes the
/// event's id, location, replacement and mutator name, so events and report
/// agree; dart_mutant's own mutator name stays in `description`. dart_mutant
/// counts a mutant that does not compile, or that the shim stopped at the
/// per-mutant timeout, as Killed; the shim's CompileError or Timeout
/// overrides that. Report mutants sharing one edit take that id's attempts in
/// report order; the second and later get `#2`, `#3`, ... ids. Unmatched
/// mutants keep their values and get unique ids.
Reconciled reconcile({
  required Map<String, dynamic> report,
  required List<Map<String, dynamic>> events,
  required String workspaceRoot,
  required String Function(String path) readSource,
}) {
  // dart_mutant can emit one edit twice; the shim tests each copy under the
  // same id, so an id holds one attempt per copy, in the order they ran.
  final edits = <String, Edit>{};
  final started = <String, int>{};
  final tested = <String, List<String?>>{};
  for (final e in events) {
    switch (e['type']) {
      case 'mutantTested':
        final mutant = e['mutant'] as Map<String, dynamic>;
        final id = mutant['id'] as String;
        final edit = Edit.fromId(id);
        if (edit == null) continue;
        edits[id] = edit;
        (tested[id] ??= []).add(mutant['status'] as String?);
      case 'mutantStarted':
        final id = e['id'] as String;
        final edit = Edit.fromId(id);
        if (edit == null) continue;
        edits[id] = edit;
        started[id] = (started[id] ?? 0) + 1;
    }
  }
  final attempts = <String, List<String?>>{
    for (final id in edits.keys)
      id: [
        ...?tested[id],
        for (var i = tested[id]?.length ?? 0; i < (started[id] ?? 0); i++) null,
      ],
  };
  final consumed = <String, int>{for (final id in edits.keys) id: 0};
  bool open(String id) => consumed[id]! < attempts[id]!.length;
  final taken = <String>{};
  final files = <String, Object?>{};
  final unmatchedMutants = <String>[];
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
      mutant['location'] = location;
      final endMissing = location['end'] == null;
      if (endMissing) {
        location['end'] =
            _endFromEvents(
              path,
              source,
              location['start'] as Map<String, dynamic>,
              mutant['replacement'] as String? ?? '',
              [
                for (final e in edits.entries)
                  if (open(e.key)) e.value,
              ],
            ) ??
            location['start'];
      }
      final want = minimalEdit(path, source, applyMutant(source, mutant));
      final hit = edits.entries
          .where(
            (e) =>
                open(e.key) &&
                e.value.file == path &&
                e.value.start == want.start &&
                e.value.replacement == want.replacement,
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
        // dart_mutant sees only a failing exit for a compile error or a run
        // the shim stopped at its timeout, and records Killed.
        final n = consumed[hit.key]!;
        consumed[hit.key] = n + 1;
        final shim = status == 'Killed' ? attempts[hit.key]![n] : null;
        final override = shim == 'CompileError' || shim == 'Timeout'
            ? shim
            : null;
        if (override != null) reclassified++;
        mutant
          ..['description'] ??= mutant['mutatorName']
          ..addAll(edit.mutant(source, override ?? status))
          ..['id'] = n == 0 ? hit.key : '${hit.key}#${n + 1}';
        if (override == 'CompileError') {
          mutant['statusReason'] = 'compile error in the test output';
        } else if (override == 'Timeout') {
          mutant['statusReason'] = 'stopped at the per-mutant timeout';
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
        unmatchedMutants.add(id);
        if (mutant['status'] == 'Killed') {
          mutant['statusReason'] ??=
              'no live event; a compile error is not ruled out';
        }
        if (endMissing) {
          mutant['statusReason'] ??=
              'no end location in the dart_mutant report';
        }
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
        if (open(id)) id,
    ],
    unmatchedMutants,
  );
}

/// The end of a report mutant that lacks one: the end at which replacing
/// from [start] with [replacement] reproduces an event's mutated source.
Map<String, int>? _endFromEvents(
  String path,
  String source,
  Map<String, dynamic> start,
  String replacement,
  List<Edit> events,
) {
  final s = offsetOf(source, start);
  for (final e in events) {
    if (e.file != path) continue;
    final mutated =
        source.substring(0, e.start) + e.replacement + source.substring(e.end);
    final end = s + replacement.length + source.length - mutated.length;
    if (end < s || end > source.length) continue;
    if (source.substring(0, s) + replacement + source.substring(end) ==
        mutated) {
      return position(source, end);
    }
  }
  return null;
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
