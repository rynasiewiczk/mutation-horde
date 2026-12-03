using System.Text.Json.Nodes;
using Xunit;

namespace StrykerNetAdapter.Tests;

/// <summary>A folder target (the Explorer's folder run) maps every file below it and mutates the right glob.</summary>
public sealed class FolderTargetTests
{
    [Theory]
    [InlineData("src/Shop", "src/Shop/Pricing.cs", true)]
    [InlineData("src/Shop", "src/Shop/Nested/Deep/Tax.cs", true)]
    [InlineData("src/Shop/Pricing.cs", "src/Shop/Pricing.cs", true)]
    [InlineData("src/Shop", "src/Shopper/Pricing.cs", false)]
    [InlineData("src/Shop/Nested", "src/Shop/Pricing.cs", false)]
    public void InTargets_matches_the_file_or_a_folder_above_it(string target, string file, bool expected) =>
        Assert.Equal(expected, Mapping.InTargets([target], file));

    [Fact]
    public void Map_keeps_every_file_under_a_folder_target_under_its_own_path()
    {
        var stryker = new JsonObject
        {
            ["files"] = new JsonObject
            {
                ["src/Shop/Pricing.cs"] = new JsonObject { ["mutants"] = new JsonArray(new JsonObject { ["id"] = "1", ["status"] = "Killed" }) },
                ["src/Other/Skip.cs"] = new JsonObject { ["mutants"] = new JsonArray(new JsonObject { ["id"] = "2", ["status"] = "Killed" }) },
            },
        };
        var root = Path.GetFullPath(".");
        var mapped = Mapping.Map(stryker, root, ["src/Shop"], filtered: false, warn: _ => { });
        Assert.Equal(["src/Shop/Pricing.cs"], mapped["files"]!.AsObject().Select(f => f.Key).ToList());
    }

    private static ProjectInfo Project(string path) => new(path, ProjectLanguage.CSharp, [], [], false, false, []);

    [Theory]
    [InlineData("src/Shop/Pricing.cs", "Pricing.cs")]
    [InlineData("src/Shop/Nested", "Nested/**/*.cs")]
    [InlineData("src/Shop/Nested/", "Nested/**/*.cs")]
    [InlineData("src/Shop", "**/*.cs")]
    [InlineData("src", "**/*.cs")]
    [InlineData("src/Shop/**/*.cs", "**/*.cs")]
    public void The_mutate_glob_covers_a_folder_target_and_leaves_a_file_target_alone(string target, string expected) =>
        Assert.Equal(expected, Run.MutateGlob(Project("src/Shop/Shop.csproj"), target));

    [Fact]
    public void Map_keys_a_folder_target_file_by_the_report_path_and_an_exact_target_by_the_target()
    {
        var stryker = new JsonObject
        {
            ["files"] = new JsonObject
            {
                [Path.GetFullPath("src/Shop/Pricing.cs")] = new JsonObject { ["mutants"] = new JsonArray() },
            },
        };
        var mapped = Mapping.Map(stryker, Path.GetFullPath("."), ["src/Shop"], filtered: false, warn: _ => { });
        Assert.Equal(["src/Shop/Pricing.cs"], mapped["files"]!.AsObject().Select(f => f.Key).ToList());
    }

    [Fact]
    public void A_folder_equal_to_the_project_folder_resolves_to_that_project()
    {
        using var s = TempSolution.Fixture();
        var t = Resolution.Resolve(SolutionModel.Load(s.Root), "src/Core", null, []);
        Assert.Equal("src/Core/Core.csproj", t.Source.Path);
    }

    [Fact]
    public void A_path_rule_ignores_a_mutant_in_a_file_under_a_folder_target()
    {
        const string source = "class C { int F(int a) => a * 3; }\n";
        var mutant = new JsonObject
        {
            ["id"] = "1", ["mutatorName"] = "Arithmetic mutation", ["status"] = "Ignored", ["replacement"] = "/",
            ["statusReason"] = RuleAttribution.MutateFilterReason,
            ["location"] = new JsonObject { ["start"] = new JsonObject { ["line"] = 1, ["column"] = 30 }, ["end"] = new JsonObject { ["line"] = 1, ["column"] = 31 } },
        };
        var report = new JsonObject
        {
            ["files"] = new JsonObject
            {
                [Path.GetFullPath("/ws/src/Core/Calculator.cs")] = new JsonObject { ["source"] = source, ["mutants"] = new JsonArray(mutant) },
            },
        };
        var rules = IgnoreRules.Parse("{\"rules\":[{\"path\":\"src/Core/Calc*.cs\",\"reason\":\"generated\"}]}");
        var warnings = new List<string>();
        RuleAttribution.Apply(report, "/ws", ["src/Core"], "src/Core", rules, null, warnings.Add, false, false);
        Assert.Equal("generated (ignored by mutation-ignore.json#0)", (string?)mutant["statusReason"]);
        Assert.DoesNotContain(warnings, w => w.Contains("matched no"));
    }

    [Fact]
    public void A_comment_ignore_applies_to_a_file_under_a_folder_target()
    {
        const string source = "class B\n{\n    // Stryker disable once Arithmetic : trivial\n    int Add(int a, int b) => a + b;\n}\n";
        var mutant = new JsonObject
        {
            ["id"] = "1", ["mutatorName"] = "Arithmetic mutation", ["status"] = "Ignored", ["statusReason"] = "trivial",
            ["location"] = new JsonObject { ["start"] = new JsonObject { ["line"] = 4, ["column"] = 30 }, ["end"] = new JsonObject { ["line"] = 4, ["column"] = 31 } },
        };
        var report = new JsonObject
        {
            ["files"] = new JsonObject { [Path.GetFullPath("/ws/src/B.cs")] = new JsonObject { ["source"] = source, ["mutants"] = new JsonArray(mutant) } },
        };
        Assert.Equal(1, CommentIgnores.Apply(report, "/ws", ["src"], _ => { }));
        Assert.Equal("trivial (ignored by src/B.cs:3)", (string?)mutant["statusReason"]);
    }
}
