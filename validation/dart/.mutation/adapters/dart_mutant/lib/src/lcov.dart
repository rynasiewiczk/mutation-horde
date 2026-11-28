/// Line coverage read from an lcov file, keyed by workspace-relative path.
///
/// `DA` records only cover executable lines, so a line absent from both
/// [hit] and [unhit] is unknown, as is a file absent from the report. Only
/// `DA:n,0` proves a line was not reached.
class LcovCoverage {
  const LcovCoverage({
    this.hit = const {},
    this.unhit = const {},
    this.failed = false,
  });

  /// A truncated or otherwise unusable report: callers test every mutant.
  const LcovCoverage.failed() : this(failed: true);

  /// Lines executed at least once.
  final Map<String, Set<int>> hit;

  /// Lines recorded with zero hits.
  final Map<String, Set<int>> unhit;

  final bool failed;

  /// True only when [file] has a `DA` record for [line] and no record for it
  /// has a hit.
  bool isUnhit(String file, int line) =>
      !failed &&
      (unhit[file]?.contains(line) ?? false) &&
      !(hit[file]?.contains(line) ?? false);

  /// True when no line of [first]..[last] is hit and at least one is a
  /// recorded zero-hit line. Lines without a record (blank, comments, or
  /// unknown) neither cover nor uncover the range, so a mutant spanning a
  /// zero-hit line and a non-executable one is unreached, while any hit line
  /// keeps it covered. A file absent from the report is never unreached.
  bool rangeUnreached(String file, int first, int last) {
    if (failed) return false;
    final zero = unhit[file];
    if (zero == null) return false;
    var sawUnhit = false;
    for (var l = first; l <= last; l++) {
      if (hit[file]?.contains(l) ?? false) return false;
      if (zero.contains(l)) sawUnhit = true;
    }
    return sawUnhit;
  }
}

/// Parses [content] of an lcov file. [workspace] is the absolute directory
/// that `SF:` paths are made relative to. `package:` paths and absolute
/// paths outside [workspace] are ignored; malformed lines are skipped; a
/// record without its closing `end_of_record` marks the report failed.
LcovCoverage parseLcov(String content, {required String workspace}) {
  final root = _normalise(workspace).replaceAll(RegExp(r'/+$'), '');
  final hit = <String, Set<int>>{};
  final unhit = <String, Set<int>>{};
  String? current; // null outside a record or inside an ignored one
  var open = false;

  for (final raw in content.split('\n')) {
    final line = raw.trim();
    if (line.isEmpty) continue;
    if (line.startsWith('SF:')) {
      open = true;
      current = _relative(line.substring(3), root);
    } else if (line == 'end_of_record') {
      open = false;
      current = null;
    } else if (line.startsWith('DA:') && current != null) {
      final parts = line.substring(3).split(',');
      if (parts.length < 2) continue;
      final n = int.tryParse(parts[0]);
      final hits = int.tryParse(parts[1]);
      if (n == null || hits == null) continue;
      (hits > 0 ? hit : unhit).putIfAbsent(current, () => {}).add(n);
    }
  }
  if (open) return const LcovCoverage.failed();
  return LcovCoverage(hit: hit, unhit: unhit);
}

String _normalise(String path) {
  var p = path.replaceAll('\\', '/');
  if (RegExp(r'^[A-Za-z]:').hasMatch(p)) {
    p = p[0].toLowerCase() + p.substring(1);
  }
  return p;
}

String? _relative(String sf, String root) {
  if (sf.startsWith('package:') || sf.startsWith('dart:')) return null;
  var p = _normalise(sf);
  final absolute = p.startsWith('/') || RegExp(r'^[a-z]:/').hasMatch(p);
  if (absolute) {
    if (!p.startsWith('$root/')) return null;
    p = p.substring(root.length + 1);
  }
  while (p.startsWith('./')) {
    p = p.substring(2);
  }
  return p;
}

/// The union of whole lcov reports [reports]: one record per `SF:` path, in
/// first-seen order, whose `DA` hit counts are summed across the reports, so
/// a line counts as hit when any report hit it. Only `SF` and `DA` lines are
/// kept (all [parseLcov] reads). Callers pass only whole reports. Pure.
String unionLcov(Iterable<String> reports) {
  final files = <String, Map<int, int>>{};
  for (final report in reports) {
    Map<int, int>? current;
    for (final raw in report.split('\n')) {
      final line = raw.trim();
      if (line.startsWith('SF:')) {
        current = files.putIfAbsent(line.substring(3), () => {});
      } else if (line == 'end_of_record') {
        current = null;
      } else if (line.startsWith('DA:') && current != null) {
        final parts = line.substring(3).split(',');
        if (parts.length < 2) continue;
        final n = int.tryParse(parts[0]);
        final hits = int.tryParse(parts[1]);
        if (n == null || hits == null) continue;
        current[n] = (current[n] ?? 0) + hits;
      }
    }
  }
  final out = StringBuffer();
  for (final MapEntry(key: sf, value: lines) in files.entries) {
    out.writeln('SF:$sf');
    for (final n in lines.keys.toList()..sort()) {
      out.writeln('DA:$n,${lines[n]}');
    }
    out.writeln('end_of_record');
  }
  return out.toString();
}
