package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class DiscountTest {
  @Test
  void rateIs10WellAbove100And0WellBelow() {
    assertEquals(10, Discount.rate(500));
    assertEquals(0, Discount.rate(10));
  }

  @Test
  void rateAtExactly100Is10() {
    assertEquals(10, Discount.rate(100));
    assertEquals(0, Discount.rate(99));
  }
}
