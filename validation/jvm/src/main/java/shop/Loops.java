package shop;

public final class Loops {
  private Loops() {}

  /** The {@code +} to {@code -} mutant of {@code i = i + 1} never terminates (Timeout). */
  public static long spin(int n) {
    long i = 0;
    long s = 0;
    while (i < n) {
      s = s + i;
      i = i + 1;
    }
    return s;
  }
}
