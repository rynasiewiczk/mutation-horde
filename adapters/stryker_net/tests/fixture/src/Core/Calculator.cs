namespace Core;

public static class Calculator
{
    public static int Add(int a, int b) => a + b;

    public static bool IsPositive(int x) => x > 0;

    // Deliberately under-tested: the boundary is never asserted.
    public static int Clamp(int x, int max) => x > max ? max : x;
}
