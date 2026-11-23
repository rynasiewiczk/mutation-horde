package pl.rynasiewicz.mutationtesting.pit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A strict JSON reader for the small files the listener reads (PIT's tool classpath has no JSON
 * library a plugin may rely on). Objects are {@link Map}s, arrays {@link List}s, numbers
 * {@link Double}s; anything else is a {@link String}, {@link Boolean} or null.
 */
final class MiniJson {
  private final String s;
  private int i;

  private MiniJson(String s) {
    this.s = s;
  }

  /** @throws IllegalArgumentException when [text] is not one JSON value */
  static Object parse(String text) {
    MiniJson r = new MiniJson(text);
    Object value = r.value();
    r.skip();
    if (r.i < r.s.length()) throw r.error("unexpected trailing text");
    return value;
  }

  private Object value() {
    skip();
    if (i >= s.length()) throw error("unexpected end");
    char c = s.charAt(i);
    if (c == '{') return object();
    if (c == '[') return array();
    if (c == '"') return string();
    if (s.startsWith("true", i)) {
      i += 4;
      return Boolean.TRUE;
    }
    if (s.startsWith("false", i)) {
      i += 5;
      return Boolean.FALSE;
    }
    if (s.startsWith("null", i)) {
      i += 4;
      return null;
    }
    return number();
  }

  private Map<String, Object> object() {
    Map<String, Object> out = new LinkedHashMap<>();
    i++;
    skip();
    if (peekIs('}')) {
      i++;
      return out;
    }
    do {
      skip();
      String key = string();
      skip();
      expect(':');
      out.put(key, value());
      skip();
    } while (accept(','));
    expect('}');
    return out;
  }

  private List<Object> array() {
    List<Object> out = new ArrayList<>();
    i++;
    skip();
    if (peekIs(']')) {
      i++;
      return out;
    }
    do {
      out.add(value());
      skip();
    } while (accept(','));
    expect(']');
    return out;
  }

  private String string() {
    if (!peekIs('"')) throw error("expected a string");
    i++;
    StringBuilder b = new StringBuilder();
    while (i < s.length() && s.charAt(i) != '"') {
      char c = s.charAt(i++);
      if (c < 0x20) throw error("control character in a string");
      if (c != '\\') {
        b.append(c);
        continue;
      }
      if (i >= s.length()) throw error("unterminated string");
      char e = s.charAt(i++);
      switch (e) {
        case '"': b.append('"'); break;
        case '\\': b.append('\\'); break;
        case '/': b.append('/'); break;
        case 'b': b.append('\b'); break;
        case 'f': b.append('\f'); break;
        case 'n': b.append('\n'); break;
        case 'r': b.append('\r'); break;
        case 't': b.append('\t'); break;
        case 'u':
          if (i + 4 > s.length()) throw error("bad unicode escape");
          try {
            b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
          } catch (NumberFormatException ex) {
            throw error("bad unicode escape");
          }
          i += 4;
          break;
        default: throw error("bad escape");
      }
    }
    if (i >= s.length()) throw error("unterminated string");
    i++;
    return b.toString();
  }

  private Double number() {
    int start = i;
    while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
    if (start == i) throw error("unexpected character");
    try {
      return Double.valueOf(s.substring(start, i));
    } catch (NumberFormatException e) {
      throw error("bad number");
    }
  }

  private void skip() {
    while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
  }

  private boolean peekIs(char c) {
    return i < s.length() && s.charAt(i) == c;
  }

  private boolean accept(char c) {
    if (!peekIs(c)) return false;
    i++;
    return true;
  }

  private void expect(char c) {
    if (!accept(c)) throw error("expected '" + c + "'");
  }

  private IllegalArgumentException error(String what) {
    return new IllegalArgumentException(what + " at " + i);
  }
}
