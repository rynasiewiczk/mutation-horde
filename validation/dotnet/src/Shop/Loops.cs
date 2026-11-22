namespace Shop;

public static class Loops
{
    /// <summary>The + to - mutant of i = i + 1 never terminates (Timeout).</summary>
    public static long Spin(int n)
    {
        long i = 0;
        long s = 0;
        while (i < n)
        {
            s = s + i;
            i = i + 1;
        }
        return s;
    }
}
