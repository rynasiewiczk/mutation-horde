using System.Text.Json.Nodes;
using Xunit;

namespace StrykerNetAdapter.Tests;

/// <summary>The report carries the marker filter (the mutator type) on each mutant, so core needs no copy of the table.</summary>
public sealed class IgnoreMarkerFilterTests
{
    private static JsonObject Mapped(params string[] mutatorNames)
    {
        var mutants = new JsonArray();
        for (var i = 0; i < mutatorNames.Length; i++)
            mutants.Add(new JsonObject { ["id"] = $"{i}", ["status"] = "Survived", ["mutatorName"] = mutatorNames[i] });
        var stryker = new JsonObject { ["files"] = new JsonObject { ["src/A.cs"] = new JsonObject { ["mutants"] = mutants } } };
        return Mapping.Map(stryker, Path.GetFullPath("."), ["src/A.cs"], filtered: false, warn: _ => { });
    }

    private static JsonObject Mutant(JsonObject report, int index) =>
        report["files"]!["src/A.cs"]!["mutants"]!.AsArray()[index]!.AsObject();

    [Fact]
    public void A_known_display_name_sets_the_filter()
    {
        var report = Mapped("Equality mutation");
        Assert.Equal("Equality", (string?)Mutant(report, 0)["ignoreMarkerFilter"]);
    }

    [Fact]
    public void An_unknown_display_name_leaves_the_field_absent()
    {
        var report = Mapped("Frobnicate mutation");
        Assert.False(Mutant(report, 0).ContainsKey("ignoreMarkerFilter"));
    }

    [Fact]
    public void A_mutant_without_a_name_leaves_the_field_absent()
    {
        var stryker = new JsonObject
        {
            ["files"] = new JsonObject { ["src/A.cs"] = new JsonObject { ["mutants"] = new JsonArray(new JsonObject { ["id"] = "1", ["status"] = "Survived" }) } },
        };
        var report = Mapping.Map(stryker, Path.GetFullPath("."), ["src/A.cs"], filtered: false, warn: _ => { });
        Assert.False(Mutant(report, 0).ContainsKey("ignoreMarkerFilter"));
    }

    [Fact]
    public void Every_shared_case_reaches_the_report_with_the_exact_value()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir is not null && !File.Exists(Path.Combine(dir.FullName, "mutator_type_cases.json"))) dir = dir.Parent;
        var cases = JsonNode.Parse(File.ReadAllText(Path.Combine(dir!.FullName, "mutator_type_cases.json")))!.AsArray();
        var report = Mapped(cases.Select(c => (string)c!["name"]!).ToArray());
        for (var i = 0; i < cases.Count; i++)
            Assert.Equal((string?)cases[i]!["type"], (string?)Mutant(report, i)["ignoreMarkerFilter"]);
    }
}
