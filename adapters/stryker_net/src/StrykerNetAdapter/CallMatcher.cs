using System.Text;
using System.Text.RegularExpressions;

namespace StrykerNetAdapter;

/// <summary>One call expression found in source text: the span from its receiver to its closing parenthesis.</summary>
public sealed record CallSite(int Start, int End, string Receiver, string Method);

/// <summary>
/// A hand-written lexical heuristic for `call` rules: it finds `receiver.Method(...)` spans in the source text of a
/// file, with strings, chars and comments blanked first. It cannot resolve types or overloads, so a receiver that is
/// an instance variable is matched by its spelling only. A mutant belongs to a call when its start lies inside the
/// call's span. This is approximate; the README lists its limits.
/// </summary>
public static partial class CallMatcher
{
    private static readonly HashSet<string> Keywords = new(StringComparer.Ordinal)
    {
        "if", "while", "for", "foreach", "switch", "lock", "using", "catch", "fixed", "nameof", "typeof", "sizeof",
        "default", "checked", "unchecked", "return", "when", "await", "new", "throw", "yield", "else", "do", "try", "is", "as", "in",
    };

    /// <summary>The text with every string, char and comment character replaced by a space (newlines kept), so offsets are unchanged.</summary>
    public static string Mask(string text) => Scan(text, null);

    /// <summary>The (start, end) span of every comment in <paramref name="text"/>, strings and chars excluded.</summary>
    public static IReadOnlyList<(int Start, int End)> Comments(string text)
    {
        var spans = new List<(int, int)>();
        Scan(text, spans);
        return spans;
    }

    private static string Scan(string text, List<(int, int)>? comments)
    {
        var sb = new StringBuilder(text.Length);
        var i = 0;
        void Blank(int count) { for (var k = 0; k < count && i < text.Length; k++, i++) sb.Append(text[i] == '\n' || text[i] == '\r' ? text[i] : ' '); }
        while (i < text.Length)
        {
            var c = text[i];
            var next = i + 1 < text.Length ? text[i + 1] : '\0';
            if (c == '/' && next == '/')
            {
                var start = i;
                while (i < text.Length && text[i] != '\n') Blank(1);
                comments?.Add((start, i));
            }
            else if (c == '/' && next == '*')
            {
                var start = i;
                Blank(2);
                while (i < text.Length && !(text[i] == '*' && i + 1 < text.Length && text[i + 1] == '/')) Blank(1);
                Blank(2);
                comments?.Add((start, i));
            }
            else if (c == '"' && text.AsSpan(i).StartsWith("\"\"\""))
            {
                Blank(3);
                while (i < text.Length && !text.AsSpan(i).StartsWith("\"\"\"")) Blank(1);
                Blank(3);
            }
            else if ((c == '@' || c == '$') && (next == '"' || next == '@' || next == '$') && QuoteAfterPrefix(text, i) is { } quote)
            {
                var verbatim = text.AsSpan(i, quote - i).Contains('@');
                Blank(quote - i + 1);
                while (i < text.Length)
                {
                    if (verbatim && text[i] == '"' && i + 1 < text.Length && text[i + 1] == '"') { Blank(2); continue; }
                    if (!verbatim && text[i] == '\\') { Blank(2); continue; }
                    if (text[i] == '"') { Blank(1); break; }
                    Blank(1);
                }
            }
            else if (c == '"')
            {
                Blank(1);
                while (i < text.Length && text[i] != '"' && text[i] != '\n')
                    Blank(text[i] == '\\' ? 2 : 1);
                Blank(1);
            }
            else if (c == '\'' && (next == '\\' || (i + 2 < text.Length && text[i + 2] == '\'')))
            {
                Blank(1);
                while (i < text.Length && text[i] != '\'' && text[i] != '\n') Blank(text[i] == '\\' ? 2 : 1);
                Blank(1);
            }
            else
            {
                sb.Append(c);
                i++;
            }
        }
        return sb.ToString();
    }

    private static int? QuoteAfterPrefix(string text, int i)
    {
        var j = i;
        while (j < text.Length && (text[j] == '@' || text[j] == '$')) j++;
        return j < text.Length && text[j] == '"' ? j : null;
    }

    /// <summary>Every call expression in <paramref name="masked"/> (see <see cref="Mask"/>), outer calls before the calls in their arguments.</summary>
    public static IReadOnlyList<CallSite> Calls(string masked)
    {
        var calls = new List<CallSite>();
        foreach (Match m in CallPattern().Matches(masked))
        {
            var method = m.Groups["m"].Value;
            if (Keywords.Contains(method) || PrecededByNew(masked, m.Index)) continue;
            var open = m.Index + m.Length - 1;
            var depth = 0;
            var end = -1;
            for (var k = open; k < masked.Length; k++)
            {
                if (masked[k] == '(') depth++;
                else if (masked[k] == ')' && --depth == 0) { end = k + 1; break; }
            }
            if (end < 0) continue;
            var receiver = Regex.Replace(m.Groups["recv"].Value, @"\s+|\?", "").TrimEnd('.');
            calls.Add(new CallSite(m.Index, end, receiver, method));
        }
        return calls;
    }

    private static bool PrecededByNew(string masked, int index)
    {
        var j = index - 1;
        while (j >= 0 && char.IsWhiteSpace(masked[j])) j--;
        return j >= 2 && masked.AsSpan(j - 2, 3).SequenceEqual("new") && (j - 3 < 0 || !char.IsLetterOrDigit(masked[j - 3]));
    }

    /// <summary>
    /// Whether <paramref name="call"/> (a rule's `&lt;target glob&gt;.&lt;method&gt;` or bare `&lt;method&gt;`) names <paramref name="site"/>.
    /// A target compares with the whole receiver chain or its last name; a qualified rule never matches an unqualified call.
    /// </summary>
    public static bool Matches(string call, CallSite site)
    {
        var dot = call.LastIndexOf('.');
        var methodPattern = Glob.Name(call[(dot + 1)..]);
        if (!methodPattern.IsMatch(site.Method)) return false;
        if (dot < 0) return true;
        if (site.Receiver.Length == 0) return false;
        var target = Glob.Name(call[..dot]);
        var last = site.Receiver[(site.Receiver.LastIndexOf('.') + 1)..];
        return target.IsMatch(site.Receiver) || target.IsMatch(last);
    }

    /// <summary>The 0-based offset of a 1-based Stryker line and column.</summary>
    public static int Offset(string text, int line, int column)
    {
        var offset = 0;
        for (var l = 1; l < line; l++)
        {
            var nl = text.IndexOf('\n', offset);
            if (nl < 0) return text.Length;
            offset = nl + 1;
        }
        return Math.Min(text.Length, offset + Math.Max(0, column - 1));
    }

    [GeneratedRegex(@"(?<recv>(?:[A-Za-z_]\w*\s*\??\s*\.\s*)+)?(?<m>[A-Za-z_]\w*)\s*(?:<[^<>;(){}]*>)?\s*\(")]
    private static partial Regex CallPattern();
}
