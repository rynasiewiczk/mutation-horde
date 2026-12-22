import 'diff.dart';
import 'ignore_markers.dart';
import 'ignore_match.dart';
import 'shim_ignore.dart';

/// The statusReason prefix of a mutant an ignore covers that was tested
/// anyway; the run outcome is then not `ok`.
const ignoreGuardReason = 'tested despite matching ignore';

/// The statusReason of a Killed report mutant standing in for a NoCoverage
/// attempt that matched no report mutant: the shim exited 1 without applying
/// it, so Killed would be false. The run outcome is then not `ok`.
const unappliedReason = 'not reached, but the shim event matched no mutant';

/// The statusReason of a Killed report mutant no shim event matched: dart_mutant
/// counts a compile error as Killed, so without a live result it is unverified.
const noLiveResultReason = 'no live result';

class Reconciled {
  Reconciled(
    this.report,
    this.matched,
    this.reclassified,
    this.unmatchedEvents,
    this.unmatchedMutants, {
    this.ignoreGuardTripped = 0,
    this.auditIgnored = 0,
  });

  final Map<String, Object?> report;
  final int matched;
  final int reclassified;

  /// Ids of shim events no report mutant matched.
  final List<String> unmatchedEvents;

  /// Ids of report mutants no shim event matched; their status is
  /// dart_mutant's own, so a Killed one may hide a compile error.
  final List<String> unmatchedMutants;

  /// Mutants an ignore covers that carry no Ignored event: the shim tested
  /// them, so the skip did not happen.
  final int ignoreGuardTripped;

  /// Ignored mutants in an audit run, where the shim tests every mutant; the
  /// caller warns about them.
  final int auditIgnored;
}

/// The `auditVerdict` of a mutant an ignore covers in an audit run (spec
/// "Verdict per status", ADR 0001): null for a status that carries none.
/// A Killed with no live event may hide a compile error; a survivor of
/// narrowed tests proves nothing; a Timeout is detected but not proven.
String? auditVerdictFor(
  String? status, {
  required bool live,
  required bool testsNarrowed,
}) => switch (status) {
  'Killed' => live ? 'noLongerNeeded' : 'inconclusive',
  'Survived' => testsNarrowed ? 'inconclusive' : 'stillNeeded',
  'NoCoverage' => 'uncovered',
  'CompileError' || 'RuntimeError' || 'Timeout' || 'Ignored' => 'inconclusive',
  _ => null,
};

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
/// mutants keep their values, get unique ids and the same diff `mutatorName`;
/// a Killed one becomes RuntimeError (see [noLiveResultReason]).
///
/// A Killed event's `killedBy` (the failing test ids) is carried into the
/// matched report mutant; a mutant with no such event has no `killedBy`.
///
/// A NoCoverage event (the shim found no line of the edit reached by the
/// baseline's coverage and exited without running tests) wins over the report
/// status the same way, and keeps the event's statusReason.
///
/// With [ignores] (null when the run disabled them) an Ignored event wins
/// over any report status, since the shim exited without running tests, and
/// a mutant an ignore covers that ends up anything but Ignored becomes
/// RuntimeError (see [ignoreGuardReason]). In an [audit] run the shim tested
/// every mutant, so there is no guard: a covered mutant keeps its status and
/// its statusReason says whether the ignore is still needed (Killed: no longer
/// needed; Timeout: timed out, not proven; Survived: still needed;
/// NoCoverage: not reached; CompileError and RuntimeError: "not audited",
/// since nothing was detected or missed), and its `auditVerdict` comes from
/// [auditVerdictFor]. With [testsNarrowed] a survivor proves nothing.
///
/// An [outOfScope] edit is a mutant a diff run's shim skipped without a word
/// (outside the changed lines): the report mutant with the same file, start
/// and replacement is removed, not reported as anything.
Reconciled reconcile({
  required Map<String, dynamic> report,
  required List<Map<String, dynamic>> events,
  required String workspaceRoot,
  required String Function(String path) readSource,
  ShimIgnores? ignores,
  bool audit = false,
  bool testsNarrowed = false,
  List<Edit> outOfScope = const [],
}) {
  final dropped = [...outOfScope];
  // dart_mutant can emit one edit twice; the shim tests each copy under the
  // same id, so an id holds one attempt per copy, in the order they ran.
  final edits = <String, Edit>{};
  final started = <String, int>{};
  final tested = <String, List<String?>>{};
  final reasons = <String, List<String?>>{};
  final killers = <String, List<List<String>>>{};
  for (final e in events) {
    switch (e['type']) {
      case 'mutantTested':
        final mutant = e['mutant'] as Map<String, dynamic>;
        final id = mutant['id'] as String;
        final edit = Edit.fromId(id);
        if (edit == null) continue;
        edits[id] = edit;
        (tested[id] ??= []).add(mutant['status'] as String?);
        (reasons[id] ??= []).add(mutant['statusReason'] as String?);
        (killers[id] ??= []).add([
          for (final t in mutant['killedBy'] as List? ?? const []) t as String,
        ]);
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
  var matched = 0, reclassified = 0, guarded = 0, auditIgnored = 0;
  for (final MapEntry(key: rawKey, value: rawFile)
      in (report['files'] as Map<String, dynamic>).entries) {
    final path = _relative(rawKey, workspaceRoot);
    final source = readSource(path);
    final file = rawFile as Map<String, dynamic>;
    final markers = ignores == null ? null : parseIgnoreMarkers(path, source);
    final mutants = <Map<String, Object?>>[];
    final unmatchedKilled = <Map<String, Object?>>[];
    // The audited ignore of an unconfirmed kill, so its reason still names it.
    final unconfirmedIgnore = Map<Map<String, Object?>, String>.identity();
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
                ...dropped,
              ],
            ) ??
            location['start'];
      }
      final want = minimalEdit(path, source, applyMutant(source, mutant));
      final skippedAt = dropped.indexWhere(
        (e) =>
            e.file == path &&
            e.start == want.start &&
            e.replacement == want.replacement,
      );
      if (skippedAt >= 0) {
        dropped.removeAt(skippedAt);
        continue;
      }
      var live = false;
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
        live = true;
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
        final attempt = attempts[hit.key]![n];
        final ignored = attempt == 'Ignored';
        final unreached = attempt == 'NoCoverage';
        final shim = status == 'Killed' ? attempt : null;
        final override = ignored
            ? 'Ignored'
            : unreached
            ? 'NoCoverage'
            : shim == 'CompileError' ||
                  shim == 'Timeout' ||
                  shim == 'RuntimeError'
            ? shim
            : null;
        if (override != null) reclassified++;
        mutant
          ..['description'] ??= mutant['mutatorName']
          ..addAll(edit.mutant(source, override ?? status))
          ..['id'] = n == 0 ? hit.key : '${hit.key}#${n + 1}';
        if (override == null && status == 'Killed' && attempt == 'Killed') {
          final ks = killers[hit.key]!;
          if (n < ks.length && ks[n].isNotEmpty) mutant['killedBy'] = ks[n];
        }
        if (ignored || unreached) {
          final rs = reasons[hit.key]!;
          mutant['statusReason'] = n < rs.length ? rs[n] : null;
        } else if (override == 'CompileError') {
          mutant['statusReason'] = 'compile error in the test output';
        } else if (override == 'RuntimeError') {
          final rs = reasons[hit.key]!;
          mutant['statusReason'] = n < rs.length ? rs[n] : null;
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
        mutant
          ..['description'] ??= mutant['mutatorName']
          ..['mutatorName'] = want.mutatorName
          ..['id'] = id;
        unmatchedMutants.add(id);
        if (mutant['status'] == 'Killed') unmatchedKilled.add(mutant);
        if (endMissing) {
          mutant['statusReason'] ??=
              'no end location in the dart_mutant report';
        }
      }
      if (markers != null && (audit || mutant['status'] != 'Ignored')) {
        final match = matchIgnore(
          want,
          source: source,
          markers: markers,
          rules: ignores!.rules,
        );
        if (match != null && audit) {
          final status = mutant['status'] as String?;
          final verdict = auditVerdictFor(
            status,
            live: live,
            testsNarrowed: testsNarrowed,
          );
          if (verdict != null) {
            mutant['auditVerdict'] = verdict;
            mutant['auditIgnore'] = match.auditId;
          }
          if (status == 'Ignored') auditIgnored++;
          if (status == 'Killed' && !live) {
            mutant['statusReason'] =
                'ignore ${match.source}: killed, not confirmed by a live event';
            unconfirmedIgnore[mutant] = match.source;
          } else if (status == 'Killed') {
            mutant['statusReason'] = 'ignore ${match.source} no longer needed';
          } else if (status == 'Timeout') {
            // Detected for the score, but too weak to delete an ignore on.
            mutant['statusReason'] =
                'ignore ${match.source} (timed out, not proven)';
          } else if (status == 'Survived') {
            mutant['statusReason'] = testsNarrowed
                ? 'ignore ${match.source} not proven needed (narrowed tests)'
                : 'ignore ${match.source} still needed';
          } else if (status == 'NoCoverage') {
            mutant['statusReason'] =
                'ignore ${match.source} not reached by the selected tests';
          } else if (status == 'CompileError' || status == 'RuntimeError') {
            // The test said nothing about the ignore: neither needed nor not.
            mutant['statusReason'] =
                'ignore ${match.source} not audited ($status)';
          }
        } else if (match != null) {
          guarded++;
          mutant
            ..['status'] = 'RuntimeError'
            ..['statusReason'] = '$ignoreGuardReason ${match.source}';
        }
      }
      taken.add(mutant['id'] as String);
      mutants.add(mutant);
    }
    // A NoCoverage attempt no report mutant took was never applied; the
    // report's Killed for one of its unmatched mutants is the shim's exit 1.
    var unapplied = [
      for (final e in edits.entries)
        if (e.value.file == path)
          for (final a in attempts[e.key]!.skip(consumed[e.key]!))
            if (a == 'NoCoverage') a,
    ].length;
    for (final m in unmatchedKilled) {
      if (m['status'] != 'Killed') continue;
      final reason = unapplied-- > 0 ? unappliedReason : noLiveResultReason;
      final ignore = unconfirmedIgnore[m];
      m
        ..['status'] = 'RuntimeError'
        ..['statusReason'] = ignore == null
            ? reason
            : 'ignore $ignore: $reason';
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
    ignoreGuardTripped: guarded,
    auditIgnored: auditIgnored,
  );
}

/// How many mutants of a merged [report] tripped the ignore guard.
int ignoreGuardCount(Map<String, Object?> report) {
  var n = 0;
  for (final f in (report['files'] as Map? ?? const {}).values) {
    for (final m in (f as Map)['mutants'] as List? ?? const []) {
      final reason = (m as Map)['statusReason'];
      if (m['status'] == 'RuntimeError' &&
          reason is String &&
          reason.startsWith(ignoreGuardReason)) {
        n++;
      }
    }
  }
  return n;
}

/// How many mutants of a merged [report] stand in for an unapplied
/// NoCoverage attempt.
int unappliedCount(Map<String, Object?> report) {
  var n = 0;
  for (final f in (report['files'] as Map? ?? const {}).values) {
    for (final m in (f as Map)['mutants'] as List? ?? const []) {
      final reason = (m as Map)['statusReason'];
      if (reason is String && reason.endsWith(unappliedReason)) n++;
    }
  }
  return n;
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
