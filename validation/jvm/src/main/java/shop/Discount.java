package shop;

public final class Discount {
  private Discount() {}

  /** Known survivor: the {@code >= 100} boundary is untested, so {@code >=} to {@code >} survives. */
  public static int rate(int total) {
    if (total >= 100) {
      return 10;
    }
    return 0;
  }
}
