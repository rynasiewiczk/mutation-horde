using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace StrykerNetAdapter;

/// <summary>One usable rule of `mutation-ignore.json`; <see cref="Index"/> is its position in the file, valid or not.</summary>
public sealed record IgnoreRule(int Index, string? Path, string? Call, IReadOnlyList<string> Mutators, bool HasMutatorFilter, string Reason)
{
    public string Source => $"{IgnoreRules.FileName}#{Index}";

    /// <summary>The `auditIgnore` id: the rule's file and content, not its index, so a rule inserted above it keeps the id.</summary>
    public string AuditId => $"{IgnoreRules.FileName}:{(Path is not null ? "path=" + Path : "call=" + Call)}"
        + (HasMutatorFilter && Mutators.Count > 0 ? " mutators=" + string.Join(",", Mutators.Order(StringComparer.Ordinal)) : "");

    /// <summary>The status reason of a mutant this rule ignores.</summary>
    public string StatusReason => $"{Reason} (ignored by {Source})";
}

/// <summary>
/// `mutation-ignore.json` in the workspace root, as the other adapters read it: `{"rules": [{"path" | "call",
/// "mutators"?, "reason"}]}`. A rule with a missing or blank reason is rejected with a warning and the others still
/// apply. A file that is not usable as a whole is <see cref="Malformed"/>: no rule applies and the run is partial
/// (fail closed, as on every adapter). A rule's `mutators` name Stryker.NET mutator types, matched as globs.
/// </summary>
public sealed class IgnoreRules
{
    public const string FileName = "mutation-ignore.json";

    public IReadOnlyList<IgnoreRule> Rules { get; }
    public IReadOnlyList<string> Warnings { get; }
    public bool Malformed { get; }

    private IgnoreRules(IReadOnlyList<IgnoreRule> rules, IReadOnlyList<string> warnings, bool malformed)
    {
        Rules = rules;
        Warnings = warnings;
        Malformed = malformed;
    }

    public static IgnoreRules None { get; } = new([], [], false);

    /// <summary>The file under <paramref name="root"/>; a missing file is no rules, an unreadable one is malformed.</summary>
    public static IgnoreRules Read(string root)
    {
        var path = System.IO.Path.Combine(root, FileName);
        if (!File.Exists(path)) return None;
        try { return Parse(File.ReadAllText(path)); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { return FailClosed($"cannot be read: {e.Message}"); }
    }

    /// <summary>The SHA-256 of the file, or `none` when it does not exist; part of `describe`'s fingerprint.</summary>
    public static string Fingerprint(string root)
    {
        var path = System.IO.Path.Combine(root, FileName);
        if (!File.Exists(path)) return "none";
        try { return Convert.ToHexString(SHA256.HashData(File.ReadAllBytes(path))).ToLowerInvariant(); }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException) { return "unreadable"; }
    }

    /// <summary>Never throws.</summary>
    public static IgnoreRules Parse(string text)
    {
        JsonNode? root;
        try { root = JsonNode.Parse(text); }
        catch (JsonException e) { return FailClosed($"is not valid JSON: {e.Message}"); }
        if (root is not JsonObject obj || obj["rules"] is not JsonArray entries) return FailClosed("must be {\"rules\": [...]}");
        var rules = new List<IgnoreRule>();
        var warnings = new List<string>();
        for (var i = 0; i < entries.Count; i++)
        {
            var problem = ReadRule(entries[i], i, rules, warnings);
            if (problem is not null) warnings.Add($"stryker-net: {FileName}#{i}: {problem}; the rule is ignored");
        }
        return new IgnoreRules(rules, warnings, false);
    }

    private static string? ReadRule(JsonNode? entry, int index, List<IgnoreRule> rules, List<string> warnings)
    {
        if (entry is not JsonObject rule) return "a rule must be an object";
        var path = rule["path"];
        var call = rule["call"];
        if ((path is null) == (call is null)) return "a rule needs exactly one of path and call";
        if ((path ?? call) is not JsonValue value || !value.TryGetValue<string>(out var target)) return "path and call must be strings";
        var patterns = new List<string>();
        if (rule["mutators"] is { } mutators)
        {
            if (mutators is not JsonArray list || list.Any(n => n is not JsonValue v || !v.TryGetValue<string>(out _)))
                return "mutators must be a list of strings";
            patterns.AddRange(list.Select(n => (string)n!));
        }
        if (call is not null && (target.Trim().Length == 0 || target.Trim().StartsWith('.') || target.Trim().EndsWith('.')))
            return "a call rule needs a method name, as <method> or <target>.<method>";
        if (rule["reason"] is not JsonValue r || !r.TryGetValue<string>(out var reason) || string.IsNullOrWhiteSpace(reason))
            return "a rule needs a non-empty reason";
        var given = patterns.Any(p => !string.IsNullOrWhiteSpace(p));
        var types = MutatorSelection.Resolve(patterns, $"{FileName}#{index} mutators", warnings.Add);
        var ordered = MutatorSelection.KnownTypes.Where(types.Contains).ToList();
        rules.Add(new IgnoreRule(index, path is null ? null : target, call is null ? null : target.Trim(), ordered, given, reason.Trim()));
        return null;
    }

    private static IgnoreRules FailClosed(string why) =>
        new([], [$"stryker-net: {FileName} {why}; no ignore rule was applied"], true);
}
