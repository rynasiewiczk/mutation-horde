package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class CheckoutTest {
  @Test
  void runReturnsAmountPlusOneAndAudits() {
    Audit.ENTRIES.clear();
    assertEquals(10, Checkout.run(9));
    assertEquals(List.of("checkout"), Audit.ENTRIES);
  }
}
