namespace Shop;

public static class MathUtil
{
    public static int Abs(int x)
    {
        // Stryker disable once Equality : the >= to > mutant is equivalent, both branches return 0 at x == 0
        return x >= 0 ? x : -x;
    }
}
