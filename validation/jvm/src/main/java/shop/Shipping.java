package shop;

import shop.rules.Limits;

public final class Shipping {
  private Shipping() {}

  /** Free from the threshold up; every mutant of fee is detected by ShippingTest. */
  public static int fee(int total) {
    return total >= Limits.THRESHOLD ? 0 : 49;
  }
}
