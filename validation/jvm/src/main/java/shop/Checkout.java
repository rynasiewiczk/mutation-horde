package shop;

public final class Checkout {
  private Checkout() {}

  public static int run(int amount) {
    Audit.log("checkout");
    return amount + 1;
  }
}
