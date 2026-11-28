using System.Text.Json.Nodes;
using Xunit;

namespace StrykerNetAdapter.Tests;

/// <summary>The adapter's Unmutated test runs: `dotnet test` N times before Stryker.NET starts.</summary>
[Collection("process environment")]
public class UnmutatedRunTests
{
    private const string Calc = "src/Core/Calculator.cs";

    /// <summary>One source project with one VSTest project.</summary>
    private static TempSolution Solution() => new TempSolution()
        .File("Fixture.sln")
        .File("Directory.Build.props", "<Project />")
        .Project("src/Core/Core.csproj")
        .Project("tests/Core.Tests/Core.Tests.csproj", references: "../../src/Core/Core.csproj", packages: "Microsoft.NET.Test.Sdk,xunit")
        .File("src/Core/Calculator.cs", "class Calculator {}")
        .File("tests/Core.Tests/CalculatorTests.cs", "namespace Core.Tests; public class CalculatorTests {}");

    private static string Xml(params (string Name, string Outcome)[] tests) =>
        FlakyTests.Trx(tests.Select(t => FlakyTests.Test(t.Name, t.Outcome)));

    private static string Green => Xml(("Core.Tests.CalculatorTests.Adds", "Passed"), ("Core.Tests.CalculatorTests.Subs", "Passed"));
    private static string Alternating(bool pass) => Xml(("Core.Tests.CalculatorTests.Adds", "Passed"), ("Core.Tests.CalculatorTests.Subs", pass ? "Passed" : "Failed"));
    private static string Red => Xml(("Core.Tests.CalculatorTests.Adds", "Passed"), ("Core.Tests.CalculatorTests.Subs", "Failed"));

    /// <summary>A `dotnet test` stand-in answering call k with script[k] (the last one repeats) and writing its TRX to the `--logger` path.</summary>
    private static Func<IReadOnlyList<string>, ProcessResult> Script(params (int Exit, string? Trx)[] script)
    {
        var call = 0;
        return args =>
        {
            var (exit, trx) = script[Math.Min(call++, script.Length - 1)];
            if (trx is not null) File.WriteAllText(TrxPath(args), trx);
            return new ProcessResult(exit, "", "");
        };
    }

    private static string TrxPath(IReadOnlyList<string> args)
    {
        var logger = args[args.ToList().IndexOf("--logger") + 1];
        const string key = "LogFileName=";
        var path = logger[(logger.IndexOf(key, StringComparison.Ordinal) + key.Length)..];
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        return path;
    }

    private static FakeStryker Fake(TempSolution s, Func<IReadOnlyList<string>, ProcessResult>? test = null, string log = "[INF] Version: 5.0.0\n", int exit = 0) =>
        new(() => RunTests.Report((RunTests.Abs(s, Calc), [RunTests.Mutant("0", "Killed")])), log, exit, test: test);

    private static List<IReadOnlyList<string>> TestCalls(FakeStryker f) =>
        f.Calls.Where(c => c.Args.Count > 0 && c.Args[0] == "test").Select(c => c.Args).ToList();

    private static bool StrykerRan(FakeStryker f) => f.Calls.Any(c => c.Args.Count > 0 && c.Args[0] == "stryker");

    private static JsonNode Finished(RunTests.Outcome o) => o.Events.Single(e => (string?)e["type"] == "runFinished");

    private static string Warnings(RunTests.Outcome o) => Finished(o)["warnings"]?.ToJsonString() ?? "";

    [Theory]
    [InlineData(null)]
    [InlineData("1")]
    public void AbsentOrOneRunsNoExtraTest(string? runs)
    {
        using var s = Solution();
        var f = Fake(s);
        var o = RunTests.Execute(s, f, baselineRuns: runs);
        Assert.Equal(0, o.Code);
        Assert.Empty(TestCalls(f));
        Assert.True(StrykerRan(f));
        Assert.DoesNotContain(o.Events, e => (string?)e["type"] == "flakyTests");
    }

    [Theory]
    [InlineData("0")]
    [InlineData("abc")]
    [InlineData("-2")]
    public void ZeroOrNonNumericWarnsAndIsTreatedAsOne(string runs)
    {
        using var s = Solution();
        var f = Fake(s);
        var o = RunTests.Execute(s, f, baselineRuns: runs);
        Assert.Empty(TestCalls(f));
        Assert.True(StrykerRan(f));
        Assert.Contains("MUTATION_BASELINE_RUNS", Warnings(o));
    }

    [Fact]
    public void AFlakyTestIsNamedInAFlakyTestsEventThenStrykerRunsNormally()
    {
        using var s = Solution();
        var f = Fake(s, Script((0, Alternating(true)), (1, Alternating(false))));
        var o = RunTests.Execute(s, f, baselineRuns: "2");
        Assert.Equal(0, o.Code);
        Assert.Equal(2, TestCalls(f).Count);
        var flaky = o.Events.Single(e => (string?)e["type"] == "flakyTests");
        Assert.Equal(["Core.Tests.CalculatorTests.Subs"], flaky["names"]!.AsArray().Select(n => (string)n!).ToList());
        Assert.True(o.Events.IndexOf(flaky) < o.Events.IndexOf(Finished(o)));
        Assert.True(StrykerRan(f));
        Assert.Null(Finished(o)["partial"]);
        Assert.Null(Finished(o)["error"]);
    }

    [Fact]
    public void ACleanSuiteSendsNoFlakyTestsEvent()
    {
        using var s = Solution();
        var f = Fake(s, Script((0, Green)));
        var o = RunTests.Execute(s, f, baselineRuns: "3");
        Assert.Equal(3, TestCalls(f).Count);
        Assert.DoesNotContain(o.Events, e => (string?)e["type"] == "flakyTests");
        Assert.True(StrykerRan(f));
    }

    [Fact]
    public void EveryMutantStatusIsUnchangedByFlakiness()
    {
        using var s = Solution();
        string[] statuses = ["Killed", "Survived", "NoCoverage", "Timeout", "CompileError", "RuntimeError", "Ignored"];
        var report = RunTests.Report((RunTests.Abs(s, Calc), statuses.Select((st, i) => RunTests.Mutant(i.ToString(), st)).ToArray()));
        var f = new FakeStryker(() => report, test: Script((0, Alternating(true)), (1, Alternating(false))));
        var o = RunTests.Execute(s, f, baselineRuns: "2");
        var got = o.Report!["files"]![Calc]!["mutants"]!.AsArray().Select(m => (string)m!["status"]!).ToList();
        Assert.Equal(statuses, got);
    }

    [Fact]
    public void ARedBaselineIsPartialNamesTheTestsAndNeverLaunchesStryker()
    {
        using var s = Solution();
        var f = Fake(s, Script((1, Red)));
        var o = RunTests.Execute(s, f, baselineRuns: "2");
        Assert.Equal(0, o.Code);
        Assert.False(StrykerRan(f));
        var finished = Finished(o);
        Assert.True((bool)finished["partial"]!);
        Assert.Contains("Core.Tests.CalculatorTests.Subs", (string)finished["partialReason"]!);
        Assert.Null(finished["error"]);
        Assert.DoesNotContain(o.Events, e => (string?)e["type"] == "flakyTests");
    }

    [Fact]
    public void EveryRunCrashingIsPartialWithItsOwnReason()
    {
        using var s = Solution();
        var f = Fake(s, Script((1, null)));
        var o = RunTests.Execute(s, f, baselineRuns: "2");
        Assert.False(StrykerRan(f));
        var finished = Finished(o);
        Assert.True((bool)finished["partial"]!);
        Assert.Contains("crashed", (string)finished["partialReason"]!);
        Assert.Contains("crashed", Warnings(o));
    }

    [Fact]
    public void AnAbortedTrxIsACrash()
    {
        using var s = Solution();
        var aborted = FlakyTests.Trx([FlakyTests.Test("Core.Tests.CalculatorTests.Adds", "Passed")], summary: "Aborted");
        var f = Fake(s, Script((1, aborted)));
        var o = RunTests.Execute(s, f, baselineRuns: "2");
        Assert.False(StrykerRan(f));
        Assert.Contains("crashed", (string)Finished(o)["partialReason"]!);
    }

    [Fact]
    public void OneCrashedRunIsDroppedWithAWarningAndTheRest_Compare()
    {
        using var s = Solution();
        var f = Fake(s, Script((1, null), (0, Alternating(true)), (1, Alternating(false))));
        var o = RunTests.Execute(s, f, baselineRuns: "3");
        Assert.True(StrykerRan(f));
        Assert.Null(Finished(o)["partial"]);
        Assert.Contains("run 1 crashed", Warnings(o));
        Assert.Contains(o.Events, e => (string?)e["type"] == "flakyTests");
    }

    [Fact]
    public void ExitOneWithATrxNamingFailuresIsComparedNormally()
    {
        using var s = Solution();
        var f = Fake(s, Script((1, Alternating(false)), (0, Alternating(true))));
        var o = RunTests.Execute(s, f, baselineRuns: "2");
        Assert.True(StrykerRan(f));
        Assert.Contains(o.Events, e => (string?)e["type"] == "flakyTests");
    }

    [Fact]
    public void ExitZeroWithoutATrxIsASetupError()
    {
        using var s = Solution();
        var f = Fake(s, Script((0, null)));
        var o = RunTests.Execute(s, f, baselineRuns: "2");
        Assert.Equal(1, o.Code);
        Assert.False(StrykerRan(f));
        Assert.Contains("TRX", (string)Finished(o)["error"]!);
    }

    [Fact]
    public void AMalformedTrxIsASetupErrorNamingTheFile()
    {
        using var s = Solution();
        var f = Fake(s, Script((0, "<TestRun>")));
        var o = RunTests.Execute(s, f, baselineRuns: "2");
        Assert.Equal(1, o.Code);
        Assert.Contains(".trx", (string)Finished(o)["error"]!);
    }

    [Fact]
    public void AnEmptyTrxIsASetupError()
    {
        using var s = Solution();
        var f = Fake(s, Script((0, FlakyTests.Trx([]))));
        var o = RunTests.Execute(s, f, baselineRuns: "2");
        Assert.Equal(1, o.Code);
        Assert.Contains("no test results", (string)Finished(o)["error"]!);
    }

    [Fact]
    public void ARedSuiteWithOneRunIsPartialNotAnError()
    {
        using var s = Solution();
        var f = Fake(s, log: "[INF] Version: 5.0.0\n[ERR] Initial test run failed.\n", exit: 1);
        var o = RunTests.Execute(s, f);
        Assert.Equal(0, o.Code);
        var finished = Finished(o);
        Assert.True((bool)finished["partial"]!);
        Assert.Contains("baseline tests fail", (string)finished["partialReason"]!);
        Assert.Null(finished["error"]);
    }

    [Fact]
    public void StrykerBreaksOnAnInitialTestFailure()
    {
        using var s = Solution();
        var f = Fake(s);
        RunTests.Execute(s, f);
        Assert.Contains("--break-on-initial-test-failure", f.Args);
    }

    [Fact]
    public void AProjectWhoseFilterMatchesNothingDoesNotFailTheRun()
    {
        using var s = RunTests.Solution();
        var call = 0;
        var f = Fake(s, args =>
        {
            File.WriteAllText(TrxPath(args), call++ % 2 == 0 ? Green : FlakyTests.Trx([]));
            return new ProcessResult(0, "", "");
        });
        var o = RunTests.Execute(s, f, baselineRuns: "2");
        Assert.Equal(0, o.Code);
        Assert.True(StrykerRan(f));
        Assert.Null(Finished(o)["error"]);
    }

    [Fact]
    public void EveryProjectRunningNothingIsASetupError()
    {
        using var s = RunTests.Solution();
        var f = Fake(s, Script((0, FlakyTests.Trx([]))));
        var o = RunTests.Execute(s, f, baselineRuns: "2");
        Assert.Equal(1, o.Code);
        Assert.Contains("no test results", (string)Finished(o)["error"]!);
    }

    [Theory]
    [InlineData("<TestRun>")]
    [InlineData(null)]
    public void AnUnreadableTrxAtANonZeroExitIsACrashNotASetupError(string? trx)
    {
        using var s = Solution();
        var f = Fake(s, Script((1, trx)));
        var o = RunTests.Execute(s, f, baselineRuns: "2");
        Assert.Equal(0, o.Code);
        Assert.Null(Finished(o)["error"]);
        Assert.Contains("crashed", (string)Finished(o)["partialReason"]!);
    }

    [Fact]
    public void AFlakySuiteDoesNotBreakOnStrykersInitialTestFailure()
    {
        using var s = Solution();
        var f = Fake(s, Script((0, Alternating(true)), (1, Alternating(false))), log: "[INF] Version: 5.0.0\n[ERR] Initial test run failed.\n", exit: 1);
        var o = RunTests.Execute(s, f, baselineRuns: "2");
        Assert.DoesNotContain("--break-on-initial-test-failure", f.Args);
        Assert.Contains("break-on-initial-test-failure", Warnings(o));
    }

    [Fact]
    public void ACleanSuiteKeepsTheBreakFlagAtEveryRunCount()
    {
        using var s = Solution();
        var f = Fake(s, Script((0, Green)));
        RunTests.Execute(s, f, baselineRuns: "2");
        Assert.Contains("--break-on-initial-test-failure", f.Args);
    }

    [Fact]
    public void NoTestDetectedIsAnErrorNotAPartialRedSuite()
    {
        using var s = Solution();
        var f = Fake(s, log: "[INF] Version: 5.0.0\n[ERR] No test has been detected.\n", exit: 1);
        var o = RunTests.Execute(s, f);
        Assert.Equal(1, o.Code);
        Assert.Null(Finished(o)["partial"]);
        Assert.Contains("baseline tests fail", (string)Finished(o)["error"]!);
    }

    [Fact]
    public void TheTestRunsCarryTheUnmutatedRunMarker()
    {
        using var s = Solution();
        var f = Fake(s, Script((0, Green)));
        RunTests.Execute(s, f, baselineRuns: "2");
        foreach (var call in f.Calls.Where(c => c.Args.Count > 0 && c.Args[0] == "test"))
            Assert.Equal("1", call.Env![UnmutatedRuns.MarkerEnvName]);
        Assert.False(f.StrykerCall.Env!.ContainsKey(UnmutatedRuns.MarkerEnvName));
    }

    [Fact]
    public void ARerunRunsNoUnmutatedTestRuns()
    {
        using var s = Solution();
        var f = Fake(s, Script((0, Green)));
        var o = RunTests.Execute(s, f, baselineRuns: "3", rerun: Path.Combine(s.Root, "rerun.json"));
        Assert.Empty(TestCalls(f));
        Assert.True(StrykerRan(f));
        Assert.Equal(0, o.Code);
    }

    [Fact]
    public void TwoTestProjectsWriteTwoTrxFilesPerRunWithoutOverwriting()
    {
        using var s = RunTests.Solution();
        var paths = new List<string>();
        var f = Fake(s, args =>
        {
            var path = TrxPath(args);
            paths.Add(path);
            File.WriteAllText(path, Green);
            return new ProcessResult(0, "", "");
        });
        RunTests.Execute(s, f, baselineRuns: "2");
        Assert.Equal(4, paths.Count);
        Assert.Equal(4, paths.Distinct().Count());
    }

    [Fact]
    public void FrameworkProjectAndFilterEqualWhatStrykerGets()
    {
        using var s = RunTests.Solution().File("src/Multi/Multi.cs", "class Multi {}").File("tests/Core.Tests/stryker-config.json", "{\"stryker-config\":{\"test-case-filter\":\"Category!=Slow\"}}");
        var f = new FakeStryker(() => RunTests.Report(), test: Script((0, Green)));
        var o = RunTests.Execute(s, f, target: "src/Multi/Multi.cs", tests: "tests/Core.Tests/CalculatorTests.cs", tfm: "net8.0", baselineRuns: "2");
        var test = TestCalls(f).First();
        var stryker = o.Stryker.Args;
        var tp = stryker[stryker.ToList().IndexOf("-tp") + 1];
        Assert.Equal(tp, test[1]);
        Assert.Equal("net8.0", test[test.ToList().IndexOf("--framework") + 1]);
        var filter = (string)JsonNode.Parse(RunTests.ConfigFile(o))!["stryker-config"]!["test-case-filter"]!;
        Assert.Equal(filter, test[test.ToList().IndexOf("--filter") + 1]);
        Assert.Contains("Category!=Slow", filter);
        Assert.Contains("CalculatorTests", filter);
    }

    [Fact]
    public void NoFilterOrFrameworkWhenStrykerGetsNone()
    {
        using var s = Solution();
        var f = Fake(s, Script((0, Green)));
        RunTests.Execute(s, f, baselineRuns: "2");
        var test = TestCalls(f).First();
        Assert.DoesNotContain("--filter", test);
        Assert.DoesNotContain("--framework", test);
    }
}
