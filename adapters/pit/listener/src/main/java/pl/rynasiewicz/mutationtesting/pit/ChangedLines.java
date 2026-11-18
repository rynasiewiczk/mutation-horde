package pl.rynasiewicz.mutationtesting.pit;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The line ranges a diff run may mutate, from the JSON file the controller names in
 * `MUTATION_CHANGED_LINES`: `{"workspace/relative/File.kt": [[start, end], ...]}`, 1-based
 * inclusive. Parsed by hand: PIT's tool classpath has no JSON library a plugin may rely on.
 */
final class ChangedLines {
  static final String ENV = "MUTATION_CHANGED_LINES";

  private final Map<String, List<int[]>> ranges;

  private ChangedLines(Map<String, List<int[]>> ranges) {
    this.ranges = ranges;
  }

  /** The ranges named by [env], or null when the variable is unset (no filtering). */
  static ChangedLines fromEnv(Map<String, String> env) {
    String path = env.get(ENV);
    if (path == null || path.isEmpty()) return null;
    try {
      return parse(Files.readString(Path.of(path), StandardCharsets.UTF_8));
    } catch (IOException e) {
      // Testing every mutant would silently turn a diff run into a full one.
      throw new UncheckedIOException("cannot read " + ENV + " file " + path, e);
    }
  }

  static ChangedLines parse(String json) {
    Map<String, List<int[]>> out = new HashMap<>();
    Cursor c = new Cursor(json);
    c.expect('{');
    if (c.peek() == '}') return new ChangedLines(out);
    do {
      String file = c.string();
      c.expect(':');
      List<int[]> list = new ArrayList<>();
      c.expect('[');
      if (c.peek() != ']') {
        do {
          c.expect('[');
          int start = c.number();
          c.expect(',');
          int end = c.number();
          c.expect(']');
          list.add(new int[] {start, end});
        } while (c.accept(','));
      }
      c.expect(']');
      out.put(file, list);
    } while (c.accept(','));
    c.expect('}');
    return new ChangedLines(out);
  }

  /** Whether [line] of [file] is in a changed range; a file the map does not name has none. */
  boolean contains(String file, int line) {
    for (int[] r : ranges.getOrDefault(file, List.of())) {
      if (line >= r[0] && line <= r[1]) return true;
    }
    return false;
  }

  private static final class Cursor {
    private final String s;
    private int i;

    Cursor(String s) {
      this.s = s;
    }

    char peek() {
      skip();
      if (i >= s.length()) throw error("unexpected end");
      return s.charAt(i);
    }

    boolean accept(char ch) {
      if (peek() != ch) return false;
      i++;
      return true;
    }

    void expect(char ch) {
      if (!accept(ch)) throw error("expected '" + ch + "'");
    }

    int number() {
      peek();
      int start = i;
      while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
      if (start == i) throw error("expected a number");
      return Integer.parseInt(s.substring(start, i));
    }

    String string() {
      expect('"');
      StringBuilder b = new StringBuilder();
      while (i < s.length() && s.charAt(i) != '"') {
        char ch = s.charAt(i++);
        if (ch == (char) 92) {
          char e = s.charAt(i++);
          switch (e) {
            case 'n': b.append('\n'); break;
            case 't': b.append('\t'); break;
            case 'r': b.append('\r'); break;
            case 'u': b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; break;
            default: b.append(e);
          }
        } else {
          b.append(ch);
        }
      }
      if (i >= s.length()) throw error("unterminated string");
      i++;
      return b.toString();
    }

    private void skip() {
      while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
    }

    private IllegalArgumentException error(String what) {
      return new IllegalArgumentException("changed lines JSON: " + what + " at " + i);
    }
  }
}
