using System.Text.RegularExpressions;

namespace StrykerNetAdapter;

/// <summary>
/// Maps the `mutatorName` of a Stryker.NET report (a display name such as "Equality mutation") to the type token its
/// `ignore-mutations` option and a rule's `mutators` filter use. A name not listed maps to null: a mutator-filtered
/// rule never matches it, and "Ignore..." is not offered for it.
/// </summary>
public static partial class MutatorTypes
{
    private static readonly Dictionary<string, string> Known = new(StringComparer.OrdinalIgnoreCase)
    {
        ["Arithmetic mutation"] = "Arithmetic",
        ["Equality mutation"] = "Equality",
        ["Conditional (true) mutation"] = "Conditional",
        ["Conditional (false) mutation"] = "Conditional",
        ["Block removal mutation"] = "Block",
        ["Statement mutation"] = "Statement",
        ["Boolean mutation"] = "Boolean",
        ["Logical mutation"] = "Logical",
        ["String mutation"] = "String",
        ["Linq method mutation"] = "Linq",
        ["Checked statement mutation"] = "Checked",
        ["Regex mutation"] = "Regex",
        ["Null coalescing mutation"] = "NullCoalescing",
        ["Math method mutation"] = "Math",
        ["String method mutation"] = "StringMethod",
        ["Initializer mutation"] = "Initializer",
        ["Bitwise mutation"] = "Bitwise",
        ["Update operator mutation"] = "Update",
        ["Unary mutation"] = "Unary",
        ["Collection expression mutation"] = "CollectionExpression",
    };

    public static string? Of(string? mutatorName)
    {
        if (string.IsNullOrWhiteSpace(mutatorName)) return null;
        if (Known.TryGetValue(mutatorName.Trim(), out var type)) return type;
        return AssignmentPattern().IsMatch(mutatorName) ? "Assignment" : null;
    }

    [GeneratedRegex(@"^\w*AssignmentExpression to \w*AssignmentExpression mutation$|^Assignment statement mutation$", RegexOptions.IgnoreCase)]
    private static partial Regex AssignmentPattern();
}
