import 'ignore_rules.dart';

/// `// mutation-ignore next-line [<mutator glob>, ...] : <reason>` in a
/// source file: ignores the mutants on [targetLine]. The first ` : ` ends the
/// mutator list, so a mutator glob cannot contain ` : ` (use `*` instead).
class IgnoreMarker {
  IgnoreMarker({
    required this.line,
    required this.targetLine,
    required this.mutators,
    required this.reason,
    required this.source,
  });

  /// 1-based line of the marker comment.
  final int line;

  /// 1-based line the marker applies to: the next code line (not blank, not a
  /// marker, not only a comment). Null when the file ends first.
  final int? targetLine;

  /// Globs over the diff text `original→replacement`; empty means any.
  final List<String> mutators;

  final String reason;

  /// `<path>:<line>`, shown wherever the ignore is reported.
  final String source;
}

class IgnoreMarkers {
  IgnoreMarkers(this.markers, this.problems);

  /// In file order; stacked markers share a [IgnoreMarker.targetLine].
  final List<IgnoreMarker> markers;
  final List<IgnoreProblem> problems;
}

const _keyword = 'mutation-ignore';

/// The markers in [source], a file at workspace-relative [path]. Only a line
/// that starts outside any string or block comment and is nothing but a `//`
/// comment can be a marker.
IgnoreMarkers parseIgnoreMarkers(String path, String source) {
  final lines = source.split('\n');
  for (var i = 0; i < lines.length; i++) {
    if (lines[i].endsWith('\r')) {
      lines[i] = lines[i].substring(0, lines[i].length - 1);
    }
  }
  final startsInCode = _linesStartingInCode(lines);
  final pending = <({int line, List<String> mutators, String reason})>[];
  final markers = <IgnoreMarker>[];
  final problems = <IgnoreProblem>[];

  void flush(int? target) {
    for (final p in pending) {
      markers.add(
        IgnoreMarker(
          line: p.line,
          targetLine: target,
          mutators: p.mutators,
          reason: p.reason,
          source: '$path:${p.line}',
        ),
      );
    }
    pending.clear();
  }

  for (var i = 0; i < lines.length; i++) {
    final text = lines[i].trim();
    final number = i + 1;
    if (text.isEmpty) continue;
    final isComment = startsInCode[i] && text.startsWith('//');
    if (isComment && _isMutationIgnore(text)) {
      final parsed = _parseMarker(text);
      if (parsed is String) {
        problems.add(IgnoreProblem('$path:$number', parsed));
      } else {
        final (mutators, reason) = parsed as (List<String>, String);
        pending.add((line: number, mutators: mutators, reason: reason));
      }
      continue;
    }
    // A marker applies to the next code line, so a comment between a marker
    // and its code (or a line inside a block comment) is skipped.
    if (!startsInCode[i] || text.startsWith('//') || text.startsWith('/*')) {
      continue;
    }
    flush(number);
  }
  flush(null);
  return IgnoreMarkers(markers, problems);
}

bool _isMutationIgnore(String comment) {
  final body = comment.substring(2).trimLeft();
  return body == _keyword || body.startsWith('$_keyword ');
}

/// `(mutators, reason)`, or the problem message.
Object _parseMarker(String comment) {
  final body = comment
      .substring(2)
      .trimLeft()
      .substring(_keyword.length)
      .trim();
  if (!body.startsWith('next-line')) {
    return 'only "$_keyword next-line" is supported';
  }
  final rest = body.substring('next-line'.length);
  final String head;
  final String reason;
  if (rest.trimLeft().startsWith(':')) {
    head = '';
    reason = rest.trimLeft().substring(1).trim();
  } else {
    final at = rest.indexOf(' : ');
    final colonAtEnd = rest.trimRight().endsWith(' :');
    if (at < 0 && !colonAtEnd) return 'a marker needs ": <reason>"';
    head = at < 0
        ? rest.trimRight().substring(0, rest.trimRight().length - 1)
        : rest.substring(0, at);
    reason = at < 0 ? '' : rest.substring(at + 3).trim();
  }
  if (reason.isEmpty) return 'a marker needs a non-empty reason';
  final mutators = [
    for (final m in head.split(','))
      if (m.trim().isNotEmpty) m.trim(),
  ];
  return (mutators, reason);
}

/// For each line, whether it starts outside every string and block comment.
List<bool> _linesStartingInCode(List<String> lines) {
  final result = <bool>[];
  var commentDepth = 0;
  String? multiLineQuote; // ''' or """ while inside one
  var rawMultiLine = false;
  for (final line in lines) {
    result.add(commentDepth == 0 && multiLineQuote == null);
    var i = 0;
    while (i < line.length) {
      if (commentDepth > 0) {
        if (line.startsWith('/*', i)) {
          commentDepth++;
          i += 2;
        } else if (line.startsWith('*/', i)) {
          commentDepth--;
          i += 2;
        } else {
          i++;
        }
        continue;
      }
      if (multiLineQuote != null) {
        if (!rawMultiLine && line[i] == r'\') {
          i += 2;
        } else if (line.startsWith(multiLineQuote, i)) {
          i += 3;
          multiLineQuote = null;
        } else {
          i++;
        }
        continue;
      }
      final c = line[i];
      if (line.startsWith('//', i)) break;
      if (line.startsWith('/*', i)) {
        commentDepth = 1;
        i += 2;
        continue;
      }
      if (c == "'" || c == '"') {
        final raw = i > 0 && line[i - 1] == 'r';
        final triple = c * 3;
        if (line.startsWith(triple, i)) {
          multiLineQuote = triple;
          rawMultiLine = raw;
          i += 3;
          continue;
        }
        // `${...}` is not followed: a single-line string cannot leak across
        // lines, so a mis-scanned interpolation never makes a false marker.
        i++;
        while (i < line.length && line[i] != c) {
          i += (!raw && line[i] == r'\') ? 2 : 1;
        }
        i++;
        continue;
      }
      i++;
    }
  }
  return result;
}
