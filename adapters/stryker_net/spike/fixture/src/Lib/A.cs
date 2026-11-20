namespace Lib;

// A depends on Limits (a different file). A itself is never edited by the spike.
public static class A
{
    public static bool IsBig(int x) => x >= Limits.Threshold;

    public static int Double(int x) => x * 2;
}
