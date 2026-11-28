namespace Shop;

public static class Flaky
{
    /// <summary>Alternates true/false across calls through a counter file.</summary>
    public static bool Tick(string counterPath)
    {
        var n = File.Exists(counterPath) ? int.Parse(File.ReadAllText(counterPath)) : 0;
        File.WriteAllText(counterPath, (n + 1).ToString());
        return n % 2 == 0;
    }
}
