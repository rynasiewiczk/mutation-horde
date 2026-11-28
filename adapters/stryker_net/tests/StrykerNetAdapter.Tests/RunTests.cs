using System.Text.Json.Nodes;
using Xunit;

namespace StrykerNetAdapter.Tests;

/// <summary>A `dotnet stryker` stand-in: records the call and writes a canned report into `--output`.</summary>
internal sealed class FakeStryker(Func<JsonObject?> report, string log = "[INF] Version: 5.0.0\n", int exitCode = 0, ProcessResult? build = null, Func<IReadOnlyList<string>, ProcessResult>? git = null, Action<string>? onStryker = null, Func<IReadOnlyList<string>, ProcessResult>? test = null) : IProcessRunner
{
    public List<(string File, IReadOnlyList<string> Args, string Cwd, IReadOnlyDictionary<string, string?>? Env)> Calls { get; } = [];

    public ProcessResult Run(string file, IReadOnlyList<string> args, string workingDirectory, IReadOnlyDictionary<string, string?>? environment = null)
    {
        Calls.Add((file, args, workingDirectory, environment));
        if (file == "git") return (git ?? CleanGit)(args);
        if (args.Count > 0 && args[0] == "test") return (test ?? (_ => new ProcessResult(0, "", "")))(args);
        if (args.Count == 0 || args[0] != "stryker") return build ?? new ProcessResult(0, "Build succeeded.", "");
        var output = args[args.ToList().IndexOf("--output") + 1];
        onStryker?.Invoke(output);
        if (report() is { } json)
        {
            Directory.CreateDirectory(Path.Combine(output, "reports"));
            File.WriteAllText(Path.Combine(output, "reports", "mutation-report.json"), json.ToJsonString());
        }
        return new ProcessResult(exitCode, log, "");
    }

    /// <summary>A clean work tree on branch main, not shallow.</summary>
    public static ProcessResult CleanGit(IReadOnlyList<string> args) => args[0] switch
    {
        "rev-parse" when args[1] == "--is-inside-work-tree" => new ProcessResult(0, "true\n", ""),
        "rev-parse" => new ProcessResult(0, "false\n", ""),
        "symbolic-ref" => new ProcessResult(0, "main\n", ""),
        _ => new ProcessResult(0, "", ""),
    };

    public (string File, IReadOnlyList<string> Args, string Cwd, IReadOnlyDictionary<string, string?>? Env) StrykerCall =>
        Calls.Single(c => c.Args.Count > 0 && c.Args[0] == "stryker");

    public IReadOnlyList<string> Args => StrykerCall.Args;

    public List<(string File, IReadOnlyList<string> Args, string Cwd, IReadOnlyDictionary<string, string?>? Env)> Builds =>
        Calls.Where(c => c.Args.Count > 0 && c.Args[0] == "build").ToList();
}

[Collection("process environment")]
public class RunTests
{
    internal static TempSolution Solution() => TempSolution.Fixture()
        .File("src/Core/Calculator.cs", "class Calculator {}")
        .File("src/Core/Other.cs", "class Other {}")
        .File("src/Core/Space Dir/Gęś.cs", "x")
        .File("tests/Core.Tests/CalculatorTests.cs", "namespace Core.Tests;\npublic class CalculatorTests {}");

    internal static JsonObject Mutant(string id, string status, string? reason = null)
    {
        var m = new JsonObject
        {
            ["id"] = id, ["mutatorName"] = "Arithmetic", ["status"] = status, ["replacement"] = "-",
            ["location"] = new JsonObject { ["start"] = new JsonObject { ["line"] = 1, ["column"] = 1 }, ["end"] = new JsonObject { ["line"] = 1, ["column"] = 2 } },
        };
        if (reason is not null) m["statusReason"] = reason;
        return m;
    }

    internal static JsonObject Report(params (string Key, JsonObject[] Mutants)[] files)
    {
        var map = new JsonObject();
        foreach (var (key, mutants) in files)
            map[key] = new JsonObject { ["language"] = "cs", ["source"] = "x", ["mutants"] = new JsonArray(mutants.Select(m => (JsonNode)m).ToArray()) };
        return new JsonObject { ["schemaVersion"] = "2", ["thresholds"] = new JsonObject { ["high"] = 80, ["low"] = 60 }, ["projectRoot"] = "C:\\x", ["files"] = map };
    }

    internal static string Abs(TempSolution s, string rel) => Path.GetFullPath(Path.Combine(s.Root, rel));

    internal sealed record Outcome(int Code, List<JsonNode> Events, JsonNode? Report, string Stderr, FakeStryker Stryker);

    internal static Outcome Execute(TempSolution s, FakeStryker stryker, string target = "src/Core/Calculator.cs", string tests = "", string jobs = "3", string? tfm = null, string? baselineDir = null, string? mutators = null, bool audit = false, string? baselineRuns = null, string? rerun = null)
    {
        var events = Path.Combine(s.Root, "run", "events.jsonl");
        var report = Path.Combine(s.Root, "run", "report.json");
        var args = new List<string> { "run", "--workspace", s.Root, "--target", target, "--tests", tests, "--jobs", jobs, "--events", events, "--report", report };
        if (tfm is not null) args.AddRange(["--target-framework", tfm]);
        if (baselineDir is not null) args.AddRange(["--baseline-dir", baselineDir]);
        var stdout = new StringWriter();
        var stderr = new StringWriter();
        var previous = Environment.GetEnvironmentVariable(MutatorSelection.EnvName);
        Environment.SetEnvironmentVariable(MutatorSelection.EnvName, mutators);
        Environment.SetEnvironmentVariable(Run.AuditEnvName, audit ? "1" : null);
        Environment.SetEnvironmentVariable(Run.BaselineRunsEnvName, baselineRuns);
        Environment.SetEnvironmentVariable(Run.RerunEnvName, rerun);
        int code;
        try { code = Program.Run([.. args], stryker, stdout, stderr); }
        finally
        {
            Environment.SetEnvironmentVariable(MutatorSelection.EnvName, previous);
            Environment.SetEnvironmentVariable(Run.AuditEnvName, null);
            Environment.SetEnvironmentVariable(Run.BaselineRunsEnvName, null);
            Environment.SetEnvironmentVariable(Run.RerunEnvName, null);
        }
        Assert.DoesNotContain("\"type\"", stdout.ToString());
        var lines = File.Exists(events) ? File.ReadAllLines(events).Where(l => l.Length > 0).Select(l => JsonNode.Parse(l)!).ToList() : [];
        return new Outcome(code, lines, File.Exists(report) ? JsonNode.Parse(File.ReadAllText(report)) : null, stderr.ToString(), stryker);
    }

    private static JsonArray Mutants(JsonNode report, string file) => report["files"]![file]!["mutants"]!.AsArray();

    private static string BaselineDir(TempSolution s) => Path.Combine(s.Root, "kept-baseline");

    private static void WriteBaselineFrom(string output) =>
        File.WriteAllText(Path.Combine(Directory.CreateDirectory(Path.Combine(output, "Baselines", "main")).FullName, "stryker-report.json"), "{}");

    [Fact]
    public void WithoutABaselineDirTheRunNeverTouchesGitOrPassesWithBaseline()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report()));
        Assert.DoesNotContain("--with-baseline", o.Stryker.Args);
        Assert.DoesNotContain(o.Stryker.Calls, c => c.File == "git");
    }

    [Fact]
    public void AbsentBaselineRunsInFullWithTheFlagAndKeepsTheBaselineStrykerWrote()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")])), onStryker: WriteBaselineFrom), baselineDir: BaselineDir(s));
        Assert.Equal(0, o.Code);
        Assert.Contains("--with-baseline", o.Stryker.Args);
        Assert.True(File.Exists(Path.Combine(BaselineDir(s), "main", "stryker-report.json")));
        Assert.DoesNotContain(o.Events, e => ((string?)e["warnings"]?.ToJsonString())?.Contains("not freshly verified") == true);
    }

    [Fact]
    public void PresentBaselineIsSeededIntoStrykerOutputAndTheRunSaysItsReuseIsNotVerified()
    {
        using var s = Solution();
        Directory.CreateDirectory(Path.Combine(BaselineDir(s), "main"));
        File.WriteAllText(Path.Combine(BaselineDir(s), "main", "stryker-report.json"), "{\"old\":true}");
        var seen = false;
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")])),
            onStryker: output => seen = File.Exists(Path.Combine(output, "Baselines", "main", "stryker-report.json"))), baselineDir: BaselineDir(s));
        Assert.True(seen);
        Assert.Contains("--with-baseline", o.Stryker.Args);
        var finished = o.Events.Single(e => (string?)e["type"] == "runFinished");
        Assert.Contains("not freshly verified", finished["warnings"]!.ToJsonString());
    }

    [Theory]
    [InlineData("notgit", "not a git work tree")]
    [InlineData("shallow", "shallow")]
    [InlineData("detached", "detached")]
    [InlineData("dirty", "uncommitted")]
    public void UnsafeGitStateRunsInFullWithoutTheFlagAndSaysWhy(string state, string reason)
    {
        using var s = Solution();
        Directory.CreateDirectory(Path.Combine(BaselineDir(s), "main"));
        File.WriteAllText(Path.Combine(BaselineDir(s), "main", "stryker-report.json"), "{}");
        ProcessResult Git(IReadOnlyList<string> a) => (state, a[0], a.Count > 1 ? a[1] : "") switch
        {
            ("notgit", "rev-parse", "--is-inside-work-tree") => new ProcessResult(128, "", "fatal"),
            ("shallow", "rev-parse", "--is-shallow-repository") => new ProcessResult(0, "true\n", ""),
            ("detached", "symbolic-ref", _) => new ProcessResult(1, "", ""),
            ("dirty", "status", _) => new ProcessResult(0, " M src/Core/Calculator.cs\n", ""),
            _ => FakeStryker.CleanGit(a),
        };
        var o = Execute(s, new FakeStryker(() => Report(), git: Git), baselineDir: BaselineDir(s));
        Assert.DoesNotContain("--with-baseline", o.Stryker.Args);
        var warnings = o.Events.Single(e => (string?)e["type"] == "runFinished")["warnings"]!.ToJsonString();
        Assert.Contains("no baseline used", warnings);
        Assert.Contains(reason, warnings);
    }

    [Fact]
    public void FailedRunLeavesTheKeptBaselineUntouched()
    {
        using var s = Solution();
        Directory.CreateDirectory(Path.Combine(BaselineDir(s), "main"));
        File.WriteAllText(Path.Combine(BaselineDir(s), "main", "stryker-report.json"), "{\"old\":true}");
        var o = Execute(s, new FakeStryker(() => null, exitCode: 1, onStryker: WriteBaselineFrom), baselineDir: BaselineDir(s));
        Assert.Equal(1, o.Code);
        Assert.Equal("{\"old\":true}", File.ReadAllText(Path.Combine(BaselineDir(s), "main", "stryker-report.json")));
    }

    [Theory]
    [InlineData("Killed", "Killed")]
    [InlineData("Survived", "Survived")]
    [InlineData("NoCoverage", "NoCoverage")]
    [InlineData("Timeout", "Timeout")]
    [InlineData("RuntimeError", "RuntimeError")]
    [InlineData("CompileError", "CompileError")]
    [InlineData("Ignored", "Ignored")]
    public void Every_status_maps(string stryker, string expected)
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", stryker)]))));
        Assert.Equal(0, o.Code);
        Assert.Equal(expected, (string?)Mutants(o.Report!, "src/Core/Calculator.cs")[0]!["status"]);
    }

    [Fact]
    public void A_leftover_pending_makes_the_run_partial_and_sends_no_result_for_it()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Pending"), Mutant("1", "Killed")]))));
        Assert.Equal(0, o.Code);
        var finished = o.Events.Single(e => (string?)e["type"] == "runFinished");
        Assert.True((bool?)finished["partial"]);
        Assert.Contains("Pending", (string?)finished["partialReason"]);
        Assert.Single(o.Events, e => (string?)e["type"] == "mutantTested");
    }

    [Fact]
    public void A_leftover_pending_is_planned_but_not_written_to_the_report_and_is_counted()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Pending"), Mutant("1", "Killed")]))));
        Assert.Equal(0, o.Code);
        Assert.Equal(["1"], Mutants(o.Report!, "src/Core/Calculator.cs").Select(m => (string?)m!["id"]));
        Assert.Equal(2, o.Events[0]["mutants"]!.AsArray().Count);
        Assert.StartsWith("1 mutant(s)", (string?)o.Events.Single(e => (string?)e["type"] == "runFinished")["partialReason"]);
    }

    [Fact]
    public void A_run_without_pending_is_not_partial()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")]))));
        Assert.Null(o.Events.Single(e => (string?)e["type"] == "runFinished")["partial"]);
    }

    [Fact]
    public void Mutants_removed_by_the_mutation_type_filter_are_neither_reported_nor_counted()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"),
            [Mutant("0", "Ignored", Mapping.MutationTypeFilterReason), Mutant("1", "Killed"), Mutant("2", "Ignored", "Removed by mutate filter")]))));
        Assert.Equal(["1", "2"], Mutants(o.Report!, "src/Core/Calculator.cs").Select(m => (string?)m!["id"]));
        Assert.DoesNotContain(o.Events, e => (string?)e["id"] == "0" || (string?)e["mutant"]?["id"] == "0");
    }

    [Fact]
    public void Ignored_keeps_its_reason()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Ignored", "Removed by a comment")]))));
        Assert.Equal("Removed by a comment", (string?)Mutants(o.Report!, "src/Core/Calculator.cs")[0]!["statusReason"]);
    }

    [Fact]
    public void CompileError_stays_out_of_the_score_as_CompileError()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "CompileError"), Mutant("1", "Killed")]))));
        Assert.Equal(["CompileError", "Killed"], Mutants(o.Report!, "src/Core/Calculator.cs").Select(m => (string?)m!["status"]));
    }

    [Fact]
    public void Mutants_outside_the_target_are_dropped_from_events_and_report()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report(
            (Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")]),
            (Abs(s, "src/Core/Other.cs"), [Mutant("1", "Ignored")]))));
        Assert.Equal(["src/Core/Calculator.cs"], o.Report!["files"]!.AsObject().Select(p => p.Key));
        Assert.DoesNotContain(o.Events, e => (string?)e["file"] == "src/Core/Other.cs");
    }

    [Fact]
    public void Jobs_map_to_concurrency_and_the_run_disables_node_reuse()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report()), jobs: "5");
        var args = o.Stryker.Args.ToList();
        Assert.Equal("5", args[args.IndexOf("--concurrency") + 1]);
        Assert.Equal("1", o.Stryker.StrykerCall.Env!["MSBUILDDISABLENODEREUSE"]);
        Assert.Equal("dotnet", o.Stryker.StrykerCall.File);
        Assert.Equal("stryker", args[0]);
    }

    [Fact]
    public void The_mutate_glob_is_the_project_relative_path_without_dot_dot()
    {
        using var s = Solution();
        var args = Execute(s, new FakeStryker(() => Report())).Stryker.Args.ToList();
        var glob = args[args.IndexOf("-m") + 1];
        Assert.DoesNotContain("..", glob);
        Assert.Equal("Calculator.cs", glob);
    }

    [Fact]
    public void The_report_is_read_from_the_per_run_output_dir_only()
    {
        using var s = Solution();
        var stale = Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")])).ToJsonString();
        s.File("StrykerOutput/2026-01-01.00-00-00/reports/mutation-report.json", stale);
        s.File("tests/Core.Tests/StrykerOutput/2026-01-01.00-00-00/reports/mutation-report.json", stale);
        var o = Execute(s, new FakeStryker(() => null));
        Assert.NotEqual(0, o.Code);
        Assert.Empty(o.Report!["files"]!.AsObject());
        var finished = o.Events.Last();
        Assert.Equal("runFinished", (string?)finished["type"]);
        Assert.Contains("report", (string?)finished["error"]);
        Assert.DoesNotContain(o.Events, e => (string?)e["type"] == "mutantTested");
    }

    [Fact]
    public void Absolute_drive_letter_keys_with_spaces_and_dot_dot_are_rebased()
    {
        using var s = Solution();
        var key = Path.Combine(s.Root, "src", "Core", "..", "Core", "Space Dir", "Gęś.cs");
        var o = Execute(s, new FakeStryker(() => Report((key, [Mutant("0", "Survived")]))), target: "src/Core/Space Dir/Gęś.cs");
        Assert.Equal(["src/Core/Space Dir/Gęś.cs"], o.Report!["files"]!.AsObject().Select(p => p.Key));
    }

    [Fact]
    public void A_key_outside_the_workspace_is_dropped_with_a_warning()
    {
        using var s = Solution();
        var outside = Path.GetFullPath(Path.Combine(s.Root, "..", "elsewhere", "Calculator.cs"));
        var o = Execute(s, new FakeStryker(() => Report((outside, [Mutant("0", "Killed")]), (Abs(s, "src/Core/Calculator.cs"), [Mutant("1", "Killed")]))));
        Assert.Equal(0, o.Code);
        Assert.Contains(outside, o.Stderr);
        Assert.Equal(["src/Core/Calculator.cs"], o.Report!["files"]!.AsObject().Select(p => p.Key));
    }

    [Fact]
    public void Keys_match_the_target_case_insensitively_on_windows()
    {
        if (!OperatingSystem.IsWindows()) return;
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "SRC/core/calculator.cs"), [Mutant("0", "Killed")]))));
        Assert.Equal(["src/Core/Calculator.cs"], o.Report!["files"]!.AsObject().Select(p => p.Key));
    }

    [Fact]
    public void Duplicate_mutant_ids_fail_the_run_with_an_error_event_and_a_failed_report()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed"), Mutant("0", "Survived")]))));
        Assert.NotEqual(0, o.Code);
        Assert.Contains("duplicate", (string?)o.Events.Last()["error"]);
        Assert.Empty(o.Report!["files"]!.AsObject());
        Assert.Equal("src/Core/Calculator.cs", o.Report!["failedFiles"]!.AsObject().Single().Key);
    }

    [Fact]
    public void Report_only_order_plan_then_results_then_finished_and_no_started()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed"), Mutant("1", "Survived")]))));
        Assert.Equal(["planReady", "mutantTested", "mutantTested", "runFinished"], o.Events.Select(e => (string?)e["type"]));
        Assert.All(o.Events[0]["mutants"]!.AsArray(), m => Assert.Equal("Pending", (string?)m!["mutant"]!["status"]));
        Assert.Equal(Path.GetFullPath(Path.Combine(s.Root, "run", "report.json")), Path.GetFullPath((string)o.Events[^1]["report"]!));
    }

    [Fact]
    public void A_filtered_run_keeps_NoCoverage_and_gives_it_a_reason()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "NoCoverage")]))), tests: "tests/Core.Tests/CalculatorTests.cs");
        var m = Mutants(o.Report!, "src/Core/Calculator.cs")[0]!;
        Assert.Equal("NoCoverage", (string?)m["status"]);
        Assert.Equal("not covered by the selected tests", (string?)m["statusReason"]);
        Assert.Contains("-f", o.Stryker.Args);
    }

    [Fact]
    public void A_mutator_selection_reaches_stryker_as_ignore_mutations_and_an_unknown_name_warns()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")]))),
            mutators: "{\"exclude\":[\"String\",\"Nonsense\"]}");
        Assert.Equal(0, o.Code);
        var config = JsonNode.Parse(File.ReadAllText(o.Stryker.Args[o.Stryker.Args.ToList().IndexOf("-f") + 1]))!;
        Assert.Equal(["String"], config["stryker-config"]!["ignore-mutations"]!.AsArray().Select(n => (string?)n));
        Assert.Contains("Nonsense", string.Join(" ", o.Events.Last()["warnings"]!.AsArray().Select(w => (string?)w)));
    }

    internal static string ConfigFile(Outcome o) =>
        File.ReadAllText(o.Stryker.Args[o.Stryker.Args.ToList().IndexOf("-f") + 1]);

    [Fact]
    public void A_user_stryker_config_is_merged_and_the_run_uses_f_even_without_a_filter()
    {
        using var s = Solution().File("tests/Core.Tests/stryker-config.json", "{\"stryker-config\":{\"configuration\":\"Release\",\"concurrency\":9,\"thresholds\":{\"break\":80}}}");
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Survived")]))));
        Assert.Equal(0, o.Code);
        var config = JsonNode.Parse(ConfigFile(o))!["stryker-config"]!;
        Assert.Equal("Release", (string?)config["configuration"]);
        Assert.Equal(0, (int)config["thresholds"]!["break"]!);
        Assert.Null(config["concurrency"]);
        var warnings = string.Join("\n", o.Events.Last()["warnings"]!.AsArray().Select(w => (string?)w));
        Assert.Contains("'concurrency'", warnings);
    }

    [Fact]
    public void A_user_dashboard_url_stops_the_run_before_stryker_starts()
    {
        using var s = Solution().File("tests/Core.Tests/stryker-config.json", "{\"stryker-config\":{\"dashboard-url\":\"https://example.test\"}}");
        var stryker = new FakeStryker(() => Report());
        var o = Execute(s, stryker);
        Assert.NotEqual(0, o.Code);
        Assert.Contains("dashboard-url", (string?)o.Events.Last()["error"]);
        Assert.DoesNotContain(stryker.Calls, c => c.Args.Count > 0 && c.Args[0] == "stryker");
    }

    [Fact]
    public void A_malformed_user_config_stops_the_run_naming_the_file()
    {
        using var s = Solution().File("tests/Core.Tests/stryker-config.json", "{ nope");
        var stryker = new FakeStryker(() => Report());
        var o = Execute(s, stryker);
        Assert.NotEqual(0, o.Code);
        Assert.Contains("stryker-config.json", (string?)o.Events.Last()["error"]);
        Assert.DoesNotContain(stryker.Calls, c => c.Args.Count > 0 && c.Args[0] == "stryker");
    }

    [Fact]
    public void The_dashboard_api_key_is_removed_from_strykers_environment()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")]))));
        Assert.True(o.Stryker.StrykerCall.Env!.ContainsKey("STRYKER_DASHBOARD_API_KEY"));
        Assert.Null(o.Stryker.StrykerCall.Env!["STRYKER_DASHBOARD_API_KEY"]);
    }

    [Fact]
    public void A_run_without_a_user_file_or_filter_still_passes_no_config()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")]))));
        Assert.DoesNotContain("-f", o.Stryker.Args);
    }

    [Fact]
    public void User_negated_mutate_patterns_go_on_the_command_line_not_into_the_config()
    {
        using var s = Solution().File("tests/Core.Tests/stryker-config.json", "{\"stryker-config\":{\"mutate\":[\"!**/Generated/**\"]}}");
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")]))));
        var args = o.Stryker.Args.ToList();
        Assert.Contains(args.Zip(args.Skip(1)), p => p is ("-m", "!**/Generated/**"));
        Assert.Contains(args.Zip(args.Skip(1)), p => p is ("-m", "Calculator.cs") || p.First == "-m" && p.Second.EndsWith("Calculator.cs"));
        Assert.Null(JsonNode.Parse(ConfigFile(o))!["stryker-config"]!["mutate"]);
    }

    private static string KeptBaselineFile(TempSolution s) => Path.Combine(BaselineDir(s), "main", "stryker-report.json");

    private static void SeedKeptBaseline(TempSolution s)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(KeptBaselineFile(s))!);
        File.WriteAllText(KeptBaselineFile(s), "{\"old\":true}");
    }

    [Fact]
    public void An_audit_run_neither_uses_nor_writes_the_baseline()
    {
        using var s = Solution();
        SeedKeptBaseline(s);
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")])), onStryker: WriteBaselineFrom), baselineDir: BaselineDir(s), audit: true);
        Assert.Equal(0, o.Code);
        Assert.DoesNotContain("--with-baseline", o.Stryker.Args);
        Assert.Equal("{\"old\":true}", File.ReadAllText(KeptBaselineFile(s)));
    }

    [Fact]
    public void A_run_with_a_malformed_ignore_file_is_partial_and_neither_uses_nor_writes_the_baseline()
    {
        using var s = Solution().File("mutation-ignore.json", "{ nope");
        SeedKeptBaseline(s);
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")])), onStryker: WriteBaselineFrom), baselineDir: BaselineDir(s));
        Assert.Equal(0, o.Code);
        Assert.DoesNotContain("--with-baseline", o.Stryker.Args);
        Assert.Equal("{\"old\":true}", File.ReadAllText(KeptBaselineFile(s)));
        var finished = o.Events.Last();
        Assert.True((bool?)finished["partial"]);
        var warnings = finished["warnings"]!.AsArray().Select(w => (string?)w).ToList();
        Assert.Single(warnings, w => w!.Contains("mutation-ignore.json"));
    }

    [Fact]
    public void Unfiltered_rules_become_a_negated_mutate_glob_and_ignore_methods_and_filtered_ones_do_not()
    {
        using var s = Solution().File("mutation-ignore.json",
            "{\"rules\":[{\"path\":\"src/Core/Gen/*.cs\",\"reason\":\"a\"},{\"call\":\"Audit.Log\",\"reason\":\"b\"},{\"path\":\"src/Core/X.cs\",\"mutators\":[\"String\"],\"reason\":\"c\"},{\"call\":\"Skip.Me\",\"mutators\":[\"String\"],\"reason\":\"d\"}]}");
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")]))));
        Assert.Equal(0, o.Code);
        var args = o.Stryker.Args.ToList();
        Assert.Contains(args.Zip(args.Skip(1)), p => p is ("-m", "!Gen/*.cs"));
        Assert.DoesNotContain(args, a => a.Contains("X.cs") && a.StartsWith('!'));
        var config = JsonNode.Parse(ConfigFile(o))!["stryker-config"]!;
        Assert.Equal(["Audit.Log"], config["ignore-methods"]!.AsArray().Select(n => (string?)n));
    }

    [Fact]
    public void A_path_rule_run_reports_the_rule_as_the_ignore_source()
    {
        using var s = Solution().File("mutation-ignore.json", "{\"rules\":[{\"path\":\"src/Core/Calculator.cs\",\"reason\":\"generated\"}]}");
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Ignored", RuleAttribution.MutateFilterReason)]))));
        Assert.Equal("generated (ignored by mutation-ignore.json#0)", (string?)Mutants(o.Report!, "src/Core/Calculator.cs")[0]!["statusReason"]);
    }

    private const string CommentSource = "class Calculator\n{\n    // Stryker disable once all : why\n    int F(int a) => a + 1;\n}\n";

    private static JsonObject ReportWithSource(string file, string source, params JsonObject[] mutants)
    {
        var r = Report((file, mutants));
        r["files"]![file]!["source"] = source;
        return r;
    }

    private static JsonObject CommentMutant(string id, string status, string? reason)
    {
        var m = Mutant(id, status, reason);
        m["location"] = new JsonObject { ["start"] = new JsonObject { ["line"] = 4, ["column"] = 22 }, ["end"] = new JsonObject { ["line"] = 4, ["column"] = 23 } };
        return m;
    }

    [Fact]
    public void An_audit_run_withholds_the_generated_filters_and_reports_comment_ignores_as_unaudited()
    {
        using var s = Solution().File("mutation-ignore.json",
            "{\"rules\":[{\"path\":\"src/Core/Gen/*.cs\",\"reason\":\"a\"},{\"call\":\"Audit.Log\",\"reason\":\"b\"}]}");
        var calc = Abs(s, "src/Core/Calculator.cs");
        var o = Execute(s, new FakeStryker(() => ReportWithSource(calc, CommentSource, CommentMutant("0", "Ignored", "why"))), audit: true);
        Assert.Equal(0, o.Code);
        Assert.DoesNotContain(o.Stryker.Args, a => a.StartsWith('!'));
        Assert.DoesNotContain("-f", o.Stryker.Args);
        var finished = o.Events.Last();
        Assert.Equal(1, (int?)finished["unaudited"]);
        Assert.Contains(finished["warnings"]!.AsArray(), w => (string?)w == "stryker-net: 1 Stryker comment ignores were not audited");
        Assert.Equal("Ignored", (string?)Mutants(o.Report!, "src/Core/Calculator.cs")[0]!["status"]);
    }

    [Fact]
    public void A_normal_run_never_reports_unaudited()
    {
        using var s = Solution();
        var calc = Abs(s, "src/Core/Calculator.cs");
        var o = Execute(s, new FakeStryker(() => ReportWithSource(calc, CommentSource, CommentMutant("0", "Ignored", "why"))));
        Assert.Null(o.Events.Last()["unaudited"]);
    }

    [Fact]
    public void A_banner_below_the_floor_fails_the_run()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")])), log: "Version: 4.4.0\n"));
        Assert.NotEqual(0, o.Code);
        Assert.Contains("4.4.0", (string?)o.Events.Last()["error"]);
    }

    [Fact]
    public void A_picked_framework_differing_from_the_request_fails_the_run()
    {
        using var s = Solution().File("src/Multi/Greeter.cs", "x");
        var o = Execute(s, new FakeStryker(() => Report(), log: "Version: 5.0.0\nPicking net10.0\n"), target: "src/Multi/Greeter.cs", tfm: "net8.0");
        Assert.NotEqual(0, o.Code);
        Assert.Contains("net10.0", (string?)o.Events.Last()["error"]);
    }

    [Fact]
    public void The_written_report_is_workspace_relative_without_project_root()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")]))));
        Assert.Null(o.Report!["projectRoot"]);
        Assert.Equal("2", (string?)o.Report["schemaVersion"]);
    }

    [Fact]
    public void Only_mtp_test_projects_reaching_the_target_fail_the_run_naming_them_without_running_stryker()
    {
        using var s = Solution()
            .Project("src/Lib/Lib.csproj").File("src/Lib/Thing.cs", "class Thing {}")
            .Project("tests/Lib.V3Tests/Lib.V3Tests.csproj", references: "../../src/Lib/Lib.csproj", packages: "xunit.v3")
            .Project("tests/Lib.TUnitTests/Lib.TUnitTests.csproj", references: "../../src/Lib/Lib.csproj", packages: "TUnit");
        var o = Execute(s, new FakeStryker(() => Report()), target: "src/Lib/Thing.cs");
        Assert.Equal(1, o.Code);
        Assert.Empty(o.Stryker.Calls);
        var error = (string)o.Events.Single()["error"]!;
        Assert.Contains("tests/Lib.V3Tests/Lib.V3Tests.csproj", error);
        Assert.Contains("tests/Lib.TUnitTests/Lib.TUnitTests.csproj", error);
        Assert.Empty(o.Report!["files"]!.AsObject());
        Assert.Equal("src/Lib/Thing.cs", o.Report["failedFiles"]!.AsObject().Single().Key);
    }

    [Fact]
    public void Mixed_vstest_and_mtp_leaves_mtp_out_of_tp_warns_in_run_finished_and_drops_their_test_files()
    {
        using var s = Solution();
        var report = Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")]));
        report["testFiles"] = new JsonObject
        {
            [Abs(s, "tests/Core.Tests/CalculatorTests.cs")] = new JsonObject { ["tests"] = new JsonArray() },
            [Abs(s, "tests/Core.V3Tests/CalculatorV3Tests.cs")] = new JsonObject { ["tests"] = new JsonArray() },
        };
        var o = Execute(s, new FakeStryker(() => report));
        Assert.Equal(0, o.Code);
        Assert.DoesNotContain(o.Stryker.Args, a => a.Contains("Core.V3Tests"));
        var warnings = o.Events.Last()["warnings"]!.AsArray().Select(w => (string)w!).ToList();
        Assert.Contains(warnings, w => w.Contains("tests/Core.V3Tests/Core.V3Tests.csproj"));
        Assert.Equal(["tests/Core.Tests/CalculatorTests.cs"], o.Report!["testFiles"]!.AsObject().Select(f => f.Key));
    }

    [Fact]
    public void Without_mtp_projects_run_finished_carries_no_warnings()
    {
        using var s = Solution().Project("src/Lib/Lib.csproj").File("src/Lib/Thing.cs", "class Thing {}")
            .Project("tests/Lib.Tests/Lib.Tests.csproj", references: "../../src/Lib/Lib.csproj", packages: "Microsoft.NET.Test.Sdk,xunit");
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Lib/Thing.cs"), [Mutant("0", "Killed")]))), target: "src/Lib/Thing.cs");
        Assert.Null(o.Events.Last()["warnings"]);
    }

    [Fact]
    public void Failing_baseline_tests_end_the_run_partial_with_the_reason()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => null,
            "[INF] Version: 5.0.0\n[ERR] Initial test run failed. Mutation score cannot be computed.\n", exitCode: 1));
        Assert.Equal(0, o.Code);
        var finished = o.Events.Single();
        Assert.Null(finished["error"]);
        Assert.True((bool)finished["partial"]!);
        var reason = (string)finished["partialReason"]!;
        Assert.StartsWith("baseline tests fail", reason);
        Assert.Contains("Initial test run failed", reason);
        Assert.Contains("baseline tests fail", (string)o.Report!["failedFiles"]!["src/Core/Calculator.cs"]!);
    }

    [Fact]
    public void A_build_failure_before_mutation_gives_a_failed_run_report()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => null,
            "[INF] Version: 5.0.0\nCalculator.cs(3,1): error CS1002: ; expected\n[ERR] Project build failed\n", exitCode: 1));
        Assert.Equal(1, o.Code);
        Assert.StartsWith("build failed before mutation", (string)o.Events.Single()["error"]!);
        Assert.Empty(o.Report!["files"]!.AsObject());
    }

    [Fact]
    public void No_mutants_finish_with_an_empty_report_not_an_error()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => null, "[INF] Version: 5.0.0\n[INF] It's a mutant-free world, nothing to test.\n"));
        Assert.Equal(0, o.Code);
        Assert.Equal(["planReady", "runFinished"], o.Events.Select(e => (string)e["type"]!));
        Assert.Null(o.Events.Last()["error"]);
        Assert.Empty(o.Report!["files"]!.AsObject());
        Assert.Null(o.Report["failedFiles"]);
    }

    [Fact]
    public void A_report_with_no_mutants_in_the_target_finishes_without_error()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), []))));
        Assert.Equal(0, o.Code);
        Assert.Null(o.Events.Last()["error"]);
    }

    [Fact]
    public void A_stryker_crash_with_no_report_gives_an_error_event_and_a_failed_report()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => null, "[INF] Version: 5.0.0\nUnhandled exception. System.NullReferenceException: boom\n", exitCode: -532462766));
        Assert.Equal(1, o.Code);
        Assert.Contains("boom", (string)o.Events.Single()["error"]!);
        Assert.NotNull(o.Report!["failedFiles"]);
    }

    [Fact]
    public void A_non_zero_exit_fails_the_run_even_when_a_report_was_written()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")])), "[INF] Version: 5.0.0\n[FTL] crashed while reporting\n", exitCode: 3));
        Assert.Equal(1, o.Code);
        Assert.Contains("crashed while reporting", (string)o.Events.Single()["error"]!);
        Assert.Empty(o.Report!["files"]!.AsObject());
    }

    [Fact]
    public void While_stryker_runs_no_report_or_event_from_an_earlier_run_is_left_claiming_completion()
    {
        using var s = Solution();
        var report = Path.Combine(s.Root, "run", "report.json");
        var events = Path.Combine(s.Root, "run", "events.jsonl");
        Directory.CreateDirectory(Path.GetDirectoryName(report)!);
        File.WriteAllText(report, "{\"files\":{}}");
        File.WriteAllText(events, "{\"type\":\"runFinished\",\"report\":\"x\"}\n");
        bool? reportDuringRun = null;
        string? eventsDuringRun = null;
        var o = Execute(s, new FakeStryker(() =>
        {
            reportDuringRun = File.Exists(report);
            eventsDuringRun = File.Exists(events) ? File.ReadAllText(events) : "";
            return Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")]));
        }));
        Assert.False(reportDuringRun);
        Assert.Equal("", eventsDuringRun);
        Assert.Equal(0, o.Code);
    }

    [Fact]
    public void After_every_run_cleanup_rebuilds_the_solution_without_node_reuse()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")]))));
        var build = o.Stryker.Builds.Single();
        Assert.Equal(["build", Abs(s, "Fixture.sln"), "-nodeReuse:false"], build.Args);
        Assert.Equal("1", build.Env!["MSBUILDDISABLENODEREUSE"]);
        Assert.True(o.Stryker.Calls.IndexOf(o.Stryker.StrykerCall) < o.Stryker.Calls.IndexOf(build));
    }

    [Fact]
    public void A_failed_stryker_run_is_still_cleaned_up()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => null, "[ERR] Project build failed\n", exitCode: 1));
        Assert.Single(o.Stryker.Builds);
    }

    [Fact]
    public void A_run_that_never_started_stryker_needs_no_cleanup()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report()), target: "src/Multi/Greeter.cs");
        Assert.Empty(o.Stryker.Calls);
    }

    [Fact]
    public void A_failing_cleanup_warns_distinctly_and_keeps_the_run_result()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")])),
            build: new ProcessResult(1, "error MSB3027: file is locked", "")));
        Assert.Equal(0, o.Code);
        Assert.Null(o.Events.Last()["error"]);
        Assert.Single(Mutants(o.Report!, "src/Core/Calculator.cs"));
        var warning = o.Events.Last()["warnings"]!.AsArray().Select(w => (string)w!).Single(w => w.Contains(Cleanup.FailedWarning));
        Assert.Contains(Cleanup.FailedWarning, warning);
        Assert.Contains("MSB3027", warning);
    }

    [Fact]
    public void A_failing_cleanup_does_not_replace_the_partial_reason()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => null, "[ERR] Initial test run failed\n", exitCode: 1, build: new ProcessResult(1, "", "")));
        Assert.StartsWith("baseline tests fail", (string)o.Events.Last()["partialReason"]!);
        Assert.Contains(o.Events.Last()["warnings"]!.AsArray(), w => ((string)w!).Contains(Cleanup.FailedWarning));
    }

    [Fact]
    public void The_cleanup_command_rebuilds_and_a_failure_is_a_warning_not_an_error_exit()
    {
        using var s = Solution();
        var ok = new FakeStryker(() => null);
        Assert.Equal(0, Program.Run(["cleanup", "--workspace", s.Root], ok, new StringWriter(), new StringWriter()));
        Assert.Equal(["build", Abs(s, "Fixture.sln"), "-nodeReuse:false"], ok.Builds.Single().Args);

        var stderr = new StringWriter();
        var failing = new FakeStryker(() => null, build: new ProcessResult(1, "", ""));
        Assert.Equal(0, Program.Run(["cleanup", "--workspace", s.Root], failing, new StringWriter(), stderr));
        Assert.Contains(Cleanup.FailedWarning, stderr.ToString());
    }

    [Fact]
    public void A_solution_less_workspace_rebuilds_each_test_project()
    {
        using var s = new TempSolution()
            .Project("src/Lib/Lib.csproj").File("src/Lib/Thing.cs", "class Thing {}")
            .Project("tests/A.Tests/A.Tests.csproj", references: "../../src/Lib/Lib.csproj", packages: "Microsoft.NET.Test.Sdk,xunit")
            .Project("tests/B.Tests/B.Tests.csproj", references: "../../src/Lib/Lib.csproj", packages: "xunit.v3");
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Lib/Thing.cs"), [Mutant("0", "Killed")]))), target: "src/Lib/Thing.cs");
        Assert.Equal([Abs(s, "tests/A.Tests/A.Tests.csproj"), Abs(s, "tests/B.Tests/B.Tests.csproj")], o.Stryker.Builds.Select(b => b.Args[1]));
    }

    [Fact]
    public void An_empty_target_list_ends_in_a_failed_run_not_a_crash()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report()), target: "");
        Assert.NotEqual(0, o.Code);
        Assert.Equal("runFinished", (string?)o.Events.Last()["type"]);
        Assert.Contains("target", (string?)o.Events.Last()["error"]);
        Assert.DoesNotContain(o.Stryker.Calls, c => c.Args.Count > 0 && c.Args[0] == "stryker");
    }

    [Fact]
    public void A_report_whose_files_is_not_an_object_ends_in_a_failed_run()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => new JsonObject { ["schemaVersion"] = "2", ["files"] = new JsonArray() }));
        Assert.NotEqual(0, o.Code);
        Assert.Equal("runFinished", (string?)o.Events.Last()["type"]);
        Assert.NotNull((string?)o.Events.Last()["error"]);
        Assert.Empty(o.Report!["files"]!.AsObject());
    }

    [Fact]
    public void A_null_mutant_ends_in_a_failed_run()
    {
        using var s = Solution();
        var report = Report((Abs(s, "src/Core/Calculator.cs"), []));
        report["files"]![Abs(s, "src/Core/Calculator.cs")]!["mutants"]!.AsArray().Add(null);
        var o = Execute(s, new FakeStryker(() => report));
        Assert.NotEqual(0, o.Code);
        Assert.Equal("runFinished", (string?)o.Events.Last()["type"]);
        Assert.NotNull((string?)o.Events.Last()["error"]);
    }

    [Fact]
    public void A_failing_cleanup_is_logged_once()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")])),
            build: new ProcessResult(1, "error MSB3027: file is locked", "")));
        Assert.Single(o.Stderr.Split('\n'), l => l.Contains(Cleanup.FailedWarning));
    }

    [Fact]
    public void A_multi_target_run_without_a_Picking_line_warns()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report(), log: "Version: 5.0.0\n"), target: "src/Multi/Greeter.cs", tfm: "net8.0");
        Assert.Null(o.Events.Last()["error"]);
        Assert.Contains(o.Events.Last()["warnings"]!.AsArray(), w => ((string)w!).Contains("net8.0"));
    }

    [Fact]
    public void A_run_whose_log_has_no_version_banner_warns()
    {
        using var s = Solution();
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [Mutant("0", "Killed")])), log: "no banner\n"));
        Assert.Equal(0, o.Code);
        Assert.Contains(o.Events.Last()["warnings"]!.AsArray(), w => ((string)w!).Contains("version"));
    }

    [Fact]
    public void A_mutant_without_an_id_fails_the_run_naming_the_missing_id()
    {
        using var s = Solution();
        var noId = Mutant("0", "Killed");
        noId.Remove("id");
        var o = Execute(s, new FakeStryker(() => Report((Abs(s, "src/Core/Calculator.cs"), [noId, (JsonObject)noId.DeepClone()]))));
        Assert.NotEqual(0, o.Code);
        Assert.Contains("without an id", (string)o.Events.Last()["error"]!);
    }
}
