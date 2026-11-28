package shop;

import java.util.List;

public final class Pricing {
  private Pricing() {}

  /** Fully killed: every mutant of total is detected by PricingTest. */
  public static int total(List<Integer> items) {
    int sum = 0;
    for (int item : items) {
      sum = sum + item;
    }
    return sum;
  }

  /** Deliberately never called by any test (NoCoverage). */
  public static String legacyFormat(int amount) {
    return "SEK " + amount;
  }
}
