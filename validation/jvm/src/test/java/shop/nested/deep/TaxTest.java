package shop.nested.deep;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TaxTest {
  @Test
  void rateIs25Percent() {
    assertEquals(50, Tax.rate(200));
    assertEquals(0, Tax.rate(0));
  }
}
