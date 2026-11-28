package shop;

public final class MathUtil {
  private MathUtil() {}

  /** {@code >=} to {@code >} is an equivalent mutant: both branches return 0 at x == 0. */
  public static int abs(int x) {
    return x >= 0 ? x : -x;
  }
}
