package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class PricingTest {
  @Test
  void totalSumsItems() {
    assertEquals(0, Pricing.total(List.of()));
    assertEquals(0, Pricing.total(List.of(-4, 4)));
  }
}
