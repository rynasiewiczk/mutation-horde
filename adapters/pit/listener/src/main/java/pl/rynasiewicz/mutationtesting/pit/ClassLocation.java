package pl.rynasiewicz.mutationtesting.pit;

import java.net.URI;
import java.net.URL;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.pitest.classpath.ClassPath;

/**
 * Where a class lives on PIT's class path: its class file (a directory root) or its archive (a jar root), so a test's
 * source can be chosen from the module that built it rather than from the module under mutation.
 */
interface ClassLocation {
  /** The class file or archive holding the class [className] (Java name), or null when unknown. */
  Path of(String className);

  /** A location that knows nothing. */
  ClassLocation NONE = name -> null;

  static ClassLocation of(ClassPath classPath) {
    if (classPath == null) return NONE;
    return name -> {
      try {
        return locate(classPath.findResource(name.replace('.', '/') + ".class"));
      } catch (RuntimeException e) {
        return null;
      }
    };
  }

  /**
   * The file-system path a class-file URL points into: the file itself for `file:`, the archive for `jar:` (cut at
   * `!/`). PIT builds a `jar:` URL from the raw archive path (`jar:file:C:\x y\t.jar!/a/B.class`), so a text that is
   * not a valid URI is read as a plain path. Null for a null or any other URL, or one that is not a valid path.
   */
  static Path locate(URL url) {
    if (url == null) return null;
    try {
      String text = url.toString();
      if (text.startsWith("jar:")) {
        int bang = text.indexOf("!/");
        text = text.substring("jar:".length(), bang < 0 ? text.length() : bang);
      }
      if (!text.startsWith("file:")) return null;
      try {
        return Paths.get(new URI(text));
      } catch (Exception e) {
        return Paths.get(text.substring("file:".length()));
      }
    } catch (Exception e) {
      return null;
    }
  }
}
