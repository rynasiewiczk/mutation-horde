using System.Text.Json.Nodes;
using Xunit;

namespace StrykerNetAdapter.Tests;

public class MutatorSelectionTests
{
    private static IReadOnlyList<string> Ignore(string? json, List<string>? warnings = null) =>
        MutatorSelection.IgnoreList(json, (warnings ??= []).Add);

    [Fact]
    public void No_selection_ignores_nothing()
    {
        Assert.Empty(Ignore(null));
        Assert.Empty(Ignore(""));
        Assert.Empty(Ignore("{}"));
        Assert.Empty(Ignore("{\"include\":[],\"exclude\":[]}"));
    }

    [Fact]
    public void Exclude_maps_to_ignore_mutations_case_insensitively() =>
        Assert.Equal(["String", "Linq"], Ignore("{\"exclude\":[\"string\",\"LINQ\"]}").OrderByDescending(x => x == "String"));

    [Fact]
    public void Patterns_are_globs()
    {
        var ignored = Ignore("{\"exclude\":[\"String*\",\"?inq\"]}");
        Assert.Equal(["String", "Linq", "StringMethod"], ignored.OrderBy(x => x == "StringMethod" ? 2 : x == "Linq" ? 1 : 0));
    }

    [Fact]
    public void Include_ignores_the_complement_of_the_known_types()
    {
        var ignored = Ignore("{\"include\":[\"Arithmetic\",\"boolean\"]}");
        Assert.DoesNotContain("Arithmetic", ignored);
        Assert.DoesNotContain("Boolean", ignored);
        Assert.Equal(MutatorSelection.KnownTypes.Count - 2, ignored.Count);
    }

    [Fact]
    public void Exclude_wins_over_include()
    {
        var ignored = Ignore("{\"include\":[\"Arithmetic\",\"Boolean\"],\"exclude\":[\"Arithmetic\"]}");
        Assert.Contains("Arithmetic", ignored);
        Assert.DoesNotContain("Boolean", ignored);
        Assert.Equal(ignored.Count, ignored.Distinct().Count());
    }

    [Fact]
    public void An_unknown_name_warns_and_is_dropped()
    {
        var warnings = new List<string>();
        var ignored = Ignore("{\"exclude\":[\"Nonsense\",\"String\"]}", warnings);
        Assert.Equal(["String"], ignored);
        Assert.Contains("Nonsense", Assert.Single(warnings));
    }

    [Fact]
    public void An_include_of_only_unknown_names_ignores_every_type_and_warns()
    {
        var warnings = new List<string>();
        Assert.Equal(MutatorSelection.KnownTypes.Count, Ignore("{\"include\":[\"Nonsense\"]}", warnings).Count);
        Assert.Equal(2, warnings.Count);
        Assert.Contains("no mutants will run", warnings[1]);
    }

    [Fact]
    public void Unreadable_json_warns()
    {
        var warnings = new List<string>();
        Assert.Empty(Ignore("{", warnings));
        Assert.Single(warnings);
    }

    [Fact]
    public void Arguments_write_ignore_mutations_into_the_config_file()
    {
        using var s = TempSolution.Fixture().File("src/Core/Calculator.cs", "class Calculator {}");
        var target = Resolution.Resolve(SolutionModel.Load(s.Root), "src/Core/Calculator.cs", null, []);
        var args = Resolution.Arguments(target, s.Root, Path.Combine(s.Root, "out"), ["String", "Linq"]);
        var json = JsonNode.Parse(File.ReadAllText(args[args.IndexOf("-f") + 1]))!;
        Assert.Equal(["String", "Linq"], json["stryker-config"]!["ignore-mutations"]!.AsArray().Select(n => (string?)n));
    }
}
