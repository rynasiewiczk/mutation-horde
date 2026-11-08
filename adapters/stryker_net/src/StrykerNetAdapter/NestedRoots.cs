namespace StrykerNetAdapter;

/// <summary>
/// The other workspaces' roots inside this one, which the controller passes so the adapter leaves
/// their trees (a nested Flutter app's `build/`) unwalked.
/// </summary>
public static class NestedRoots
{
    /// <summary>Newline-separated workspace-relative `/` paths; unset when there are none.</summary>
    public const string Variable = "MUTATION_NESTED_ROOTS";

    public static IReadOnlySet<string> FromEnvironment() => Parse(Environment.GetEnvironmentVariable(Variable));

    public static IReadOnlySet<string> Parse(string? value) =>
        (value ?? "").Split('\n', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
            .Select(p => p.Replace('\\', '/').Trim('/'))
            .Where(p => p.Length > 0)
            .ToHashSet(StringComparer.OrdinalIgnoreCase);
}
