using Xunit;

namespace StrykerNetAdapter.Tests;

public class IgnoreRulesTests
{
    [Fact]
    public void A_missing_file_is_no_rules_and_no_warning()
    {
        using var s = new TempSolution();
        var rules = IgnoreRules.Read(s.Root);
        Assert.Empty(rules.Rules);
        Assert.Empty(rules.Warnings);
        Assert.False(rules.Malformed);
        Assert.Equal("none", IgnoreRules.Fingerprint(s.Root));
    }

    [Fact]
    public void Path_and_call_rules_are_read_with_their_file_index()
    {
        var rules = IgnoreRules.Parse("{\"rules\":[{\"path\":\"src/**/Gen*.cs\",\"reason\":\"generated\"},{\"call\":\"Audit.Log\",\"mutators\":[\"Arith*\"],\"reason\":\"audit\"}]}");
        Assert.Equal(2, rules.Rules.Count);
        Assert.Equal("src/**/Gen*.cs", rules.Rules[0].Path);
        Assert.Equal("mutation-ignore.json#0", rules.Rules[0].Source);
        Assert.Equal("Audit.Log", rules.Rules[1].Call);
        Assert.Equal(["Arithmetic"], rules.Rules[1].Mutators);
        Assert.Equal("audit", rules.Rules[1].Reason);
    }

    [Fact]
    public void A_rule_without_a_reason_is_rejected_with_a_warning_and_keeps_its_neighbours_indexes()
    {
        var rules = IgnoreRules.Parse("{\"rules\":[{\"path\":\"a.cs\"},{\"path\":\"b.cs\",\"reason\":\"r\"}]}");
        Assert.Equal(["mutation-ignore.json#1"], rules.Rules.Select(r => r.Source));
        Assert.Single(rules.Warnings, w => w.Contains("mutation-ignore.json#0") && w.Contains("reason"));
        Assert.False(rules.Malformed);
    }

    [Theory]
    [InlineData("{ nope")]
    [InlineData("[1]")]
    [InlineData("{\"rules\":5}")]
    public void A_malformed_file_applies_no_rule_and_warns_once(string text)
    {
        var rules = IgnoreRules.Parse(text);
        Assert.True(rules.Malformed);
        Assert.Empty(rules.Rules);
        Assert.Single(rules.Warnings);
    }

    [Fact]
    public void An_unknown_mutator_warns_and_the_rule_matches_nothing()
    {
        var rules = IgnoreRules.Parse("{\"rules\":[{\"path\":\"a.cs\",\"mutators\":[\"Nonsense\"],\"reason\":\"r\"}]}");
        Assert.Single(rules.Warnings, w => w.Contains("Nonsense"));
        Assert.True(rules.Rules[0].HasMutatorFilter);
        Assert.Empty(rules.Rules[0].Mutators);
    }

    [Fact]
    public void The_fingerprint_follows_the_file_content()
    {
        using var s = new TempSolution().File("mutation-ignore.json", "{\"rules\":[]}");
        var first = IgnoreRules.Fingerprint(s.Root);
        Assert.Matches("^[0-9a-f]{64}$", first);
        Assert.Equal(first, IgnoreRules.Fingerprint(s.Root));
        s.File("mutation-ignore.json", "{\"rules\":[ ]}");
        Assert.NotEqual(first, IgnoreRules.Fingerprint(s.Root));
    }
}
