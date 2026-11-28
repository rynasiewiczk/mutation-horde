using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace StrykerNetAdapter;

/// <summary>
/// The workspace's `MUTATION_MUTATORS` selection (`{"include":[...],"exclude":[...]}`) as Stryker.NET's
/// `ignore-mutations`. Stryker.NET has no include option, so include becomes every known type not named,
/// and exclude is added on top, so exclude wins. Names are case-insensitive globs (`*`, `?`); an unknown name is a
/// warning, not a failure.
/// </summary>
public static class MutatorSelection
{
    public const string EnvName = "MUTATION_MUTATORS";

    /// <summary>The legal `ignore-mutations` values of Stryker.NET 5.0.0 (its validation message lists them; the option parses them case-insensitively).</summary>
    public static readonly IReadOnlyList<string> KnownTypes =
    [
        "Statement", "Arithmetic", "Block", "Equality", "Boolean", "Logical", "Assignment", "Unary", "Update", "Checked",
        "Linq", "String", "Bitwise", "Initializer", "Regex", "NullCoalescing", "Math", "StringMethod", "Conditional",
        "CollectionExpression",
    ];

    /// <summary>The `ignore-mutations` list for <paramref name="json"/>; empty when nothing is selected.</summary>
    public static IReadOnlyList<string> IgnoreList(string? json, Action<string> warn)
    {
        if (string.IsNullOrWhiteSpace(json)) return [];
        JsonNode? root;
        try { root = JsonNode.Parse(json); }
        catch (System.Text.Json.JsonException e) { warn($"ignored an unreadable {EnvName}: {e.Message}"); return []; }
        var include = Names(root?["include"], "include", warn);
        var includeGiven = (root?["include"]?.AsArray() ?? []).Any(n => !string.IsNullOrWhiteSpace((string?)n));
        var exclude = Names(root?["exclude"], "exclude", warn);
        var ignored = new List<string>();
        // An include naming nothing known selects nothing: every type is ignored, so the run has zero mutants.
        if (includeGiven && include.Count == 0) warn($"stryker-net: no name in mutators.include is a known mutator; no mutants will run");
        if (includeGiven) ignored.AddRange(KnownTypes.Where(t => !include.Contains(t)));
        ignored.AddRange(KnownTypes.Where(t => exclude.Contains(t) && !ignored.Contains(t)));
        return ignored;
    }

    /// <summary>The known types matched by the glob patterns of <paramref name="list"/>; a pattern matching none warns.</summary>
    private static HashSet<string> Names(JsonNode? list, string key, Action<string> warn) =>
        Resolve((list?.AsArray() ?? []).Select(n => (string?)n).OfType<string>(), $"mutators.{key}", warn);

    /// <summary>The known types matched by <paramref name="patterns"/> (case-insensitive globs); a pattern matching none warns, naming <paramref name="where"/>.</summary>
    public static HashSet<string> Resolve(IEnumerable<string> patterns, string where, Action<string> warn)
    {
        var found = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var pattern in patterns)
        {
            if (string.IsNullOrWhiteSpace(pattern)) continue;
            var regex = new Regex("^" + string.Join(".*", pattern.Trim().Split('*').Select(part => string.Join(".", part.Split('?').Select(Regex.Escape)))) + "$", RegexOptions.IgnoreCase);
            var matched = KnownTypes.Where(t => regex.IsMatch(t)).ToList();
            if (matched.Count == 0)
                warn($"stryker-net: unknown mutator '{pattern}' in {where} (known: {string.Join(", ", KnownTypes)}); ignored");
            found.UnionWith(matched);
        }
        return found;
    }
}
