/// Applies one mutant to a source text.

/// A mutant's span in a source file.
///
/// [start] and [end] are UTF-16 code unit offsets (Dart string indices) into
/// the text with any leading byte order mark removed; `\r\n` counts as two
/// units. [original] is the text the span must still hold.
class MutantLocation {
  const MutantLocation({
    required this.start,
    required this.end,
    required this.original,
  });

  final int start;
  final int end;
  final String original;
}

/// Thrown when a mutant cannot be applied to the given source.
class MutantApplyException implements Exception {
  const MutantApplyException(this.message);

  final String message;

  @override
  String toString() => 'MutantApplyException: $message';
}

const _bom = '﻿';

/// Returns [source] with [location]'s span replaced by [replacement].
///
/// A leading BOM is preserved and not counted in the offsets. Throws
/// [MutantApplyException] when the span is out of range or the text there is
/// not [MutantLocation.original]; nothing is applied in either case.
String applyMutant(String source, MutantLocation location, String replacement) {
  final hasBom = source.startsWith(_bom);
  final text = hasBom ? source.substring(1) : source;
  final MutantLocation(:start, :end) = location;
  if (start < 0 || end < start || end > text.length) {
    throw MutantApplyException(
      'location $start-$end is out of range for a source of '
      '${text.length} UTF-16 code units',
    );
  }
  if (text.substring(start, end) != location.original) {
    throw const MutantApplyException('source changed since run');
  }
  final mutated = text.substring(0, start) + replacement + text.substring(end);
  return hasBom ? '$_bom$mutated' : mutated;
}
