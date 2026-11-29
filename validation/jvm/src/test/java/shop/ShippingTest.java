package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ShippingTest {
  @Test
  void feeIsWaivedFromTheThreshold() {
    assertEquals(49, Shipping.fee(0));
    assertEquals(49, Shipping.fee(499));
    assertEquals(0, Shipping.fee(500));
    assertEquals(0, Shipping.fee(900));
  }
}
