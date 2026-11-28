package shop.nested.deep;

public final class Tax {
  private Tax() {}

  public static int rate(int amount) {
    return amount * 25 / 100;
  }
}
