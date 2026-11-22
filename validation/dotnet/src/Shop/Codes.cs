namespace Shop;

/// <summary>
/// A mutant of a string literal used as a case label can fail to compile (duplicate case label):
/// it must be reported CompileError, never RuntimeError.
/// </summary>
public static class Codes
{
    public static string Label(string code)
    {
        switch (code)
        {
            case "":
                return "none";
            case "ok":
                return "fine";
            default:
                return "other";
        }
    }
}
