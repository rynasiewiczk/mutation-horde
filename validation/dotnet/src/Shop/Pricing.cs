namespace Shop;

public static class Pricing
{
    /// <summary>Fully killed: every mutant of Total is detected by PricingTests.</summary>
    public static int Total(IReadOnlyList<int> items)
    {
        int sum = 0;
        foreach (int item in items)
        {
            sum = sum + item;
        }
        return sum;
    }

    /// <summary>Deliberately never called by any test (NoCoverage).</summary>
    public static string LegacyFormat(int amount)
    {
        return "SEK " + amount;
    }
}
