package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class LoopsTest {
  @Test
  void spinSums0ToNMinus1() {
    assertEquals(10, Loops.spin(5));
    assertEquals(0, Loops.spin(0));
  }
}
