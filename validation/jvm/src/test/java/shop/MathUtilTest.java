package shop;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MathUtilTest {
  @Test
  void abs() {
    assertEquals(3, MathUtil.abs(-3));
    assertEquals(3, MathUtil.abs(3));
    assertEquals(0, MathUtil.abs(0));
  }
}
