package pl.rynasiewicz.mutationtesting.pit;

import java.util.Collection;
import java.util.stream.Collectors;

/** JSON string encoding; PIT's tool classpath has no JSON library a plugin may rely on. */
final class Json {
  private Json() {}

  static String str(String s) {
    if (s == null) return "null";
    StringBuilder b = new StringBuilder("\"");
    for (char c : s.toCharArray()) {
      switch (c) {
        case '"': b.append("\\\""); break;
        case '\\': b.append("\\\\"); break;
        case '\n': b.append("\\n"); break;
        case '\r': b.append("\\r"); break;
        case '\t': b.append("\\t"); break;
        default:
          if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
          else b.append(c);
      }
    }
    return b.append('"').toString();
  }

  static String strs(Collection<String> items) {
    return items.stream().map(Json::str).collect(Collectors.joining(",", "[", "]"));
  }
}
