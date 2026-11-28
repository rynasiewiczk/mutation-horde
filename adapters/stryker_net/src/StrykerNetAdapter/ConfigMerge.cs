using System.Text.Json;
using System.Text.Json.Nodes;

namespace StrykerNetAdapter;

/// <summary>
/// Merges the user's `stryker-config.json` into the generated `-f` file. `-f` replaces Stryker.NET's own config
/// lookup, so without a merge the user's settings would silently stop applying. The merge is an allowlist: a key
/// the adapter does not know is dropped with a warning, never passed on. Network settings fail closed: a user
/// `dashboard-url` or a non-disk baseline provider is an adapter error, nothing is launched.
/// </summary>
public static class ConfigMerge
{
    public const string Wrapper = "stryker-config";

    private static readonly string[] Scalars =
        ["additional-timeout", "mutation-level", "coverage-analysis", "disable-bail", "configuration"];

    private static readonly string[] Unioned = ["ignore-methods", "ignore-mutations"];

    /// <summary>The user's config object in <paramref name="workingDirectory"/>; null when absent.</summary>
    public static JsonObject? ReadUser(string workingDirectory)
    {
        foreach (var yaml in new[] { "stryker-config.yml", "stryker-config.yaml" })
            if (File.Exists(Path.Combine(workingDirectory, yaml)))
                throw new AdapterException($"{yaml} is not supported: the adapter reads only {Resolution.ConfigFileName}; convert it to JSON");
        var path = Path.Combine(workingDirectory, Resolution.ConfigFileName);
        return File.Exists(path) ? Parse(File.ReadAllText(path), Resolution.ConfigFileName) : null;
    }

    /// <summary>The settings object of a user config text, with or without the `stryker-config` wrapper.</summary>
    public static JsonObject Parse(string text, string fileName)
    {
        JsonNode? root;
        try { root = JsonNode.Parse(text, documentOptions: new JsonDocumentOptions { CommentHandling = JsonCommentHandling.Skip, AllowTrailingCommas = true }); }
        catch (JsonException e) { throw new AdapterException($"{fileName} is not valid JSON: {e.Message}"); }
        if (root is not JsonObject obj) throw new AdapterException($"{fileName} must hold a JSON object");
        var settings = obj[Wrapper] is JsonObject inner ? inner : obj;
        Validate(settings, fileName);
        return settings;
    }

    /// <summary>Rejects a value of the wrong type for a key the merge reads, naming the key, so no later cast throws.</summary>
    private static void Validate(JsonObject settings, string fileName)
    {
        foreach (var key in new[] { "test-case-filter" })
            if (settings[key] is { } v && !IsString(v)) throw new AdapterException($"{fileName}: '{key}' must be a string");
        foreach (var key in new[] { "mutate", "ignore-methods", "ignore-mutations" })
            if (settings[key] is { } v && (v is not JsonArray list || list.Any(n => !IsString(n))))
                throw new AdapterException($"{fileName}: '{key}' must be a list of strings");
        if (settings["baseline"] is JsonObject baseline && baseline["provider"] is { } provider && !IsString(provider))
            throw new AdapterException($"{fileName}: 'baseline.provider' must be a string");
    }

    private static bool IsString(JsonNode? node) => node is JsonValue v && v.TryGetValue<string>(out _);

    /// <summary>Folds <paramref name="user"/> into <paramref name="settings"/> (the adapter's own keys), then forces the safe keys.</summary>
    public static void Apply(JsonObject settings, JsonObject? user, Action<string> warn)
    {
        foreach (var (key, value) in user ?? [])
        {
            if (key == "dashboard-url")
                throw new AdapterException($"{Resolution.ConfigFileName} sets dashboard-url, which could send results off this machine; remove it");
            if (Scalars.Contains(key)) settings[key] = value?.DeepClone();
            else if (Unioned.Contains(key)) settings[key] = Union(settings[key], value);
            else if (key == "test-case-filter") CombineFilter(settings, (string?)value);
            else if (key == "mutate") WarnPositiveMutate(value, warn);
            else if (key == "baseline" && value is JsonObject given) RefuseBaselineMode(given, warn);
            else DropWithWarning(key, value, warn);
        }
        // No baseline section is ever written: Stryker.NET 5.0.0 switches baseline mode on for any section (even a bare provider), and
        // that mode marks unchanged files Ignored (stryker-net#1803), which hides untested code. The adapter's own baseline mode passes --with-baseline.
        // The break threshold turns a low score into a non-zero exit, which the controller reads as an adapter error.
        settings["thresholds"] = new JsonObject { ["break"] = 0 };
    }

    /// <summary>
    /// A stable text of what the merge takes from the user file in <paramref name="workingDirectory"/> (merged keys and
    /// `mutate` exclusions, not dropped keys), for `describe`'s fingerprint. An unusable file reads as its error.
    /// </summary>
    public static string Subset(string workingDirectory)
    {
        try
        {
            var user = ReadUser(workingDirectory);
            var settings = new JsonObject();
            Apply(settings, user, _ => { });
            return Canonical(settings) + "|" + string.Join("\n", ExcludePatterns(user));
        }
        catch (AdapterException e) { return "invalid: " + e.Message; }
    }

    private static string Canonical(JsonNode? node) => node switch
    {
        JsonObject o => "{" + string.Join(",", o.OrderBy(p => p.Key, StringComparer.Ordinal).Select(p => $"\"{p.Key}\":{Canonical(p.Value)}")) + "}",
        JsonArray a => "[" + string.Join(",", a.Select(Canonical)) + "]",
        null => "null",
        _ => node.ToJsonString(),
    };

    /// <summary>The user's negated `mutate` patterns (`!glob`). They go on the command line: a `-m` there replaces the config's `mutate`.</summary>
    public static IReadOnlyList<string> ExcludePatterns(JsonObject? user) =>
        (user?["mutate"] as JsonArray ?? []).Select(n => (string?)n?.GetValue<string>()).OfType<string>()
            .Where(p => p.StartsWith('!')).ToList();

    private static void WarnPositiveMutate(JsonNode? mutate, Action<string> warn)
    {
        if ((mutate as JsonArray ?? []).Any(n => !((string?)n ?? "").StartsWith('!')))
            warn($"dropped '{Resolution.ConfigFileName}' key 'mutate' (positive patterns): the run's target decides what is mutated; only '!' patterns apply");
    }

    private static void CombineFilter(JsonObject settings, string? user)
    {
        if (Combined((string?)settings["test-case-filter"], user) is { } combined) settings["test-case-filter"] = combined;
    }

    /// <summary>The filter Stryker.NET gets: the run's own filter ANDed with the user's `test-case-filter`; null when neither is set.</summary>
    public static string? Combined(string? ours, string? theirs)
    {
        if (string.IsNullOrWhiteSpace(theirs)) return string.IsNullOrEmpty(ours) ? null : ours;
        return string.IsNullOrEmpty(ours) ? theirs : $"({theirs})&({ours})";
    }

    /// <summary>The user's baseline section is never taken: a non-disk provider is an adapter error, every key is dropped with a warning.</summary>
    private static void RefuseBaselineMode(JsonObject given, Action<string> warn)
    {
        if (given["provider"] is { } provider && !string.Equals((string?)provider, "disk", StringComparison.OrdinalIgnoreCase))
            throw new AdapterException($"{Resolution.ConfigFileName} sets baseline.provider {(string?)provider}; only disk is allowed");
        foreach (var (key, _) in given)
            warn($"dropped '{Resolution.ConfigFileName}' key 'baseline.{key}': baseline mode is never taken from the user's config");
        if (given.Count == 0) warn(Dropped("baseline"));
    }

    private static JsonArray Union(JsonNode? ours, JsonNode? theirs)
    {
        var merged = new List<string>();
        foreach (var node in (ours as JsonArray ?? []).Concat(theirs as JsonArray ?? []))
            if ((string?)node is { Length: > 0 } item && !merged.Contains(item, StringComparer.Ordinal)) merged.Add(item);
        return new JsonArray(merged.Select(i => (JsonNode)i!).ToArray());
    }

    private static void DropWithWarning(string key, JsonNode? value, Action<string> warn)
    {
        if (value is JsonObject nested && nested.Count > 0)
            foreach (var (inner, _) in nested) warn(Dropped($"{key}.{inner}"));
        else warn(Dropped(key));
    }

    private static string Dropped(string key) =>
        $"dropped '{Resolution.ConfigFileName}' key '{key}': the adapter does not merge it";
}
