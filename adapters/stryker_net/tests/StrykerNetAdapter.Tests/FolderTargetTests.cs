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
}
