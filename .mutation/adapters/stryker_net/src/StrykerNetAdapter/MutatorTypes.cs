using System.Text.RegularExpressions;

namespace StrykerNetAdapter;

/// <summary>
/// Maps the `mutatorName` of a Stryker.NET report (a display name such as "Equality mutation") to the type token its
/// `ignore-mutations` option, `// Stryker disable once` comment and a rule's `mutators` filter use. A name not known maps
/// to null: a mutator-filtered rule never matches it and "Ignore..." is not offered. The table follows the 5.0.0 display
/// names; the mapped report carries the result as `ignoreMarkerFilter` on each mutant, so core holds no copy of the table.
/// </summary>
public static partial class MutatorTypes
{
    private static readonly Dictionary<string, string> Known = new(StringComparer.Ordinal)
    {
        ["arithmetic mutation"] = "Arithmetic",
        ["equality mutation"] = "Equality",
        ["block removal mutation"] = "Block",
        ["statement mutation"] = "Statement",
        ["boolean mutation"] = "Boolean",
        ["negate expression"] = "Boolean",
        ["logical mutation"] = "Logical",
        ["string mutation"] = "String",
        ["linq method mutation"] = "Linq",
        ["math method mutation"] = "Math",
        ["string method mutation"] = "StringMethod",
        ["null coalescing mutation"] = "NullCoalescing",
        ["array initializer mutation"] = "Initializer",
        ["collection initializer mutation"] = "Initializer",
        ["object initializer mutation"] = "Initializer",
        ["initializer mutation"] = "Initializer",
        ["checked statement mutation"] = "Checked",
        ["remove checked expression"] = "Checked",
        ["bitwise mutation"] = "Bitwise",
        ["update operator mutation"] = "Update",
        ["unary mutation"] = "Unary",
        ["collection expression mutation"] = "CollectionExpression",
        ["assignment statement mutation"] = "Assignment",
    };

    /// <summary>
    /// Every type token <see cref="Of"/> can return, sorted: the mutators `describe` reports, so a run's fingerprint
    /// is tracked and its results can be reused (ADR 0030). It is a constant table stamp, not the effective set: the tool
    /// version, `strykerConfig` (`mutation-level`, ignores) and the ignore file carry what really changes the mutants.
    /// </summary>
    public static IReadOnlyList<string> All { get; } = Known.Values
        .Concat(["Conditional", "Regex", "Assignment", "Update", "Unary", "Boolean", "Bitwise"])
        .Distinct().Order(StringComparer.Ordinal).ToList();

    public static string? Of(string? mutatorName)
    {
        if (string.IsNullOrWhiteSpace(mutatorName)) return null;
        var name = mutatorName.Trim().ToLowerInvariant();
        if (name.StartsWith("conditional (", StringComparison.Ordinal)) return "Conditional";
        if (name.StartsWith("regex", StringComparison.Ordinal)) return "Regex";
        if (AssignmentPattern().IsMatch(name)) return "Assignment";
        if (KindPattern().Match(name) is { Success: true } kind) return ByKind(kind.Groups[1].Value);
        var cut = name.IndexOf(" (", StringComparison.Ordinal);
        return Known.GetValueOrDefault(cut < 0 ? name : name[..cut]);
    }

    /// <summary>`{Kind} to {Kind} mutation` and `{Kind} to un-{Kind} mutation`: the type follows the first kind.</summary>
    private static string? ByKind(string kind) => kind switch
    {
        _ when kind.Contains("increment") || kind.Contains("decrement") => "Update",
        _ when kind.Contains("unaryminus") || kind.Contains("unaryplus") => "Unary",
        _ when kind.Contains("logicalnot") => "Boolean",
        _ when kind.Contains("shift") || kind.StartsWith("bitwise") => "Bitwise",
        _ => null,
    };

    [GeneratedRegex(@"^\w*assignmentexpression to \w*assignmentexpression mutation$")]
    private static partial Regex AssignmentPattern();

    [GeneratedRegex(@"^(\w+) to (?:un-)?\w+ mutation$")]
    private static partial Regex KindPattern();
}
