namespace Lib;

public static class B
{
    public static int Add(int a, int b) => a + b;

    // Deliberately under-tested until the spike edits the test file.
    public static int Clamp(int x, int max) => x > max ? max : x;
}
