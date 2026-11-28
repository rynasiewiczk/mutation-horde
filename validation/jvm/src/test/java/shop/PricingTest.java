package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class PricingTest {
  @Test
  void totalSumsItems() {
    assertEquals(0, Pricing.total(List.of()));
    assertEquals(5, Pricing.total(List.of(5)));
    assertEquals(6, Pricing.total(List.of(1, 2, 3)));
    assertEquals(0, Pricing.total(List.of(-4, 4)));
  }
}
