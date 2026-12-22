using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace StrykerNetAdapter;

/// <summary>
/// What the adapter hands Stryker.NET for `mutation-ignore.json`, and how it reads the result back. A `path` rule
/// without a mutator filter becomes a `-m "!glob"` exclusion, a `call` rule without one becomes an `ignore-methods`
/// entry; Stryker.NET reports their mutants as Ignored, and <see cref="Apply"/> re-matches each against the rules with
/// the adapter's own matchers to name the source. A rule with a mutator filter is never given to Stryker.NET: its
/// mutants are tested and then relabelled Ignored with the tested status in the reason.
/// </summary>
public static class RuleAttribution
{
    public const string MutateFilterReason = "Removed by mutate filter";
    public const string MethodFilterReason = "Removed by method filter";
    public const string UserMutateSource = "stryker-config.json mutate";
    public const string UserMethodsSource = "stryker-config.json ignore-methods";

    private static readonly HashSet<string> TestedStatuses =
        ["Killed", "Survived", "NoCoverage", "Timeout", "CompileError", "RuntimeError"];

    /// <summary>`path` rules without a mutator filter, as globs relative to the source project; rules that can only match another project are left out.</summary>
    public static IReadOnlyList<string> ExcludeGlobs(IgnoreRules rules, string projectFolder) =>
        rules.Rules.Where(r => r.Path is not null && !r.HasMutatorFilter)
            .Select(r => Glob.RebaseTo(r.Path!, projectFolder)).OfType<string>().Distinct().ToList();

    /// <summary>`call` rules without a mutator filter, as `ignore-methods` entries.</summary>
    public static IReadOnlyList<string> IgnoreMethods(IgnoreRules rules) =>
        rules.Rules.Where(r => r.Call is not null && !r.HasMutatorFilter).Select(r => r.Call!).Distinct().ToList();

    /// <summary>
    /// Names the source of Stryker-ignored mutants, relabels mutator-filtered rules' mutants, and warns about stale and
    /// unattributable rules. Edits <paramref name="stryker"/> in place; mutants of files outside <paramref name="targets"/> are not touched.
    /// </summary>
    public static void Apply(JsonObject stryker, string root, IReadOnlyList<string> targets, string projectFolder,
        IgnoreRules rules, JsonObject? user, Action<string> warn, bool audit = false, bool narrowed = false)
    {
        var auditIgnored = 0;
        var comparison = OperatingSystem.IsWindows() ? StringComparison.OrdinalIgnoreCase : StringComparison.Ordinal;
        var userExcludes = ConfigMerge.ExcludePatterns(user).Select(p => Glob.Path(p[1..])).ToList();
        var userMethods = (user?["ignore-methods"] as JsonArray ?? []).Select(n => (string?)n).OfType<string>().ToList();
        var pathRegexes = rules.Rules.Where(r => r.Path is not null).ToDictionary(r => r.Index, r => Glob.Path(r.Path!));
        var matched = new HashSet<int>();
        var scoped = new HashSet<int>();
        var callSeen = new HashSet<int>();
        var relabelled = new Dictionary<int, int>();
        var notApplied = new Dictionary<int, int>();
        int unmatchedMutate = 0, overMatched = 0;

        // A target Stryker.NET produced no mutants for is absent from its report, yet a rule naming it is still in scope (and stale).
        foreach (var target in targets)
            foreach (var rule in rules.Rules.Where(r => r.Path is not null && pathRegexes[r.Index].IsMatch(target))) scoped.Add(rule.Index);

        foreach (var (key, value) in stryker["files"]?.AsObject() ?? [])
        {
            var relative = Mapping.Rebase(root, key);
            var target = relative is null || !Mapping.InTargets(targets, relative) ? null : targets.FirstOrDefault(t => string.Equals(t, relative, comparison)) ?? relative;
            if (target is null || value is not JsonObject file) continue;
            foreach (var rule in rules.Rules.Where(r => r.Path is not null && pathRegexes[r.Index].IsMatch(target))) scoped.Add(rule.Index);
            var projectRelative = Glob.RebaseTo(target, projectFolder) ?? target;
            var source = (string?)file["source"] ?? "";
            var masked = new Lazy<string>(() => CallMatcher.Mask(source));
            var calls = new Lazy<IReadOnlyList<CallSite>>(() => CallMatcher.Calls(masked.Value));
            foreach (var rule in rules.Rules.Where(r => r.Call is not null && calls.Value.Any(c => CallMatcher.Matches(r.Call!, c)))) callSeen.Add(rule.Index);

            foreach (var node in file["mutants"]?.AsArray() ?? [])
            {
                if (node is not JsonObject mutant) continue;
                var type = MutatorTypes.Of((string?)mutant["mutatorName"]);
                var offset = Offset(mutant, source);
                IEnumerable<CallSite> Containing() => offset is null ? [] : calls.Value.Where(c => c.Start <= offset && offset < c.End);
                var hits = rules.Rules.Where(r =>
                    (!r.HasMutatorFilter || (type is not null && r.Mutators.Contains(type)))
                    && (r.Path is not null ? pathRegexes[r.Index].IsMatch(target) : Containing().Any(c => CallMatcher.Matches(r.Call!, c)))).ToList();
                foreach (var hit in hits) matched.Add(hit.Index);

                var status = (string?)mutant["status"];
                var reason = (string?)mutant["statusReason"];
                if (reason == Mapping.MutationTypeFilterReason) continue;
                if (audit)
                {
                    // Nothing was withheld from Stryker.NET, so a matched mutant was tested: its status stays; the reason and verdict say if the ignore is still needed.
                    if (hits.Count == 0) continue;
                    if (AuditReason(hits[0].Source, status, narrowed) is { } label) mutant["statusReason"] = label;
                    if (AuditVerdict(status, narrowed) is { } verdict)
                    {
                        mutant["auditVerdict"] = verdict;
                        mutant["auditIgnore"] = hits[0].AuditId;
                    }
                    if (status == "Ignored") auditIgnored++;
                    continue;
                }
                if (status == "Ignored" && reason == MutateFilterReason)
                {
                    if (hits.FirstOrDefault(r => r.Path is not null && !r.HasMutatorFilter) is { } rule) mutant["statusReason"] = rule.StatusReason;
                    else if (userExcludes.Any(g => g.IsMatch(projectRelative))) mutant["statusReason"] = $"{reason} (ignored by {UserMutateSource})";
                    else unmatchedMutate++;
                }
                else if (status == "Ignored" && reason == MethodFilterReason)
                {
                    var calling = hits.Where(r => r.Call is not null && !r.HasMutatorFilter).ToList();
                    if (calling.Count > 0)
                        mutant["statusReason"] = calling.Count == 1 ? calling[0].StatusReason
                            : $"{calling[0].Reason} (ignored by {calling[0].Source}, approximate: also {string.Join(", ", calling.Skip(1).Select(r => r.Source))})";
                    // With no ignore-methods entry of ours handed to Stryker.NET, every method-filter removal is the user's own entry.
                    else if (IgnoreMethods(rules).Count == 0 || userMethods.Any(m => Containing().Any(c => CallMatcher.Matches(m, c))))
                        mutant["statusReason"] = $"{reason} (ignored by {UserMethodsSource})";
                    else overMatched++;
                }
                else if (status is not null && TestedStatuses.Contains(status))
                {
                    // A rule handed to Stryker.NET that matches a mutant Stryker.NET tested did nothing there (its matching is narrower than ours).
                    foreach (var unapplied in hits.Where(r => !r.HasMutatorFilter)) notApplied[unapplied.Index] = notApplied.GetValueOrDefault(unapplied.Index) + 1;
                    if (hits.FirstOrDefault(r => r.HasMutatorFilter) is not { } filtered) continue;
                    mutant["status"] = "Ignored";
                    mutant["statusReason"] = $"{filtered.Reason} (ignored by {filtered.Source}; tested: {status})";
                    relabelled[filtered.Index] = relabelled.GetValueOrDefault(filtered.Index) + 1;
                }
            }
        }

        foreach (var rule in rules.Rules.Where(r => relabelled.ContainsKey(r.Index)))
            warn($"stryker-net: {rule.Source} has a mutator filter, which Stryker.NET cannot apply: its {relabelled[rule.Index]} mutant(s) were tested, then relabelled Ignored");
        if (auditIgnored > 0)
            warn($"stryker-net: an audit run reported {auditIgnored} mutant(s) an ignore covers as Ignored; their audit verdict is inconclusive");
        if (unmatchedMutate > 0)
            warn($"stryker-net: {unmatchedMutate} mutant(s) removed by Stryker.NET's mutate filter match neither {IgnoreRules.FileName} nor {UserMutateSource}; they stay as Stryker.NET reported them");
        if (overMatched > 0)
            warn($"stryker-net: {overMatched} mutant(s) Stryker.NET ignored by method filter match no call rule here (an ignore-methods entry matched more broadly than the adapter's heuristic); they stay as reported");
        if (!audit)
            foreach (var rule in rules.Rules.Where(r => notApplied.ContainsKey(r.Index)))
                warn($"stryker-net: {rule.Source} matched {notApplied[rule.Index]} mutant(s) Stryker.NET did not ignore (its matching is narrower); they were tested");
        // A call rule is judged only where a target calls the method, as on Dart and PIT: a run on another file says nothing about it.
        foreach (var rule in rules.Rules.Where(r => !matched.Contains(r.Index) && (r.Call is not null ? callSeen.Contains(r.Index) : scoped.Contains(r.Index))))
            warn($"stryker-net: stale ignore rule {rule.Source}: no mutant in the target matches it");
    }

    /// <summary>The audit label of a tested mutant (as on Dart and PIT); null for CompileError, RuntimeError and anything not tested.</summary>
    public static string? AuditReason(string source, string? status, bool narrowed = false) => status switch
    {
        "Killed" => $"ignore {source} no longer needed",
        // Detected for the score, but too weak to delete an ignore on (ADR 0001).
        "Timeout" => $"ignore {source} (timed out, not proven)",
        "Survived" => narrowed ? $"ignore {source} not proven needed (narrowed tests)" : $"ignore {source} still needed",
        "NoCoverage" => $"ignore {source} not reached by the selected tests",
        _ => null,
    };

    /// <summary>The `auditVerdict` of a mutant an ignore covers in an audit run (ADR 0001); null for Pending or no status.</summary>
    public static string? AuditVerdict(string? status, bool narrowed = false) => status switch
    {
        "Killed" => "noLongerNeeded",
        "Survived" => narrowed ? "inconclusive" : "stillNeeded",
        "NoCoverage" => "uncovered",
        "Timeout" or "CompileError" or "RuntimeError" or "Ignored" => "inconclusive",
        _ => null,
    };

    private static int? Offset(JsonObject mutant, string source)
    {
        var start = mutant["location"]?["start"];
        return start?["line"] is { } line && start["column"] is { } column
            ? CallMatcher.Offset(source, (int)line, (int)column)
            : null;
    }
}
