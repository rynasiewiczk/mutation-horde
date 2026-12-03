using System.Text;
using System.Text.Json.Nodes;
using Xunit;

namespace StrykerNetAdapter.Tests;

public class FlakyTests
{
    private const string Ns = "http://microsoft.com/schemas/VisualStudio/TeamTest/2010";

    /// <summary>One result row: test id, class, method, display name, outcome.</summary>
    internal sealed record Row(string Id, string Class, string Method, string Display, string Outcome, string Inner = "");

    internal static string Trx(IEnumerable<Row> rows, string summary = "Completed")
    {
        var sb = new StringBuilder($"<?xml version=\"1.0\" encoding=\"UTF-8\"?><TestRun xmlns=\"{Ns}\"><Results>");
        var list = rows.ToList();
        foreach (var r in list)
            sb.Append($"<UnitTestResult testId=\"{r.Id}\" testName=\"{System.Security.SecurityElement.Escape(r.Display)}\" outcome=\"{r.Outcome}\">{(r.Inner.Length > 0 ? $"<InnerResults>{r.Inner}</InnerResults>" : "")}</UnitTestResult>");
        sb.Append("</Results><TestDefinitions>");
        foreach (var r in list.DistinctBy(r => r.Id))
            sb.Append($"<UnitTest name=\"{r.Method}\" id=\"{r.Id}\"><TestMethod className=\"{r.Class}\" name=\"{r.Method}\" /></UnitTest>");
        sb.Append($"</TestDefinitions><ResultSummary outcome=\"{summary}\" /></TestRun>");
        return sb.ToString();
    }

    internal static Row Test(string name, string outcome, string id = "")
    {
        var dot = name.LastIndexOf('.');
        return new Row(id.Length > 0 ? id : Guid.NewGuid().ToString(), name[..dot], name[(dot + 1)..], name, outcome);
    }

    private static TrxRun Parse(string xml)
    {
        using var s = new TempSolution();
        s.File("a.trx", xml);
        return StrykerNetAdapter.Trx.Parse(Path.Combine(s.Root, "a.trx"));
    }

    private static TrxRun Run(params (string Name, string Outcome)[] tests) => Parse(Trx(tests.Select(t => Test(t.Name, t.Outcome))));

    [Theory]
    [InlineData("Passed", TestOutcome.Passed)]
    [InlineData("Failed", TestOutcome.Failed)]
    [InlineData("Error", TestOutcome.Failed)]
    [InlineData("Timeout", TestOutcome.Failed)]
    [InlineData("Aborted", TestOutcome.Failed)]
    [InlineData("NotExecuted", TestOutcome.NotRun)]
    [InlineData("Inconclusive", TestOutcome.NotRun)]
    public void OutcomesAreMapped(string trxOutcome, TestOutcome expected) =>
        Assert.Equal(expected, Run(("N.C.T", trxOutcome)).Outcomes["N.C.T"]);

    [Fact]
    public void NamesAreClassPlusMethod()
    {
        var run = Parse(Trx([new Row("1", "Lib.Tests.ATests", "Doubles", "Lib.Tests.ATests.Doubles", "Passed")]));
        Assert.Equal(["Lib.Tests.ATests.Doubles"], run.Outcomes.Keys);
    }

    [Fact]
    public void DataDrivenRowsShareOneNameAndAFailedRowFailsIt()
    {
        var id = "11111111-1111-1111-1111-111111111111";
        var run = Parse(Trx([
            new Row(id, "N.C", "Sum", "Sum(1,2)", "Passed"),
            new Row(id, "N.C", "Sum", "Sum(2,2)", "Failed"),
        ]));
        Assert.Equal(TestOutcome.Failed, run.Outcomes["N.C.Sum"]);
        Assert.Single(run.Outcomes);
    }

    [Fact]
    public void MsTestInnerResultsAreReadInsteadOfTheirParent()
    {
        var id = "22222222-2222-2222-2222-222222222222";
        var inner = $"<UnitTestResult testId=\"{id}\" testName=\"Sum (1)\" outcome=\"Passed\" /><UnitTestResult testId=\"{id}\" testName=\"Sum (2)\" outcome=\"Failed\" />";
        var run = Parse(Trx([new Row(id, "N.C", "Sum", "Sum", "Failed", inner)]));
        Assert.Equal(TestOutcome.Failed, run.Outcomes["N.C.Sum"]);
        Assert.Single(run.Outcomes);
    }

    [Fact]
    public void ADataRowWithDifferentDisplayNamesInTwoRunsButAllPassingIsNotFlaky()
    {
        var id = "33333333-3333-3333-3333-333333333333";
        var a = Parse(Trx([new Row(id, "N.C", "Sum", "Sum(1)", "Passed")]));
        var b = Parse(Trx([new Row(id, "N.C", "Sum", "Sum(1, \"x\")", "Passed")]));
        Assert.Empty(FlakyComparison.Combine([new UnmutatedRun(0, a), new UnmutatedRun(0, b)]).Flaky);
    }

    [Fact]
    public void AnEmptyTrxIsASetupErrorNotNoFlakyTests() =>
        Assert.Contains("no test results", Assert.Throws<AdapterException>(() => Parse(Trx([]))).Message);

    [Fact]
    public void AMissingTrxIsASetupError()
    {
        using var s = new TempSolution();
        var path = Path.Combine(s.Root, "gone.trx");
        Assert.Contains("gone.trx", Assert.Throws<AdapterException>(() => StrykerNetAdapter.Trx.Parse(path)).Message);
    }

    [Fact]
    public void AMalformedTrxNamesTheFile()
    {
        using var s = new TempSolution();
        s.File("bad.trx", "<TestRun><Results>");
        Assert.Contains("bad.trx", Assert.Throws<AdapterException>(() => StrykerNetAdapter.Trx.Parse(Path.Combine(s.Root, "bad.trx"))).Message);
    }

    [Fact]
    public void AnAbortedSummaryIsFlagged()
    {
        Assert.True(Parse(Trx([Test("N.C.T", "Passed")], summary: "Aborted")).Aborted);
        Assert.False(Run(("N.C.T", "Passed")).Aborted);
    }

    [Fact]
    public void ReportsFromTwoTestProjectsAreMerged()
    {
        var merged = StrykerNetAdapter.Trx.Merge([Run(("A.T1", "Passed")), Run(("B.T2", "Failed"))]);
        Assert.Equal(2, merged.Outcomes.Count);
        Assert.Equal(TestOutcome.Failed, merged.Outcomes["B.T2"]);
    }

    private static UnmutatedRun Ok(params (string Name, string Outcome)[] tests) =>
        new(tests.Any(t => t.Outcome is "Failed" or "Error" or "Timeout" or "Aborted") ? 1 : 0, Run(tests));

    private static JsonArray SharedCases()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir is not null && !File.Exists(Path.Combine(dir.FullName, "contract", "unmutated-run-cases.json"))) dir = dir.Parent;
        return JsonNode.Parse(File.ReadAllText(Path.Combine(dir!.FullName, "contract", "unmutated-run-cases.json")))!["cases"]!.AsArray();
    }

    public static IEnumerable<object[]> SharedCaseNames() => SharedCases().Select(c => new object[] { (string)c!["name"]! });

    private static UnmutatedRun SharedRun(JsonNode run)
    {
        var outcomes = run["outcomes"] as JsonObject;
        var trx = outcomes is null ? null : new TrxRun(
            outcomes.ToDictionary(o => o.Key, o => (string)o.Value! switch { "passed" => TestOutcome.Passed, "failed" => TestOutcome.Failed, _ => TestOutcome.NotRun }, StringComparer.Ordinal),
            Aborted: false);
        return new UnmutatedRun((int)run["exitCode"]!, trx);
    }

    private static string[] Names(JsonNode? array) => array!.AsArray().Select(n => (string)n!).ToArray();

    [Theory]
    [MemberData(nameof(SharedCaseNames))]
    public void SharedUnmutatedRunCase(string name)
    {
        var c = SharedCases().Single(x => (string)x!["name"]! == name)!;
        var v = FlakyComparison.Combine(c["runs"]!.AsArray().Select(r => SharedRun(r!)).ToList());
        var expect = c["expect"]!;
        Assert.Equal((bool)expect["green"]!, v.Green);
        Assert.Equal(Names(expect["flaky"]), v.Flaky);
        Assert.Equal(Names(expect["warnings"]), v.Warnings);
        Assert.Equal(Names(expect["failures"]), v.Failures);
        Assert.Equal((bool)expect["allCrashed"]!, v.AllCrashed);
    }

    [Fact]
    public void AnAbortedTrxCountsAsACrash()
    {
        var aborted = new UnmutatedRun(1, Parse(Trx([Test("N.C.T", "Passed")], summary: "Aborted")));
        Assert.True(aborted.Crashed);
        Assert.False(Ok(("N.C.T", "Failed")).Crashed);
    }
}
