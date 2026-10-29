package sample;

/** Each method is shaped for one PIT outcome; see CalculatorTest. */
public final class Calculator {
  private Calculator() {}

  /** Killed: the test checks the sum. */
  public static int add(int a, int b) {
    return a + b;
  }

  /** Survived: the test never probes the boundary at 18. */
  public static boolean isAdult(int age) {
    return age >= 18;
  }

  /** NoCoverage: no test calls it. */
  public static int twice(int x) {
    return x * 2;
  }

  /** Timeout: turning `i++` into `i--` never reaches `n`. */
  public static long countTo(long n) {
    long i = 0;
    while (i != n) {
      i++;
    }
    return i;
  }
}
