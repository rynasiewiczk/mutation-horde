namespace Shop;

/// <summary>Audit logging with no observable effect on results: the target of the call Ignore rule.</summary>
public static class Audit
{
    public static readonly List<string> Entries = new();

    public static void Log(string message)
    {
        Entries.Add(message);
    }
}
