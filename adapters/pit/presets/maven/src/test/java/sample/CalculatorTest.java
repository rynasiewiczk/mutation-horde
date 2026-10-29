package sample;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CalculatorTest {
  @Test
  void adds() {
    assertEquals(5, Calculator.add(2, 3));
  }

  @Test
  void adultsAreFarFromTheBoundary() {
    assertTrue(Calculator.isAdult(30));
    assertFalse(Calculator.isAdult(5));
  }

  @Test
  void countsUp() {
    assertEquals(5, Calculator.countTo(5));
  }
}
