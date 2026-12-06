using System.Text.Json.Nodes;

namespace StrykerNetAdapter;

/// <summary>The `run` command's inputs, as the controller expands them.</summary>
public sealed record RunOptions(
    string Workspace,
    IReadOnlyList<string> Targets,
    IReadOnlyList<string> Tests,
    string? Jobs,
    string? TargetFramework,
    string EventsFile,
    string ReportPath,
    string? BaselineDir = null,
    string? Mutators = null,
    string? BaselineRuns = null,
    bool Rerun = false,
    bool Live = false);

/// <summary>
/// Runs Stryker.NET on one source project and turns its final report into the protocol's events and
/// report. Without `--live`, events are synthesised once the report is read: `planReady`, one `mutantTested` per
/// mutant, then `runFinished`; `mutantStarted` is never sent. With `--live`, a loopback endpoint receives Stryker.NET's
/// real-time reporter and the same events go out as the mutants are tested (see `LiveEvents`).
/// Any failure still ends with a `runFinished` carrying the error and a report with no mutants.
/// </summary>
public static class Run
{
    public const string FilteredNoCoverageReason = "not covered by the selected tests";
    public const string AuditEnvName = "MUTATION_AUDIT";
    /// <summary>`1` on an audit run over hand-narrowed tests: a survivor then proves nothing (ADR 0027).</summary>
    public const string TestsNarrowedEnvName = "MUTATION_TESTS_NARROWED";
    public const string BaselineRunsEnvName = "MUTATION_BASELINE_RUNS";
    public const string RerunEnvName = "MUTATION_RERUN";
    private const string ReportRelative = "reports/mutation-report.json";

    public static int Execute(RunOptions options, IProcessRunner runner, TextWriter log)
    {
        var root = Path.GetFullPath(options.Workspace);
        var events = new EventWriter(options.EventsFile);
        var targets = options.Targets.Select(t => t.Replace('\\', '/').Trim('/')).ToList();
        // An earlier run's report or events must not read as this run's result while Stryker runs, or after a kill.
        foreach (var stale in new[] { options.ReportPath, options.EventsFile })
            if (File.Exists(stale)) File.Delete(stale);
        var warnings = new List<string>();
        var cleanupWarnings = new List<string>();
        LiveSource? live = null;
        try
        {
            if (targets.Count == 0) throw new AdapterException("run needs a --target");
            var model = SolutionModel.Load(root);
            var resolved = targets.Select(t => Resolution.Resolve(model, t, options.TargetFramework, options.Tests)).ToList();
            if (resolved.Select(r => r.Source.Path).Distinct().Count() > 1)
                throw new AdapterException($"the targets span several projects ({string.Join(", ", resolved.Select(r => r.Source.Path).Distinct())}); run one project at a time");
            var target = resolved[0];
            if (target.SkippedMtp.Count > 0)
                warnings.Add($"not run: Stryker.NET does not run Microsoft.Testing.Platform test projects {string.Join(", ", target.SkippedMtp.Select(p => p.Path))}");

            var audit = Environment.GetEnvironmentVariable(AuditEnvName) == "1";
            var narrowed = audit && Environment.GetEnvironmentVariable(TestsNarrowedEnvName) == "1";
            var ignore = IgnoreRules.Read(root);
            warnings.AddRange(ignore.Warnings);

            var output = OutputDirectory(options.ReportPath);
            if (Directory.Exists(output)) Directory.Delete(output, recursive: true);
            var args = new List<string> { "stryker", "--output", output, "-r", "json" };
            live = options.Live ? StartLive(root, targets, target, ignore, audit, narrowed, events) : null;
            if (live is not null) args.AddRange(["-r", "RealTimeDashboard", "--dashboard-api-key", LiveApiKey]);
            args.AddRange(Resolution.Arguments(target, root, output, MutatorSelection.IgnoreList(options.Mutators, warnings.Add), warnings.Add, audit ? null : ignore, live?.Endpoint.Url));
            foreach (var t in targets) args.AddRange(["-m", MutateGlob(target.Source, t)]);
            // Stryker.NET otherwise ignores the tests that fail its initial run and mutates against a red suite.
            args.Add("--break-on-initial-test-failure");
            if (options.Jobs is { Length: > 0 } jobs) args.AddRange(["--concurrency", jobs]);
            var baselineDir = options.BaselineDir is { Length: > 0 } dir ? Path.GetFullPath(dir) : null;
            var withBaseline = false;
            // An audit run tests what the rules would hide, and a run with a malformed ignore file is partial: neither may feed the kept baseline.
            if (baselineDir is not null && !audit && !ignore.Malformed)
            {
                if (Baseline.FullRunReason(root, runner) is { } reason)
                    warnings.Add($"stryker-net: full run, no baseline used: {reason}");
                else
                {
                    withBaseline = true;
                    args.Add("--with-baseline");
                    if (Baseline.Present(baselineDir))
                    {
                        Baseline.Seed(baselineDir, output);
                        warnings.Add(Baseline.ReuseWarning);
                    }
                }
            }

            // Stryker.NET's own initial run is the first baseline; N > 1 adds `dotnet test` runs before it. A single-mutant re-run reuses nothing, so it runs none.
            var runCount = UnmutatedRuns.Count(options.BaselineRuns, warnings.Add);
            if (runCount > 1 && !options.Rerun)
            {
                var user = ConfigMerge.ReadUser(Resolution.WorkingDirectory(target, root));
                var verdict = UnmutatedRuns.Execute(target, root, Path.Combine(Path.GetDirectoryName(Path.GetFullPath(options.ReportPath))!, "unmutated"),
                    ConfigMerge.Combined(target.TestCaseFilter, (string?)user?["test-case-filter"]), (string?)user?["configuration"], runCount, runner, log, live: live is not null);
                warnings.AddRange(verdict.Warnings);
                if (!verdict.Green) return FinishPartial(verdict.AllCrashed
                    ? $"every one of the {runCount} Unmutated test runs crashed, so the tests were not run"
                    : $"the Unmutated test runs are red: {string.Join(", ", verdict.Failures)} failed in every run", targets, options, events, log, warnings);
                if (verdict.Flaky.Count > 0)
                {
                    events.Flaky(verdict.Flaky);
                    // A flaky test may fail Stryker's own initial run; ADR 0027: a flaky test never makes the run partial.
                    args.Remove("--break-on-initial-test-failure");
                    warnings.Add("stryker-net: flaky tests were found, so --break-on-initial-test-failure is off for this run; Stryker.NET ignores a test that fails its initial run");
                }
            }

            var result = runner.Run("dotnet", args, Resolution.WorkingDirectory(target, root), live is null ? Cleanup.StrykerEnvironment : Cleanup.LiveEnvironment);
            log.Write(result.Stdout);
            log.Write(result.Stderr);
            live?.Endpoint.Complete();
            if (live is not null) warnings.AddRange(live.Events.Warnings);
            // Logged here, before any run error, and joined to the run's warnings only once.
            if (Cleanup.Rebuild(root, runner) is { } cleanupWarning)
            {
                cleanupWarnings.Add(cleanupWarning);
                log.WriteLine($"stryker-net adapter: warning: {cleanupWarning}");
            }
            if (StrykerVersion.RequireSupportedBanner(result.Stdout) is { } bannerWarning) warnings.Add(bannerWarning);
            if (Resolution.RequirePickedFramework(result.Stdout, target.TargetFramework) is { } pickWarning) warnings.Add(pickWarning);

            var reportFile = Path.Combine(output, ReportRelative);
            if (result.ExitCode != 0)
            {
                var reason = Failure.Reason(result.Stdout + "\n" + result.Stderr, result.ExitCode);
                // A red suite is the run's result, not a tool failure: no mutant was tested.
                if (Failure.IsBaselineFailure(result.Stdout + "\n" + result.Stderr))
                {
                    if (live is not null) warnings.Add(LiveInitialRunWarning);
                    return FinishPartial(reason, targets, options, events, log, [.. warnings, .. cleanupWarnings]);
                }
                throw new AdapterException(reason);
            }
            var stryker = File.Exists(reportFile) ? JsonNode.Parse(File.ReadAllText(reportFile))!.AsObject()
                : Failure.NoMutants(result.Stdout) ? new JsonObject { ["schemaVersion"] = "2", ["files"] = new JsonObject() }
                : throw new AdapterException($"Stryker.NET wrote no report to {reportFile} (exit code {result.ExitCode})");
            if (withBaseline && baselineDir is not null) Baseline.Keep(output, baselineDir);
            RuleAttribution.Apply(stryker, root, targets, Resolution.Folder(target.Source), ignore,
                ConfigMerge.ReadUser(Resolution.WorkingDirectory(target, root)), warnings.Add, audit, narrowed);
            var commentIgnored = CommentIgnores.Apply(stryker, root, targets, warnings.Add);
            // Stryker.NET honours its own comments in an audit run too; they cannot be tested, so say so.
            int? unaudited = audit && commentIgnored > 0 ? commentIgnored : null;
            if (unaudited is { } n) warnings.Add($"stryker-net: {n} Stryker comment ignores were not audited");
            var planned = Mapping.Map(stryker, root, targets, filtered: target.TestCaseFilter is not null, warn: warnings.Add,
                droppedTestFolders: target.SkippedMtp.Select(p => p.Path[..Math.Max(0, p.Path.LastIndexOf('/'))]).ToList());
            if (live is { Events.Calls: 0 })
                warnings.Add("stryker-net: Live events: the real-time reporter sent nothing; events come from the final report");
            else if (live is { Events.PlanSent: false })
                warnings.Add("stryker-net: Live events: the real-time reporter's calls were unusable; events come from the final report");
            if (live is not null) log.WriteLine($"stryker-net adapter: live events: {live.Events.LiveEmitted} mutantTested sent live");
            foreach (var w in warnings) log.WriteLine($"stryker-net adapter: warning: {w}");

            // The final report never holds a Pending mutant (protocol schema); the plan still lists it.
            var report = Mapping.WithoutPending(planned, out var pending);
            WriteReport(options.ReportPath, report);
            if (live is { Events.PlanSent: true })
            {
                var diverged = Mapping.Mutants(report).Count(m => (string?)m.Mutant["status"] != "Pending" && live.Events.Differs(m.File, m.Mutant));
                if (diverged > 0)
                    warnings.Add($"stryker-net: Live events: {diverged} mutant(s) differ between the live events and the final report; the final report is authoritative");
                events.Results(report, live.Events.Emitted);
            }
            else
            {
                events.Plan(planned);
                events.Results(report);
            }
            events.Finished(options.ReportPath, error: null, [.. warnings, .. cleanupWarnings],
                partialReason: PartialReason(pending, ignore.Malformed), unaudited: unaudited);
            return 0;
        }
        // Any failure, a malformed report or a locked output folder included, still ends in runFinished.
        catch (Exception e)
        {
            log.WriteLine($"stryker-net adapter: {e.Message}");
            // Results already sent live stay in a Partial report, so the controller does not lose them; otherwise an empty one.
            live?.Endpoint.Complete();
            var kept = live?.Events.Snapshot();
            WriteReport(options.ReportPath, kept ?? FailedReport(targets, e.Message));
            events.Finished(options.ReportPath, error: e.Message, [.. warnings, .. cleanupWarnings],
                partialReason: kept is null ? null : $"the run failed after live results were received: {e.Message}");
            return 1;
        }
        finally { live?.Dispose(); }
    }

    public const string LiveApiKey = "mutation-loopback";
    public const string LiveInitialRunWarning = "stryker-net: Live events force an environment proxy on a closed loopback port, so tests that call hosts other than localhost fail; this may be why the initial test run failed";

    private sealed record LiveSource(LiveEndpoint Endpoint, LiveEvents Events) : IDisposable
    {
        public void Dispose() => Endpoint.Dispose();
    }

    private static LiveSource StartLive(string root, IReadOnlyList<string> targets, StrykerTarget target, IgnoreRules ignore, bool audit, bool narrowed, EventWriter events)
    {
        var user = ConfigMerge.ReadUser(Resolution.WorkingDirectory(target, root));
        var dropped = target.SkippedMtp.Select(p => p.Path[..Math.Max(0, p.Path.LastIndexOf('/'))]).ToList();
        var liveEvents = new LiveEvents(root, targets, Resolution.Folder(target.Source), ignore, user, audit, target.TestCaseFilter is not null, dropped, events, narrowed);
        return new LiveSource(new LiveEndpoint(liveEvents.Consume), liveEvents);
    }

    /// <summary>Ends the run as a Partial run with no mutant tested: an empty report naming the targets, and `runFinished.partial`.</summary>
    private static int FinishPartial(string reason, IReadOnlyList<string> targets, RunOptions options, EventWriter events, TextWriter log, IReadOnlyList<string> warnings)
    {
        foreach (var w in warnings) log.WriteLine($"stryker-net adapter: warning: {w}");
        log.WriteLine($"stryker-net adapter: {reason}");
        WriteReport(options.ReportPath, FailedReport(targets, reason));
        events.Finished(options.ReportPath, error: null, warnings, partialReason: reason);
        return 0;
    }

    private static string? PartialReason(int pending, bool ignoreFileMalformed)
    {
        var reasons = new List<string>();
        if (pending > 0) reasons.Add($"{pending} mutant(s) left Pending by Stryker.NET: the run ended before they were tested");
        if (ignoreFileMalformed) reasons.Add($"{IgnoreRules.FileName} is malformed: no ignore rule was applied");
        return reasons.Count == 0 ? null : string.Join("; ", reasons);
    }

    /// <summary>The per-run Stryker output, beside the controller's report, so a stale `StrykerOutput/` is never read.</summary>
    public static string OutputDirectory(string reportPath) =>
        Path.Combine(Path.GetDirectoryName(Path.GetFullPath(reportPath))!, "stryker");

    /// <summary>A `--mutate` glob from the target's path inside its project, never a `..` form; Stryker.NET resolves it against the project folder, so a same-named file elsewhere is not mutated.</summary>
    internal static string MutateGlob(ProjectInfo source, string target)
    {
        var folder = source.Path.Contains('/') ? source.Path[..source.Path.LastIndexOf('/')] : "";
        // A folder target that is the project's own folder, or above it, covers the whole project.
        if (folder.Length > 0 && (target == folder || folder.StartsWith(target + "/", StringComparison.Ordinal))) return "**/*.cs";
        var inProject = folder.Length == 0 || !target.StartsWith(folder + "/", StringComparison.Ordinal) ? target : target[(folder.Length + 1)..];
        // A folder inside the project (no file extension) is a glob over its sources; a bare folder name matches nothing.
        return Path.GetExtension(inProject).Length == 0 && inProject.IndexOfAny(['*', '?']) < 0 ? inProject.TrimEnd('/') + "/**/*.cs" : inProject;
    }

    private static JsonObject FailedReport(IEnumerable<string> targets, string reason) => new()
    {
        ["schemaVersion"] = "2",
        ["thresholds"] = new JsonObject { ["high"] = 80, ["low"] = 60 },
        ["files"] = new JsonObject(),
        ["failedFiles"] = new JsonObject(targets.Select(t => KeyValuePair.Create(t, (JsonNode?)reason))),
    };

    private static void WriteReport(string path, JsonObject report)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(path))!);
        File.WriteAllText(path, report.ToJsonString(), new System.Text.UTF8Encoding(false));
    }

    /// <summary>Appends one JSON event per line to the controller's events file (`events: file`).</summary>
    internal sealed class EventWriter(string path)
    {
        private readonly object _gate = new();

        private void Append(JsonObject e)
        {
            lock (_gate) AppendLocked(e);
        }

        private void AppendLocked(JsonObject e)
        {
            Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(path))!);
            File.AppendAllText(path, e.ToJsonString() + "\n", new System.Text.UTF8Encoding(false));
        }

        public void Plan(JsonObject report)
        {
            var mutants = new JsonArray();
            foreach (var (file, mutant) in Mapping.Mutants(report))
            {
                var pending = mutant.DeepClone().AsObject();
                pending["status"] = "Pending";
                pending.Remove("statusReason");
                mutants.Add(new JsonObject { ["file"] = file, ["mutant"] = pending });
            }
            Append(new JsonObject { ["type"] = "planReady", ["mutants"] = mutants });
        }

        public void Flaky(IEnumerable<string> names) =>
            Append(new JsonObject { ["type"] = "flakyTests", ["names"] = new JsonArray(names.Order(StringComparer.Ordinal).Distinct().Select(n => (JsonNode)n!).ToArray()) });

        public void Tested(string file, JsonObject mutant) =>
            Append(new JsonObject { ["type"] = "mutantTested", ["file"] = file, ["mutant"] = mutant.DeepClone() });

        /// <summary>One `mutantTested` per final mutant, except those `alreadySent` says went out live unchanged.</summary>
        public void Results(JsonObject report, Func<string, JsonObject, bool>? alreadySent = null)
        {
            foreach (var (file, mutant) in Mapping.Mutants(report).Where(m => (string?)m.Mutant["status"] != "Pending"))
                if (alreadySent?.Invoke(file, mutant) != true) Tested(file, mutant);
        }

        public void Finished(string report, string? error, IReadOnlyList<string>? warnings = null, string? partialReason = null, int? unaudited = null)
        {
            var e = new JsonObject { ["type"] = "runFinished", ["report"] = Path.GetFullPath(report) };
            if (error is not null) e["error"] = error;
            if (warnings is { Count: > 0 }) e["warnings"] = new JsonArray(warnings.Select(w => (JsonNode)w!).ToArray());
            if (unaudited is { } count) e["unaudited"] = count;
            if (partialReason is not null)
            {
                e["partial"] = true;
                e["partialReason"] = partialReason;
            }
            Append(e);
        }
    }
}

/// <summary>Stryker.NET report → protocol report: rebased keys, target files only, mapped statuses.</summary>
public static class Mapping
{
    private static readonly StringComparison PathComparison =
        OperatingSystem.IsWindows() ? StringComparison.OrdinalIgnoreCase : StringComparison.Ordinal;

    /// <summary>
    /// The statusReason Stryker.NET gives a mutant of an `ignore-mutations` type. Such a mutant is never tested, so
    /// it is dropped rather than reported as Ignored.
    /// </summary>
    public const string MutationTypeFilterReason = "Removed by mutation type filter";

    /// <param name="droppedTestFolders">Workspace-relative folders whose `testFiles` entries are dropped (skipped MTP projects).</param>
    public static JsonObject Map(JsonObject stryker, string root, IReadOnlyList<string> targets, bool filtered, Action<string> warn,
        IReadOnlyList<string>? droppedTestFolders = null)
    {
        var files = new JsonObject();
        var ids = new HashSet<string>(StringComparer.Ordinal);
        foreach (var (key, value) in stryker["files"]?.AsObject() ?? [])
        {
            var relative = Rebase(root, key);
            if (relative is null)
            {
                warn($"dropped report file outside the workspace: {key}");
                continue;
            }
            if (!InTargets(targets, relative)) continue;
            var target = targets.FirstOrDefault(t => string.Equals(t, relative, PathComparison)) ?? relative;
            var file = value!.DeepClone().AsObject();
            if (file["mutants"] is JsonArray all)
                foreach (var removed in all.Where(m => (string?)m!["statusReason"] == MutationTypeFilterReason).ToList())
                    all.Remove(removed);
            foreach (var mutant in file["mutants"]?.AsArray() ?? [])
            {
                var m = mutant!.AsObject();
                var id = (string?)m["id"] is { Length: > 0 } given ? given : throw new AdapterException($"Stryker.NET reported a mutant without an id in {target}");
                if (!ids.Add(id)) throw new AdapterException($"Stryker.NET reported duplicate mutant id {id}");
                MapStatus(m, filtered);
                if (MutatorTypes.Of((string?)m["mutatorName"]) is { } markerFilter) m["ignoreMarkerFilter"] = markerFilter;
            }
            files[target] = file;
        }
        var report = new JsonObject
        {
            ["schemaVersion"] = stryker["schemaVersion"]?.DeepClone() ?? "2",
            ["thresholds"] = stryker["thresholds"]?.DeepClone() ?? new JsonObject { ["high"] = 80, ["low"] = 60 },
            ["files"] = files,
        };
        if (stryker["testFiles"] is JsonObject tests)
        {
            var rebased = new JsonObject();
            foreach (var (key, value) in tests)
                if (Rebase(root, key) is { } relative
                    && !(droppedTestFolders ?? []).Any(d => relative.StartsWith(d + "/", PathComparison)))
                    rebased[relative] = value!.DeepClone();
            report["testFiles"] = rebased;
        }
        return report;
    }

    /// <summary>Whether the workspace-relative file is a target or lies under a folder target.</summary>
    public static bool InTargets(IReadOnlyList<string> targets, string relative) =>
        targets.Any(t => string.Equals(t, relative, PathComparison) || relative.StartsWith(t + "/", PathComparison));

    /// <summary>A copy of a mapped report without its Pending mutants, which Stryker.NET leaves when a run ends early; <paramref name="removed"/> counts them.</summary>
    public static JsonObject WithoutPending(JsonObject report, out int removed)
    {
        var copy = report.DeepClone().AsObject();
        removed = 0;
        foreach (var (_, file) in copy["files"]!.AsObject())
            if (file!["mutants"] is JsonArray all)
                foreach (var pending in all.Where(m => (string?)m!["status"] == "Pending").ToList())
                {
                    all.Remove(pending);
                    removed++;
                }
        return copy;
    }

    /// <summary>Each mutant of a mapped report with its file key, in report order.</summary>
    public static IEnumerable<(string File, JsonObject Mutant)> Mutants(JsonObject report) =>
        report["files"]!.AsObject().SelectMany(f => (f.Value!["mutants"]?.AsArray() ?? []).Select(m => (f.Key, m!.AsObject())));

    /// <summary>A workspace-relative `/` path for a report key, `..` resolved first; null when outside the workspace.</summary>
    public static string? Rebase(string root, string key)
    {
        var full = Path.GetFullPath(Path.IsPathRooted(key) ? key : Path.Combine(root, key));
        var relative = Path.GetRelativePath(root, full);
        if (relative == ".." || relative.StartsWith(".." + Path.DirectorySeparatorChar) || Path.IsPathRooted(relative)) return null;
        return relative.Replace('\\', '/');
    }

    private static void MapStatus(JsonObject mutant, bool filtered)
    {
        switch ((string?)mutant["status"])
        {
            case "Pending":
                mutant["statusReason"] = "left Pending by Stryker.NET: the run ended before this mutant was tested";
                break;
            case "NoCoverage" when filtered:
                mutant["statusReason"] = Run.FilteredNoCoverageReason;
                break;
        }
    }
}
