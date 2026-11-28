namespace Shop;

public static class Flaky
{
    /// <summary>
    /// Alternates true/false over the first two calls through a counter file, then stays true, so only the
    /// Unmutated test runs see the flip and the mutant runs that follow are deterministic.
    /// </summary>
    public static bool Tick(string counterPath)
    {
        var n = File.Exists(counterPath) ? int.Parse(File.ReadAllText(counterPath)) : 0;
        File.WriteAllText(counterPath, (n + 1).ToString());
        return n >= 2 || n % 2 == 0;
    }
}
