package shop.rules;

public final class Limits {
  private Limits() {}

  /** A compile-time constant: javac inlines it into every use, so the compiled Shipping has no reference to Limits. */
  public static final int THRESHOLD = 500;
}
