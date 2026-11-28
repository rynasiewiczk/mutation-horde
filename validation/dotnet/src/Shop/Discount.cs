namespace Shop;

public static class Discount
{
    /// <summary>Known survivor: the >= 100 boundary is untested, so >= to > survives.</summary>
    public static int Rate(int total)
    {
        if (total >= 100)
        {
            return 10;
        }
        return 0;
    }
}
