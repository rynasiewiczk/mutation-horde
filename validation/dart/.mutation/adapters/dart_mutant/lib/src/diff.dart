import 'dart:convert';

/// One applied mutant as the shim sees it: the smallest edit between the
/// original and the mutated source of one file.
class Edit {
  Edit(this.file, this.start, this.end, this.original, this.replacement);

  /// Workspace-relative `/` path.
  final String file;

  /// Offsets into the original source; [end] is exclusive.
  final int start;
  final int end;
  final String original;
  final String replacement;

  /// Unique within a run: two mutants differ in offsets or replacement.
  String get id =>
      '$file:$start:$end:${base64Url.encode(utf8.encode(replacement))}';

  /// dart_mutant names its mutators by category, which a diff cannot show,
  /// so the event and the report both carry the diff itself.
  String get mutatorName => '$original → $replacement';

  /// Parses [id] back; the original text is not in it, so it is empty.
  static Edit? fromId(String id) {
    final parts = id.split(':');
    if (parts.length < 4) return null;
    final start = int.tryParse(parts[parts.length - 3]);
    final end = int.tryParse(parts[parts.length - 2]);
    if (start == null || end == null) return null;
    return Edit(
      parts.sublist(0, parts.length - 3).join(':'),
      start,
      end,
      '',
      utf8.decode(base64Url.decode(parts.last)),
    );
  }

  /// A report-schema MutantResult with [status].
  Map<String, Object?> mutant(String source, String status) => {
    'id': id,
    'mutatorName': mutatorName,
    'replacement': replacement,
    'location': {
      'start': position(source, start),
      'end': position(source, end),
    },
    'status': status,
  };
}

/// The smallest edit turning [before] into [after], both the text of [file].
Edit minimalEdit(String file, String before, String after) {
  var p = 0;
  while (p < before.length && p < after.length && before[p] == after[p]) {
    p++;
  }
  var s = 0;
  while (s < before.length - p &&
      s < after.length - p &&
      before[before.length - 1 - s] == after[after.length - 1 - s]) {
    s++;
  }
  return Edit(
    file,
    p,
    before.length - s,
    before.substring(p, before.length - s),
    after.substring(p, after.length - s),
  );
}

/// Stryker's 1-based line and column of [offset] in [text].
Map<String, int> position(String text, int offset) {
  final before = text.substring(0, offset);
  final line = '\n'.allMatches(before).length + 1;
  return {'line': line, 'column': offset - (before.lastIndexOf('\n') + 1) + 1};
}

/// The offset of a Stryker 1-based [pos] in [text].
int offsetOf(String text, Map<String, dynamic> pos) {
  var offset = 0;
  for (var line = 1; line < (pos['line'] as int); line++) {
    offset = text.indexOf('\n', offset) + 1;
  }
  return offset + (pos['column'] as int) - 1;
}

/// [source] with a report mutant applied; its end column is exclusive.
String applyMutant(String source, Map<String, dynamic> mutant) {
  final location = mutant['location'] as Map<String, dynamic>;
  return source.substring(
        0,
        offsetOf(source, location['start'] as Map<String, dynamic>),
      ) +
      (mutant['replacement'] as String? ?? '') +
      source.substring(
        offsetOf(source, location['end'] as Map<String, dynamic>),
      );
}
