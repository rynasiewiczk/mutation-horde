namespace Shop;

/// <summary>
/// A mutant of a string literal used as a case label fails to compile (Stryker.NET's schema conditional is
/// not a constant expression, and "ok" to "" is a duplicate label): it must be reported CompileError, never RuntimeError.
/// Const fields are not mutated by Stryker.NET, so the labels are literals.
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
