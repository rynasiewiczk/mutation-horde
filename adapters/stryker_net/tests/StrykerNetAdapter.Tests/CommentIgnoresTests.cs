using System.Text.Json.Nodes;
using Xunit;

namespace StrykerNetAdapter.Tests;

public class CommentIgnoresTests
{
    // line 1-based; columns point at the operator
    private const string Source =
        "class B\n" +                                                                      // 1
        "{\n" +                                                                            // 2
        "    // Stryker disable once Arithmetic : trivial\n" +                             // 3
        "    int Add(int a, int b) => a + b;\n" +                                          // 4
        "\n" +                                                                             // 5
        "    // Stryker disable Equality,Conditional\n" +                                  // 6
        "    int Clamp(int x, int max) => x > max ? max : x;\n" +                          // 7
        "    // Stryker restore Equality,Conditional\n" +                                  // 8
        "    int Sub(int a, int b) => a - b;\n" +                                          // 9
        "    // Stryker disable once all : unused\n" +                                     // 10
        "    int Never() => 1;\n" +                                                        // 11
        "    string S = \"// Stryker disable once all\";\n" +                              // 12
        "    // mutation-ignore next-line : nope\n" +                                      // 13
        "    int Z(int a) => a * 2;\n" +                                                   // 14
        "}\n";

    private static JsonObject Mutant(string id, string status, string? reason, int line, int column, string name) => new()
    {
        ["id"] = id, ["mutatorName"] = name, ["status"] = status, ["statusReason"] = reason,
        ["location"] = new JsonObject { ["start"] = new JsonObject { ["line"] = line, ["column"] = column }, ["end"] = new JsonObject { ["line"] = line, ["column"] = column + 1 } },
    };

    private static JsonObject Report(params JsonObject[] mutants) => new()
    {
        ["files"] = new JsonObject
        {
            [System.IO.Path.GetFullPath("/ws/src/B.cs")] = new JsonObject { ["source"] = Source, ["mutants"] = new JsonArray(mutants.Select(m => (JsonNode)m).ToArray()) },
        },
    };

    private static JsonObject At(JsonObject r, string id) =>
        r["files"]!.AsObject().Single().Value!["mutants"]!.AsArray().Select(m => m!.AsObject()).Single(m => (string?)m["id"] == id);

    private static (int Ignored, List<string> Warnings) Run(JsonObject report)
    {
        var warnings = new List<string>();
        var n = CommentIgnores.Apply(report, "/ws", ["src/B.cs"], warnings.Add);
        return (n, warnings);
    }

    private const string Via = "Ignored via code comment.";

    [Fact]
    public void Once_attributes_to_its_comment_line_and_keeps_strykers_reason()
    {
        var report = Report(Mutant("1", "Ignored", "trivial", 4, 30, "Arithmetic mutation"));
        var (n, warnings) = Run(report);
        Assert.Equal(1, n);
        Assert.Equal("trivial (ignored by src/B.cs:3)", (string?)At(report, "1")["statusReason"]);
        Assert.DoesNotContain(warnings, w => w.Contains("src/B.cs:3"));
    }

    [Fact]
    public void A_disable_block_attributes_to_its_opening_line_for_a_list_of_types()
    {
        var report = Report(
            Mutant("eq", "Ignored", Via, 7, 36, "Equality mutation"),
            Mutant("cond", "Ignored", Via, 7, 42, "Conditional (true) mutation"));
        var (n, _) = Run(report);
        Assert.Equal(2, n);
        Assert.Equal($"{Via} (ignored by src/B.cs:6)", (string?)At(report, "eq")["statusReason"]);
        Assert.Equal($"{Via} (ignored by src/B.cs:6)", (string?)At(report, "cond")["statusReason"]);
    }

    [Fact]
    public void After_a_restore_the_block_no_longer_applies()
    {
        var report = Report(Mutant("1", "NoCoverage", "Not covered by any test.", 9, 30, "Arithmetic mutation"));
        var (n, _) = Run(report);
        Assert.Equal(0, n);
        Assert.Equal("NoCoverage", (string?)At(report, "1")["status"]);
        Assert.Equal("Not covered by any test.", (string?)At(report, "1")["statusReason"]);
    }

    [Fact]
    public void An_all_comment_covers_a_mutator_the_adapter_does_not_know()
    {
        var report = Report(Mutant("1", "Ignored", Via, 11, 18, "Something new mutation"));
        Run(report);
        Assert.Equal($"{Via} (ignored by src/B.cs:10)", (string?)At(report, "1")["statusReason"]);
    }

    [Fact]
    public void A_comment_that_matched_no_mutant_is_stale_and_one_in_a_string_literal_is_not_a_comment()
    {
        var report = Report(Mutant("1", "Ignored", "trivial", 4, 30, "Arithmetic mutation"), Mutant("2", "Ignored", Via, 7, 36, "Equality mutation"));
        var (_, warnings) = Run(report);
        Assert.Single(warnings, w => w.Contains("stale") && w.Contains("src/B.cs:10"));
        Assert.DoesNotContain(warnings, w => w.Contains("src/B.cs:12"));
        Assert.DoesNotContain(warnings, w => w.Contains("src/B.cs:3") || w.Contains("src/B.cs:6"));
    }

    [Fact]
    public void A_mutation_ignore_comment_in_csharp_warns_once_that_stryker_does_not_read_it()
    {
        var (_, warnings) = Run(Report());
        Assert.Single(warnings, w => w.Contains("does not read") && w.Contains("src/B.cs:13"));
    }

    [Fact]
    public void Mutants_Stryker_removed_by_a_filter_are_not_attributed_to_a_comment()
    {
        var report = Report(Mutant("1", "Ignored", "Removed by method filter", 4, 30, "Arithmetic mutation"));
        var (n, _) = Run(report);
        Assert.Equal(0, n);
        Assert.Equal("Removed by method filter", (string?)At(report, "1")["statusReason"]);
    }

    [Fact]
    public void A_comment_after_code_on_the_same_line_is_not_honoured_and_is_reported()
    {
        var source = string.Join("\n", "class C", "{", "    int F(int a) => a - 1; // Stryker disable once Arithmetic : x", "    int G(int a) => a - 1;", "}", "");
        var report = new JsonObject
        {
            ["files"] = new JsonObject
            {
                [System.IO.Path.GetFullPath("/ws/src/B.cs")] = new JsonObject
                {
                    ["source"] = source,
                    ["mutants"] = new JsonArray(Mutant("1", "NoCoverage", "Not covered by any test.", 4, 24, "Arithmetic mutation")),
                },
            },
        };
        var warnings = new List<string>();
        Assert.Equal(0, CommentIgnores.Apply(report, "/ws", ["src/B.cs"], warnings.Add));
        Assert.Single(warnings, w => w.Contains("src/B.cs:3") && w.Contains("same line"));
    }

    [Fact]
    public void A_comment_whose_mutants_Stryker_still_tested_is_stale()
    {
        var report = Report(Mutant("1", "Survived", null, 4, 30, "Arithmetic mutation"));
        var (n, warnings) = Run(report);
        Assert.Equal(0, n);
        Assert.Single(warnings, w => w.Contains("stale") && w.Contains("src/B.cs:3"));
    }

    [Fact]
    public void Staleness_is_scanned_within_the_target_only()
    {
        var report = Report();
        var warnings = new List<string>();
        CommentIgnores.Apply(report, "/ws", ["src/Other.cs"], warnings.Add);
        Assert.Empty(warnings);
    }

    [Theory]
    [InlineData("Arithmetic mutation", "Arithmetic")]
    [InlineData("Equality mutation", "Equality")]
    [InlineData("Conditional (true) mutation", "Conditional")]
    [InlineData("Conditional (false) mutation", "Conditional")]
    [InlineData("Block removal mutation", "Block")]
    [InlineData("Statement mutation", "Statement")]
    public void The_comment_the_ignore_action_writes_is_read_back_and_never_stale(string mutatorName, string type)
    {
        var source = string.Join("\n", "class C", "{", $"    // Stryker disable once {type} : reason", "    int F(int a) => a + 1;", "}", "");
        var report = new JsonObject
        {
            ["files"] = new JsonObject
            {
                [System.IO.Path.GetFullPath("/ws/src/B.cs")] = new JsonObject
                {
                    ["source"] = source,
                    ["mutants"] = new JsonArray(Mutant("1", "Ignored", "reason", 4, 22, mutatorName)),
                },
            },
        };
        var warnings = new List<string>();
        Assert.Equal(1, CommentIgnores.Apply(report, "/ws", ["src/B.cs"], warnings.Add));
        Assert.Empty(warnings);
        Assert.Equal(type, MutatorTypes.Of(mutatorName));
    }
}
