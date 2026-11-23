package pl.rynasiewicz.mutationtesting.pit.fixtures;

/**
 * Classes the call-rule tests mutate with PIT's own engine. Each method is one scenario; the tests
 * find a mutant by the fixture line it sits on, so keep one scenario per line unless a test says
 * otherwise.
 */
public class CallFixtures {
  public static class Sink {
    public void log(Object o) {}

    public void log(int a) {}

    public void log(boolean a) {}

    public void log(int a, int b) {}

    public static void stat(int a) {}
  }

  public static class SubSink extends Sink {}

  public static class Other {
    public void log(int a) {}
  }

  public static class Wrapper {
    public Wrapper(int a) {}
  }

  int total;

  void guarded(Sink audit, int x, int a) { if (x > 0) audit.log(a); }

  void arith(Sink audit, int a, int b, int c) { audit.log(a + b * c); }

  void ternary(Sink audit, int x, int a, int b) { audit.log(x > 0 ? a : b); }

  void staticTernary(int x, int a, int b) { Sink.stat(x > 0 ? a : b); }

  void both(Sink audit, boolean a, boolean b) { audit.log(a && b); }

  void viaLocal(Sink audit, int a, int b) { int t = a + b; audit.log(t); }

  void multiLine(Sink audit, int a, int b, int c) {
    audit.log(
        a + b,
        c * 2);
  }

  void neighbours(Sink audit, int a, int b) {
    audit.log(a);
    total = a * b;
  }

  void overloads(Sink audit, int a) {
    audit.log(a);
    audit.log("s");
    audit.log(a, a + 1);
  }

  Runnable lambda(Sink audit, int a) {
    total = a * 2;
    return () -> audit.log(a + 1);
  }

  void subclass(SubSink s, int a) { s.log(a + 1); }

  void other(Other o, int a) { o.log(a + 1); }

  void construct(Sink audit, int a) { audit.log(new Wrapper(a + 1)); }

  void nested(Sink audit, int x, int y, int a, int b, int c) { audit.log(x > 0 ? (y > 0 ? a : b) : c); }

  void afterBranch(Sink audit, int x, int a) {
    if (x > 0) { total = x + 1; }
    audit.log(a);
  }

  void narrow(Sink audit, int a) { audit.log((int) (a + 1L)); }

  void widen(Sink audit, double d) { audit.log((int) (d * 2.0)); }

  void fieldInc(Sink audit) { audit.log(this.total++); }

  void arrInc(Sink audit, int[] arr, int i) { audit.log(arr[i]++); }

  void tryCatch(Sink audit, int a) {
    try {
      audit.log(a + 1);
    } catch (RuntimeException e) {
      total = a * 2;
    }
  }

  void switched(Sink audit, int a) {
    switch (a) {
      case 1:
        audit.log(a + 1);
        break;
      default:
        total = a * 2;
    }
  }
}
