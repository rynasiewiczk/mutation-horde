package shop;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class Flaky {
  private Flaky() {}

  /**
   * Alternates true/false over the first two calls through a counter file, then stays true, so only the
   * Unmutated test runs see the flip and the mutant runs that follow are deterministic.
   */
  public static boolean tick(Path counter) {
    try {
      int n = Files.exists(counter) ? Integer.parseInt(Files.readString(counter).trim()) : 0;
      Files.writeString(counter, Integer.toString(n + 1));
      return n >= 2 || n % 2 == 0;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
