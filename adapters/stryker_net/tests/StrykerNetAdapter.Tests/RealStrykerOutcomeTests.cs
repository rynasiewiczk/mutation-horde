using System.Text.Json.Nodes;
using Xunit;

namespace StrykerNetAdapter.Tests;

/// <summary>
/// Outcomes only the real Stryker.NET produces, on a copy of the test fixture: a Timeout, the `--mutate`
/// scope of a single-file target, and a target with no mutable code.
/// </summary>
[Trait("Category", "adapter")]
[Collection(RealStryker.Collection)]
public sealed class RealStrykerOutcomeTests : IDisposable
{
    private readonly string _dir = Directory.CreateTempSubdirectory("stryker-net-outcomes-").FullName;
    private string Fixture => Path.Combine(_dir, "fixture");

    public RealStrykerOutcomeTests()
    {
        File.Copy(Path.Combine(ProcessHygieneTests.TestsDir, "dotnet-tools.json"), Path.Combine(_dir, "dotnet-tools.json"));
        ProcessHygieneTests.Copy(Path.Combine(ProcessHygieneTests.TestsDir, "fixture"), Fixture);
        ProcessHygieneTests.Must("dotnet", "tool restore", _dir);
    }

    private static string AdapterDll => Path.Combine(AppContext.BaseDirectory, "stryker-net-adapter.dll");

    private (int Code, JsonNode Report, List<JsonNode> Events, string Output) Adapter(string target)
    {
        var run = Path.Combine(_dir, "run");
        var events = Path.Combine(run, "events.jsonl");
        var report = Path.Combine(run, "report.json");
        var (code, output) = ProcessHygieneTests.Run("dotnet",
            $"\"{AdapterDll}\" run --workspace \"{Fixture}\" --target \"{target}\" --jobs 2 --events \"{events}\" --report \"{report}\"", Fixture);
        Assert.True(File.Exists(report), output);
        var lines = File.ReadAllLines(events).Where(l => l.Length > 0).Select(l => JsonNode.Parse(l)!).ToList();
        return (code, JsonNode.Parse(File.ReadAllText(report))!, lines, output);
    }

    private void Write(string rel, string text)
    {
        var path = Path.Combine(Fixture, rel);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        File.WriteAllText(path, text);
    }

    [DotnetFact]
    public void A_mutant_that_never_terminates_is_a_Timeout()
    {
        Write("src/Core/Loop.cs", "namespace Core;\npublic static class Loop\n{\n    public static int CountTo(int n)\n    {\n        var i = 0;\n        while (i < n) i++;\n        return i;\n    }\n}\n");
        Write("tests/Core.Tests/LoopTests.cs", "using Core;\nusing Xunit;\nnamespace Core.Tests;\npublic class LoopTests\n{\n    [Fact] public void Counts() => Assert.Equal(3, Loop.CountTo(3));\n}\n");
        var (code, report, _, output) = Adapter("src/Core/Loop.cs");
        Assert.True(code == 0, output);
        Assert.Contains(report["files"]!["src/Core/Loop.cs"]!["mutants"]!.AsArray(), m => (string?)m!["status"] == "Timeout");
    }

    [DotnetFact]
    public void A_single_file_target_mutates_no_file_sharing_its_name()
    {
        Write("src/Core/Sub/Calculator.cs", "namespace Core.Sub;\npublic static class Calculator\n{\n    public static int Twice(int x) => x * 2;\n}\n");
        var (code, report, _, output) = Adapter("src/Core/Calculator.cs");
        Assert.True(code == 0, output);
        Assert.NotEmpty(report["files"]!["src/Core/Calculator.cs"]!["mutants"]!.AsArray());
        var stryker = JsonNode.Parse(File.ReadAllText(Path.Combine(_dir, "run", "stryker", "reports", "mutation-report.json")))!;
        var other = stryker["files"]!.AsObject().Single(f => f.Key.Replace(Path.DirectorySeparatorChar, '/').EndsWith("Core/Sub/Calculator.cs", StringComparison.Ordinal));
        Assert.All(other.Value!["mutants"]!.AsArray(), m => Assert.Equal("Ignored", (string?)m!["status"]));
    }

    [DotnetFact]
    public void A_file_with_no_mutable_code_finishes_with_an_empty_report()
    {
        var (code, report, events, output) = Adapter("src/Core/Constants.cs");
        Assert.True(code == 0, output);
        Assert.All(report["files"]!.AsObject(), f => Assert.Empty(f.Value!["mutants"]!.AsArray()));
        Assert.Null(events.Last()["error"]);
        Assert.Equal("runFinished", (string?)events.Last()["type"]);
    }

    public void Dispose()
    {
        ProcessHygieneTests.Run("dotnet", "build-server shutdown", _dir);
        try { Directory.Delete(_dir, recursive: true); } catch (IOException) { } catch (UnauthorizedAccessException) { }
    }
}
