package shop;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class Flaky {
  private Flaky() {}

  /**
   * Alternates true/false over the first two calls through a counter file, then stays true. A null counter
   * (the test passes one only in the Unmutated test runs) never alternates, so PIT's own runs and every
   * mutant run are deterministic.
   */
  public static boolean tick(Path counter) {
    if (counter == null) {
      return true;
    }
    try {
      int n = Files.exists(counter) ? Integer.parseInt(Files.readString(counter).trim()) : 0;
      Files.writeString(counter, Integer.toString(n + 1));
      return n >= 2 || n % 2 == 0;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
