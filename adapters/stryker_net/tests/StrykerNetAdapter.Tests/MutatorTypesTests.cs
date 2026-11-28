using System.Text.Json.Nodes;
using Xunit;

namespace StrykerNetAdapter.Tests;

public class MutatorTypesTests
{
    private static JsonArray Cases()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir is not null && !File.Exists(Path.Combine(dir.FullName, "mutator_type_cases.json"))) dir = dir.Parent;
        return JsonNode.Parse(File.ReadAllText(Path.Combine(dir!.FullName, "mutator_type_cases.json")))!.AsArray();
    }

    public static IEnumerable<object[]> Names() => Cases().Select(c => new object[] { (string)c!["name"]! });

    [Theory]
    [MemberData(nameof(Names))]
    public void Every_shared_display_name_maps_to_its_type(string name)
    {
        var expected = Cases().Single(c => (string)c!["name"]! == name)!["type"];
        Assert.Equal((string?)expected, MutatorTypes.Of(name));
    }

    [Fact]
    public void Every_type_the_table_yields_is_a_known_ignore_mutations_type()
    {
        var yielded = Cases().Select(c => (string?)c!["type"]).OfType<string>().Distinct();
        Assert.All(yielded, t => Assert.Contains(t, MutatorSelection.KnownTypes));
    }
}
