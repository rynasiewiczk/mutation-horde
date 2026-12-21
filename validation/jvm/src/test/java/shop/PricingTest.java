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

  @Test
  void legacyFormatPrefixesCurrency() {
    assertEquals("SEK 0", Pricing.legacyFormat(0));
    assertEquals("SEK 125", Pricing.legacyFormat(125));
    assertEquals("SEK -7", Pricing.legacyFormat(-7));
  }
}
