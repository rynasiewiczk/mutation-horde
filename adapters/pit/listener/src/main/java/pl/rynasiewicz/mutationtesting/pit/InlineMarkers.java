package pl.rynasiewicz.mutationtesting.pit;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * `// mutation-ignore next-line [<mutator>, ...] : <reason>` in a Java or Kotlin source file:
 * ignores the mutants on the next code line. The mutator list names PIT mutator ids or groups, as
 * Mutator selection does; the first ` : ` ends it. Only a line that starts outside any string, text
 * block, raw string or block comment and is nothing but a `//` comment can be a marker. A marker
 * that cannot be used is a warning, never a failure.
 */
final class InlineMarkers {
  private static final String KEYWORD = "mutation-ignore";

  /** One usable marker; [targetLine] is the 1-based line it applies to. */
  static final class Marker implements Ignore {
    final int line;
    final int targetLine;
    private final String path;
    private final Set<String> mutatorClasses;
    private final boolean mutatorsGiven;
    private final String reason;

    Marker(String path, int line, int targetLine, Set<String> mutatorClasses, boolean mutatorsGiven,
        String reason) {
      this.path = path;
      this.line = line;
      this.targetLine = targetLine;
      this.mutatorClasses = mutatorClasses;
      this.mutatorsGiven = mutatorsGiven;
      this.reason = reason;
    }

    @Override
    public String source() {
      return path + ":" + line;
    }

    @Override
    public String statusReason() {
      return reason + " (ignored by " + source() + ")";
    }

    /** Whether the mutator filter accepts [mutator], a mutator's simple class name. */
    boolean mutatorOk(String mutator) {
      return !mutatorsGiven || mutatorClasses.contains(mutator.replaceAll("_\\d+$", ""));
    }

    /** The simple class names of the mutators the marker's filter names; none without a filter. */
    boolean hasMutatorFilter() {
      return mutatorsGiven;
    }

    Set<String> namedMutators() {
      return mutatorsGiven ? mutatorClasses : Set.of();
    }
  }

  static final InlineMarkers NONE = new InlineMarkers(List.of(), List.of());

  final List<Marker> markers;
  final List<String> warnings;

  private InlineMarkers(List<Marker> markers, List<String> warnings) {
    this.markers = markers;
    this.warnings = warnings;
  }

  /** The first marker applying to [line] whose filter accepts [mutator], or null. */
  Marker find(int line, String mutator) {
    for (Marker m : markers) {
      if (m.targetLine == line && m.mutatorOk(mutator)) return m;
    }
    return null;
  }

  /** A marker still waiting for its target line: its line and the parsed `{mutators, reason}`. */
  private static final class Pending {
    final int line;
    final String mutators;
    final String reason;

    Pending(int line, String mutators, String reason) {
      this.line = line;
      this.mutators = mutators;
      this.reason = reason;
    }
  }

  /**
   * The markers in [lines], the source file at workspace-relative [path]. [kotlin] selects Kotlin
   * lexing (nested block comments, raw strings without escapes); otherwise Java's.
   */
  static InlineMarkers parse(String path, List<String> lines, boolean kotlin) {
    boolean[] startsInCode = startsInCode(lines, kotlin);
    List<Marker> markers = new ArrayList<>();
    List<String> warnings = new ArrayList<>();
    List<Pending> pending = new ArrayList<>();
    for (int i = 0; i < lines.size(); i++) {
      String text = lines.get(i).trim();
      int number = i + 1;
      if (text.isEmpty()) continue;
      if (startsInCode[i] && text.startsWith("//") && isMarker(text)) {
        String[] parsed = parse(text);
        if (parsed[0] == null) {
          warnings.add("pit: " + path + ":" + number + ": " + parsed[1] + "; the marker is ignored");
        } else {
          pending.add(new Pending(number, parsed[0], parsed[1]));
        }
        continue;
      }
      if (!startsInCode[i] || text.startsWith("//") || text.startsWith("/*")) continue;
      flush(path, pending, number, markers, warnings);
    }
    return new InlineMarkers(markers, warnings);
  }

  private static void flush(String path, List<Pending> pending, int target, List<Marker> markers,
      List<String> warnings) {
    for (Pending p : pending) {
      List<String> patterns = new ArrayList<>();
      for (String m : p.mutators.split(",")) if (!m.trim().isEmpty()) patterns.add(m.trim());
      Set<String> classes = MutatorSelection.classNames(patterns, path + ":" + p.line, warnings);
      markers.add(new Marker(path, p.line, target, classes, !patterns.isEmpty(), p.reason));
    }
    pending.clear();
  }

  private static boolean isMarker(String comment) {
    String body = comment.substring(2).stripLeading();
    return body.equals(KEYWORD) || body.startsWith(KEYWORD + " ");
  }

  /** `{mutator list, reason}`, or `{null, problem}`. */
  private static String[] parse(String comment) {
    String body = comment.substring(2).stripLeading().substring(KEYWORD.length()).trim();
    if (!body.startsWith("next-line")) {
      return new String[] {null, "only \"" + KEYWORD + " next-line\" is supported"};
    }
    String rest = body.substring("next-line".length());
    String head;
    String reason;
    String trimmed = rest.stripLeading();
    if (trimmed.startsWith(":")) {
      head = "";
      reason = trimmed.substring(1).trim();
    } else {
      int at = rest.indexOf(" : ");
      String end = rest.stripTrailing();
      boolean colonAtEnd = end.endsWith(" :");
      if (at < 0 && !colonAtEnd) return new String[] {null, "a marker needs \": <reason>\""};
      head = at < 0 ? end.substring(0, end.length() - 1) : rest.substring(0, at);
      reason = at < 0 ? "" : rest.substring(at + 3).trim();
    }
    if (reason.isEmpty()) return new String[] {null, "a marker needs a non-empty reason"};
    return new String[] {head, reason};
  }

  /** For each line, whether it starts outside every string, text block and block comment. */
  static boolean[] startsInCode(List<String> lines, boolean kotlin) {
    boolean[] result = new boolean[lines.size()];
    int commentDepth = 0;
    boolean inTriple = false;
    for (int n = 0; n < lines.size(); n++) {
      String line = lines.get(n);
      result[n] = commentDepth == 0 && !inTriple;
      int i = 0;
      while (i < line.length()) {
        if (commentDepth > 0) {
          if (kotlin && line.startsWith("/*", i)) {
            commentDepth++;
            i += 2;
          } else if (line.startsWith("*/", i)) {
            commentDepth--;
            i += 2;
          } else {
            i++;
          }
          continue;
        }
        if (inTriple) {
          if (!kotlin && line.charAt(i) == '\\') {
            i += 2;
          } else if (line.startsWith("\"\"\"", i)) {
            inTriple = false;
            i += 3;
          } else {
            i++;
          }
          continue;
        }
        char c = line.charAt(i);
        if (line.startsWith("//", i)) break;
        if (line.startsWith("/*", i)) {
          commentDepth = 1;
          i += 2;
        } else if (line.startsWith("\"\"\"", i)) {
          inTriple = true;
          i += 3;
        } else if (c == '"' || c == '\'') {
          // A single-line literal cannot leak across lines, so a mis-scanned Kotlin `${...}`
          // never makes a false marker.
          i++;
          while (i < line.length() && line.charAt(i) != c) i += line.charAt(i) == '\\' ? 2 : 1;
          i++;
        } else {
          i++;
        }
      }
    }
    return result;
  }
}
