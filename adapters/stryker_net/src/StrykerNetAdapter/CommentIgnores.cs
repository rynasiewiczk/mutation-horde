using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace StrykerNetAdapter;

/// <summary>
/// Stryker.NET's own `// Stryker disable [once] &lt;types&gt; [: reason]` and `// Stryker restore &lt;types&gt;` comments. Stryker.NET
/// already ignores the mutants; this names the comment (`&lt;path&gt;:&lt;line&gt;`) on each ignored mutant and warns about a
/// comment that ignores nothing. The attribution is a source scan: `once` is matched to the nearest preceding comment
/// that covers the mutant's type, a block to the last `disable` that is still open. Comment ignores cannot be audited.
/// </summary>
public static partial class CommentIgnores
{
    private sealed record Directive(int Offset, int End, int Line, bool Restore, bool Once, bool All, HashSet<string> Types);

    /// <summary>Names the comment on each comment-ignored mutant of the target files; returns how many there are.</summary>
    public static int Apply(JsonObject stryker, string root, IReadOnlyList<string> targets, Action<string> warn)
    {
        var comparison = OperatingSystem.IsWindows() ? StringComparison.OrdinalIgnoreCase : StringComparison.Ordinal;
        var ignored = 0;
        var foreignMarkers = new List<string>();
        foreach (var (key, value) in stryker["files"]?.AsObject() ?? [])
        {
            var relative = Mapping.Rebase(root, key);
            var target = relative is null ? null : targets.FirstOrDefault(t => string.Equals(t, relative, comparison));
            if (target is null || value is not JsonObject file) continue;
            var source = (string?)file["source"] ?? "";
            var spans = CallMatcher.Comments(source);
            var masked = CallMatcher.Mask(source);
            var lineOf = (int offset) => source.AsSpan(0, Math.Min(offset, source.Length)).Count('\n') + 1;
            var directives = new List<Directive>();
            foreach (var (start, end) in spans)
            {
                var text = source[start..end];
                if (ForeignMarker().IsMatch(text)) foreignMarkers.Add($"{target}:{lineOf(start)}");
                if (Parse(text, start, end, lineOf(start)) is { } directive) directives.Add(directive);
            }
            var used = new HashSet<Directive>();
            foreach (var node in file["mutants"]?.AsArray() ?? [])
            {
                if (node is not JsonObject mutant || directives.Count == 0) continue;
                var start = mutant["location"]?["start"];
                if (start?["line"] is not { } line || start["column"] is not { } column) continue;
                var offset = CallMatcher.Offset(source, (int)line, (int)column);
                var governing = Governing(directives, offset, MutatorTypes.Of((string?)mutant["mutatorName"]), masked);
                if (governing is null) continue;
                used.Add(governing);
                var reason = (string?)mutant["statusReason"];
                if ((string?)mutant["status"] != "Ignored" || reason is null || reason.StartsWith("Removed by", StringComparison.Ordinal)
                    || reason.Contains("(ignored by ", StringComparison.Ordinal)) continue;
                mutant["statusReason"] = $"{reason} (ignored by {target}:{governing.Line})";
                ignored++;
            }
            foreach (var stale in directives.Where(d => !d.Restore && !used.Contains(d)))
                warn($"stryker-net: stale Stryker comment {target}:{stale.Line}: no mutant in the target is ignored by it");
        }
        if (foreignMarkers.Count > 0)
            warn($"stryker-net: Stryker.NET does not read // mutation-ignore comments ({foreignMarkers.Count}: {string.Join(", ", foreignMarkers.Take(5))}); use // Stryker disable once <Type> instead");
        return ignored;
    }

    private static Directive? Governing(List<Directive> directives, int offset, string? type, string masked)
    {
        var open = new List<Directive>();
        Directive? once = null;
        foreach (var d in directives.Where(d => d.Offset < offset))
        {
            if (d.Restore) open.RemoveAll(o => d.All || o.Types.Overlaps(d.Types));
            else if (d.Once) { if (Covers(d, type)) once = d; }
            else open.Add(d);
        }
        if (once is not null && !masked.AsSpan(once.End, Math.Max(0, Math.Min(offset, masked.Length) - once.End)).Contains(';')) return once;
        return open.LastOrDefault(o => Covers(o, type)) ?? once;
    }

    private static bool Covers(Directive d, string? type) => d.All || (type is not null && d.Types.Contains(type));

    private static Directive? Parse(string comment, int start, int end, int line)
    {
        var m = DirectivePattern().Match(comment);
        if (!m.Success) return null;
        var types = m.Groups["types"].Value.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        var all = types.Any(t => t.Equals("all", StringComparison.OrdinalIgnoreCase));
        return new Directive(start, end, line, m.Groups["kind"].Value.Equals("restore", StringComparison.OrdinalIgnoreCase),
            m.Groups["once"].Success, all, new HashSet<string>(types, StringComparer.OrdinalIgnoreCase));
    }

    [GeneratedRegex(@"^(?://|/\*)\s*Stryker\s+(?<kind>disable|restore)\s+(?<once>once\s+)?(?<types>[\w,\s]+?)\s*(?::.*)?(?:\*/)?\s*$", RegexOptions.IgnoreCase)]
    private static partial Regex DirectivePattern();

    [GeneratedRegex(@"^(?://|/\*)\s*mutation-ignore\b")]
    private static partial Regex ForeignMarker();
}
