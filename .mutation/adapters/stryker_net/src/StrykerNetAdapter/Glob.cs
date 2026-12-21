using System.Text;
using System.Text.RegularExpressions;

namespace StrykerNetAdapter;

/// <summary>The adapter's own glob matcher, for rule paths and Stryker's `mutate` patterns: `**` crosses folders, `*` and `?` do not.</summary>
public static class Glob
{
    private static readonly RegexOptions Options =
        OperatingSystem.IsWindows() ? RegexOptions.IgnoreCase | RegexOptions.CultureInvariant : RegexOptions.CultureInvariant;

    /// <summary>A path glob as an anchored regex over `/` paths.</summary>
    public static Regex Path(string glob)
    {
        var g = glob.Replace('\\', '/');
        var sb = new StringBuilder("^");
        for (var i = 0; i < g.Length; i++)
        {
            var c = g[i];
            if (c == '*' && i + 1 < g.Length && g[i + 1] == '*')
            {
                var slash = i + 2 < g.Length && g[i + 2] == '/';
                sb.Append(slash ? "(?:.*/)?" : ".*");
                i += slash ? 2 : 1;
            }
            else if (c == '*') sb.Append("[^/]*");
            else if (c == '?') sb.Append("[^/]");
            else sb.Append(Regex.Escape(c.ToString()));
        }
        return new Regex(sb.Append('$').ToString(), Options);
    }

    /// <summary>A name pattern (`*` any run, `?` one character), case-insensitive: method and type names.</summary>
    public static Regex Name(string pattern) =>
        new("^" + string.Join(".*", pattern.Split('*').Select(p => string.Join(".", p.Split('?').Select(Regex.Escape)))) + "$",
            RegexOptions.IgnoreCase | RegexOptions.CultureInvariant);

    /// <summary>Rewrites a workspace-relative glob as relative to <paramref name="folder"/>; null when it can only match elsewhere.</summary>
    public static string? RebaseTo(string glob, string folder)
    {
        var g = glob.Replace('\\', '/');
        if (folder.Length == 0 || g.StartsWith("**", StringComparison.Ordinal)) return g;
        var parts = g.Split('/');
        var folders = folder.Trim('/').Split('/');
        if (parts.Length <= folders.Length) return null;
        for (var i = 0; i < folders.Length; i++)
            if (parts[i] == "**" || !Path(parts[i]).IsMatch(folders[i])) return null;
        return string.Join('/', parts.Skip(folders.Length));
    }
}
