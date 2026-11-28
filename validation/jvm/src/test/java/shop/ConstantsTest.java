package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ConstantsTest {
  @Test
  void value() {
    assertEquals(42, Constants.VALUE);
  }
}
