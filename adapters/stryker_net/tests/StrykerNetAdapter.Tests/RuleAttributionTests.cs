using System.Text.Json.Nodes;
using Xunit;

namespace StrykerNetAdapter.Tests;

public class RuleAttributionTests
{
    private const string Source = "class C\n{\n    void Use(int a)\n    {\n        Audit.Log(a * 3 + 1);\n        if (a > 0) Audit.Log(a);\n        var s = \"Audit.Log(1 + 2)\"; // Audit.Log(3 + 4)\n    }\n}\n";

    private static JsonObject Mutant(string id, string status, string? reason, int line, int column, string name = "Arithmetic mutation")
    {
        var m = new JsonObject
        {
            ["id"] = id, ["mutatorName"] = name, ["status"] = status, ["replacement"] = "-",
            ["location"] = new JsonObject { ["start"] = new JsonObject { ["line"] = line, ["column"] = column }, ["end"] = new JsonObject { ["line"] = line, ["column"] = column + 1 } },
        };
        if (reason is not null) m["statusReason"] = reason;
        return m;
    }

    private static JsonObject Report(string file, string source, params JsonObject[] mutants) => new()
    {
        ["files"] = new JsonObject { [file] = new JsonObject { ["source"] = source, ["mutants"] = new JsonArray(mutants.Select(m => (JsonNode)m).ToArray()) } },
    };

    private static IgnoreRules Rules(params string[] rules) => IgnoreRules.Parse("{\"rules\":[" + string.Join(",", rules) + "]}");

    private static List<string> Apply(JsonObject report, IgnoreRules rules, JsonObject? user = null, string[]? targets = null, string folder = "src/Core", bool audit = false, bool narrowed = false)
    {
        var warnings = new List<string>();
        RuleAttribution.Apply(report, "/ws", targets ?? ["src/Core/Calculator.cs"], folder, rules, user, warnings.Add, audit, narrowed);
        return warnings;
    }

    private static string Key => System.IO.Path.GetFullPath("/ws/src/Core/Calculator.cs");

    private static JsonObject At(JsonObject report, string id) =>
        report["files"]!.AsObject().Single().Value!["mutants"]!.AsArray().Select(m => m!.AsObject()).Single(m => (string?)m["id"] == id);

    [Fact]
    public void A_path_rule_names_itself_on_the_mutants_the_mutate_filter_removed()
    {
        var report = Report(Key, Source, Mutant("1", "Ignored", RuleAttribution.MutateFilterReason, 5, 20));
        var warnings = Apply(report, Rules("{\"path\":\"src/Core/Calc*.cs\",\"reason\":\"generated\"}"));
        Assert.Equal("Ignored", (string?)At(report, "1")["status"]);
        Assert.Equal("generated (ignored by mutation-ignore.json#0)", (string?)At(report, "1")["statusReason"]);
        Assert.Empty(warnings);
    }

    [Fact]
    public void Globs_are_rebased_to_the_source_project_and_other_projects_rules_are_left_out()
    {
        var rules = Rules(
            "{\"path\":\"src/Core/**/Gen*.cs\",\"reason\":\"a\"}",
            "{\"path\":\"src/Other/x.cs\",\"reason\":\"b\"}",
            "{\"path\":\"**/Obj/*.cs\",\"reason\":\"c\"}",
            "{\"path\":\"src/Core/y.cs\",\"mutators\":[\"String\"],\"reason\":\"d\"}");
        Assert.Equal(["**/Gen*.cs", "**/Obj/*.cs"], RuleAttribution.ExcludeGlobs(rules, "src/Core"));
    }

    [Fact]
    public void A_user_negated_mutate_pattern_is_named_as_its_source()
    {
        var report = Report(Key, Source, Mutant("1", "Ignored", RuleAttribution.MutateFilterReason, 5, 20));
        var user = JsonNode.Parse("{\"mutate\":[\"!**/Calculator.cs\"]}")!.AsObject();
        var warnings = Apply(report, IgnoreRules.None, user);
        Assert.Equal("Removed by mutate filter (ignored by stryker-config.json mutate)", (string?)At(report, "1")["statusReason"]);
        Assert.Empty(warnings);
    }

    [Fact]
    public void A_mutate_filter_removal_matching_nothing_is_counted_in_one_warning()
    {
        var report = Report(Key, Source, Mutant("1", "Ignored", RuleAttribution.MutateFilterReason, 5, 20), Mutant("2", "Ignored", RuleAttribution.MutateFilterReason, 6, 20));
        var warnings = Apply(report, IgnoreRules.None);
        Assert.Equal("Removed by mutate filter", (string?)At(report, "1")["statusReason"]);
        Assert.Single(warnings, w => w.Contains("2 mutant(s)") && w.Contains("mutate filter"));
    }

    [Fact]
    public void A_call_rule_attributes_the_mutants_inside_the_call_and_not_the_if_around_it()
    {
        // line 5 column 22 is `*` in Audit.Log(a * 3 + 1); line 6 column 13 is `>` of the if condition
        var report = Report(Key, Source,
            Mutant("in", "Ignored", RuleAttribution.MethodFilterReason, 5, 22),
            Mutant("cond", "Survived", null, 6, 15));
        var warnings = Apply(report, Rules("{\"call\":\"Audit.Log\",\"reason\":\"audit\"}"));
        Assert.Equal("audit (ignored by mutation-ignore.json#0)", (string?)At(report, "in")["statusReason"]);
        Assert.Equal("Survived", (string?)At(report, "cond")["status"]);
        Assert.Empty(warnings);
    }

    [Fact]
    public void More_than_one_call_rule_marks_the_reason_approximate()
    {
        var report = Report(Key, Source, Mutant("in", "Ignored", RuleAttribution.MethodFilterReason, 5, 22));
        Apply(report, Rules("{\"call\":\"Audit.Log\",\"reason\":\"audit\"}", "{\"call\":\"Log\",\"reason\":\"logging\"}"));
        var reason = (string?)At(report, "in")["statusReason"];
        Assert.StartsWith("audit (ignored by mutation-ignore.json#0, approximate", reason);
        Assert.Contains("mutation-ignore.json#1", reason);
    }

    [Fact]
    public void The_heuristic_skips_strings_and_comments()
    {
        // line 7 holds Audit.Log inside a string and a comment: a mutant there is in no call
        var report = Report(Key, Source, Mutant("str", "Ignored", RuleAttribution.MethodFilterReason, 7, 30));
        var warnings = Apply(report, Rules("{\"call\":\"Audit.Log\",\"reason\":\"audit\"}"));
        Assert.Equal(RuleAttribution.MethodFilterReason, (string?)At(report, "str")["statusReason"]);
        Assert.Contains(warnings, w => w.Contains("method filter"));
    }

    [Fact]
    public void A_user_ignore_methods_entry_is_its_own_source_and_not_an_over_match()
    {
        var report = Report(Key, Source, Mutant("in", "Ignored", RuleAttribution.MethodFilterReason, 5, 22));
        var user = JsonNode.Parse("{\"ignore-methods\":[\"Audit.Log\"]}")!.AsObject();
        var warnings = Apply(report, IgnoreRules.None, user);
        Assert.Equal("Removed by method filter (ignored by stryker-config.json ignore-methods)", (string?)At(report, "in")["statusReason"]);
        Assert.Empty(warnings);
    }

    [Theory]
    [InlineData("Killed")]
    [InlineData("Survived")]
    [InlineData("NoCoverage")]
    [InlineData("Timeout")]
    [InlineData("CompileError")]
    [InlineData("RuntimeError")]
    public void A_mutator_filtered_rule_relabels_a_tested_mutant_with_its_status_in_the_reason(string status)
    {
        var report = Report(Key, Source, Mutant("1", status, null, 5, 22), Mutant("2", status, null, 5, 22, "Equality mutation"));
        var warnings = Apply(report, Rules("{\"path\":\"src/Core/Calculator.cs\",\"mutators\":[\"Arith*\"],\"reason\":\"noise\"}"));
        Assert.Equal("Ignored", (string?)At(report, "1")["status"]);
        Assert.Equal($"noise (ignored by mutation-ignore.json#0; tested: {status})", (string?)At(report, "1")["statusReason"]);
        Assert.Equal(status, (string?)At(report, "2")["status"]);
        Assert.Single(warnings, w => w.Contains("mutation-ignore.json#0") && w.Contains("1 mutant(s) were tested"));
    }

    [Fact]
    public void A_call_rule_with_mutators_is_never_an_ignore_methods_entry_but_relabels_after_testing()
    {
        var rules = Rules("{\"call\":\"Audit.Log\",\"mutators\":[\"Arithmetic\"],\"reason\":\"audit\"}");
        Assert.Empty(RuleAttribution.IgnoreMethods(rules));
        var report = Report(Key, Source, Mutant("in", "Killed", null, 5, 22));
        Apply(report, rules);
        Assert.Equal("Ignored", (string?)At(report, "in")["status"]);
        Assert.Contains("tested: Killed", (string?)At(report, "in")["statusReason"]);
    }

    [Theory]
    [InlineData("Killed", "ignore mutation-ignore.json#0 no longer needed", "noLongerNeeded")]
    [InlineData("Timeout", "ignore mutation-ignore.json#0 (timed out, not proven)", "inconclusive")]
    [InlineData("Survived", "ignore mutation-ignore.json#0 still needed", "stillNeeded")]
    [InlineData("NoCoverage", "ignore mutation-ignore.json#0 not reached by the selected tests", "uncovered")]
    [InlineData("CompileError", null, "inconclusive")]
    [InlineData("RuntimeError", null, "inconclusive")]
    public void An_audit_run_keeps_the_status_and_sets_the_reason_and_verdict(string status, string? label, string verdict)
    {
        var report = Report(Key, Source, Mutant("1", status, "orig", 5, 22));
        var warnings = Apply(report, Rules("{\"call\":\"Audit.Log\",\"reason\":\"audit\"}"), audit: true);
        Assert.Equal(status, (string?)At(report, "1")["status"]);
        Assert.Equal(label ?? "orig", (string?)At(report, "1")["statusReason"]);
        Assert.Equal(verdict, (string?)At(report, "1")["auditVerdict"]);
        Assert.Equal("mutation-ignore.json:call=Audit.Log", (string?)At(report, "1")["auditIgnore"]);
        Assert.Empty(warnings);
    }

    [Fact]
    public void An_Ignored_mutant_in_an_audit_run_is_inconclusive_with_one_warning()
    {
        var report = Report(Key, Source, Mutant("1", "Ignored", "x", 5, 22), Mutant("2", "Ignored", "x", 5, 23));
        var warnings = Apply(report, Rules("{\"call\":\"Audit.Log\",\"reason\":\"audit\"}"), audit: true);
        Assert.Equal("inconclusive", (string?)At(report, "1")["auditVerdict"]);
        Assert.Single(warnings, w => w.Contains("Ignored"));
    }

    [Fact]
    public void A_Pending_mutant_has_no_verdict()
    {
        var report = Report(Key, Source, Mutant("1", "Pending", null, 5, 22));
        Apply(report, Rules("{\"call\":\"Audit.Log\",\"reason\":\"audit\"}"), audit: true);
        Assert.Null(At(report, "1")["auditVerdict"]);
    }

    [Fact]
    public void Narrowed_tests_make_a_survivor_inconclusive_but_not_a_kill()
    {
        var report = Report(Key, Source, Mutant("s", "Survived", null, 5, 22), Mutant("k", "Killed", null, 5, 23));
        Apply(report, Rules("{\"call\":\"Audit.Log\",\"reason\":\"audit\"}"), audit: true, narrowed: true);
        Assert.Equal("inconclusive", (string?)At(report, "s")["auditVerdict"]);
        Assert.DoesNotContain("still needed", (string?)At(report, "s")["statusReason"] ?? "");
        Assert.Equal("noLongerNeeded", (string?)At(report, "k")["auditVerdict"]);
    }

    [Fact]
    public void A_rule_id_is_unchanged_when_a_rule_is_inserted_above_it()
    {
        var report = Report(Key, Source, Mutant("1", "Killed", null, 5, 22));
        Apply(report, Rules("{\"path\":\"src/Other/*.cs\",\"reason\":\"x\"}", "{\"path\":\"src/Core/Calculator.cs\",\"mutators\":[\"Arithmetic\"],\"reason\":\"noise\"}"), audit: true);
        Assert.Equal("mutation-ignore.json:path=src/Core/Calculator.cs mutators=Arithmetic", (string?)At(report, "1")["auditIgnore"]);
    }

    [Fact]
    public void A_rule_id_ignores_mutator_order()
    {
        var a = Rules("{\"path\":\"x\",\"mutators\":[\"Arithmetic\",\"Equality\"],\"reason\":\"r\"}").Rules.Single().AuditId;
        var b = Rules("{\"path\":\"x\",\"mutators\":[\"Equality\",\"Arithmetic\"],\"reason\":\"r\"}").Rules.Single().AuditId;
        Assert.Equal(a, b);
    }

    [Fact]
    public void A_normal_run_carries_no_verdict()
    {
        var report = Report(Key, Source, Mutant("1", "Killed", null, 5, 22));
        Apply(report, Rules("{\"call\":\"Audit.Log\",\"reason\":\"audit\"}"));
        Assert.Null(At(report, "1")["auditVerdict"]);
        Assert.Null(At(report, "1")["auditIgnore"]);
    }

    [Fact]
    public void An_audit_run_also_audits_mutator_filtered_rules_and_never_makes_a_mutant_Ignored()
    {
        var report = Report(Key, Source, Mutant("1", "Killed", null, 5, 22), Mutant("2", "Survived", null, 6, 15, "Equality mutation"));
        Apply(report, Rules("{\"path\":\"src/Core/Calculator.cs\",\"mutators\":[\"Arithmetic\"],\"reason\":\"noise\"}"), audit: true);
        Assert.Equal("Killed", (string?)At(report, "1")["status"]);
        Assert.Equal("ignore mutation-ignore.json#0 no longer needed", (string?)At(report, "1")["statusReason"]);
        Assert.Null((string?)At(report, "2")["statusReason"]);
    }

    [Fact]
    public void A_path_rule_matching_no_mutant_in_the_target_is_stale()
    {
        var report = Report(Key, Source, Mutant("1", "Killed", null, 5, 22));
        var warnings = Apply(report, Rules(
            "{\"path\":\"src/Core/Calculator.cs\",\"mutators\":[\"String\"],\"reason\":\"a\"}",
            "{\"path\":\"src/Elsewhere/*.cs\",\"reason\":\"c\"}"));
        Assert.Single(warnings, w => w.Contains("stale") && w.Contains("mutation-ignore.json#0"));
        Assert.DoesNotContain(warnings, w => w.Contains("#1"));
    }

    [Fact]
    public void A_call_rule_is_judged_only_when_a_target_calls_the_method()
    {
        // Calculator's source calls Audit.Log twice but the only mutant lies outside both calls; Nothing.Here is never called
        var report = Report(Key, Source, Mutant("1", "Killed", null, 3, 10));
        var warnings = Apply(report, Rules("{\"call\":\"Audit.Log\",\"reason\":\"b\"}", "{\"call\":\"Nothing.Here\",\"reason\":\"d\"}"));
        Assert.Single(warnings, w => w.Contains("stale") && w.Contains("mutation-ignore.json#0"));
        Assert.DoesNotContain(warnings, w => w.Contains("#1"));
    }

    [Fact]
    public void A_rule_that_matches_a_mutant_Stryker_tested_is_reported_as_not_applied()
    {
        var report = Report(Key, Source, Mutant("in", "Survived", null, 5, 22), Mutant("in2", "Killed", null, 5, 24));
        var warnings = Apply(report, Rules("{\"call\":\"Audit.Log\",\"reason\":\"audit\"}"));
        Assert.Equal("Survived", (string?)At(report, "in")["status"]);
        Assert.Single(warnings, w => w.Contains("mutation-ignore.json#0 matched 2 mutant(s) Stryker.NET did not ignore"));
        Assert.DoesNotContain(warnings, w => w.Contains("stale"));
    }

    [Fact]
    public void Without_adapter_ignore_methods_every_method_filter_removal_is_the_users_entry()
    {
        var report = Report(Key, Source, Mutant("x", "Ignored", RuleAttribution.MethodFilterReason, 3, 5));
        var warnings = Apply(report, IgnoreRules.None);
        Assert.Equal("Removed by method filter (ignored by stryker-config.json ignore-methods)", (string?)At(report, "x")["statusReason"]);
        Assert.Empty(warnings);
    }

    [Fact]
    public void Globs_with_a_wildcard_in_the_project_folder_are_rebased()
    {
        var rules = Rules("{\"path\":\"src/*/Gen/*.cs\",\"reason\":\"a\"}", "{\"path\":\"lib/*/x.cs\",\"reason\":\"b\"}");
        Assert.Equal(["Gen/*.cs"], RuleAttribution.ExcludeGlobs(rules, "src/Core"));
    }

    [Fact]
    public void A_path_rule_on_a_target_with_no_mutants_is_stale_even_when_the_report_lacks_the_file()
    {
        var report = new JsonObject { ["files"] = new JsonObject() };
        var warnings = Apply(report, Rules("{\"path\":\"src/Core/Calculator.cs\",\"reason\":\"none\"}"));
        Assert.Single(warnings, w => w.Contains("stale") && w.Contains("mutation-ignore.json#0"));
    }

    [Fact]
    public void A_rule_whose_mutants_mutator_selection_removed_is_not_stale()
    {
        var report = Report(Key, Source, Mutant("1", "Ignored", Mapping.MutationTypeFilterReason, 5, 22));
        var warnings = Apply(report, Rules("{\"call\":\"Audit.Log\",\"reason\":\"audit\"}"));
        Assert.Empty(warnings);
        Assert.Equal(Mapping.MutationTypeFilterReason, (string?)At(report, "1")["statusReason"]);
    }

    [Fact]
    public void Mutants_no_rule_covers_keep_their_statuses()
    {
        var report = Report(Key, Source, Mutant("1", "Survived", null, 6, 15), Mutant("2", "NoCoverage", null, 6, 15), Mutant("3", "Ignored", "Removed by since filter", 6, 15));
        Apply(report, Rules("{\"call\":\"Audit.Log\",\"reason\":\"audit\"}"));
        Assert.Equal(["Survived", "NoCoverage", "Ignored"], new[] { "1", "2", "3" }.Select(id => (string?)At(report, id)["status"]));
        Assert.Equal("Removed by since filter", (string?)At(report, "3")["statusReason"]);
    }

    [Fact]
    public void Files_outside_the_target_are_not_touched()
    {
        var report = Report(System.IO.Path.GetFullPath("/ws/src/Core/Other.cs"), Source, Mutant("1", "Killed", null, 5, 22));
        var warnings = Apply(report, Rules("{\"path\":\"src/Core/*.cs\",\"mutators\":[\"Arithmetic\"],\"reason\":\"a\"}"));
        Assert.Equal("Killed", (string?)At(report, "1")["status"]);
        Assert.DoesNotContain(warnings, w => w.Contains("tested"));
    }

    [Fact]
    public void Display_names_map_to_type_tokens_and_unknown_names_map_to_nothing()
    {
        Assert.Equal("Equality", MutatorTypes.Of("Equality mutation"));
        Assert.Equal("Conditional", MutatorTypes.Of("Conditional (true) mutation"));
        Assert.Equal("Assignment", MutatorTypes.Of("AddAssignmentExpression to SubtractAssignmentExpression mutation"));
        Assert.Null(MutatorTypes.Of("Something new mutation"));
        Assert.Null(MutatorTypes.Of(null));
    }
}

public class CallMatcherTests
{
    private static IReadOnlyList<CallSite> Calls(string text) => CallMatcher.Calls(CallMatcher.Mask(text));

    [Fact]
    public void Mask_blanks_strings_chars_and_comments_keeping_offsets()
    {
        const string text = "a(\"x(\"); // b(\n/* c( */ d('(');\n@\"e(\" + $\"f({1})\" + \"\"\"g(\"\"\";";
        var masked = CallMatcher.Mask(text);
        Assert.Equal(text.Length, masked.Length);
        Assert.Equal(["a", "d"], Calls(text).Select(c => c.Method));
    }

    [Fact]
    public void Receivers_generics_and_nesting_are_read()
    {
        var calls = Calls("x.Audit.Log<int>(Foo(1));");
        Assert.Equal(["Log", "Foo"], calls.Select(c => c.Method));
        Assert.Equal("x.Audit", calls[0].Receiver);
        Assert.Equal("", calls[1].Receiver);
        Assert.True(calls[0].Start < calls[1].Start && calls[1].End < calls[0].End);
    }

    [Fact]
    public void Keywords_and_constructors_are_not_calls()
    {
        Assert.Equal(["Real"], Calls("if (x) { var a = new Audit(1); while (y) Real(); }").Select(c => c.Method));
    }

    [Theory]
    [InlineData("Audit.Log", "Audit", "Log", true)]
    [InlineData("Audit.Log", "audit", "log", true)]
    [InlineData("Audit.Log", "ns.Audit", "Log", true)]
    [InlineData("Audit.Log", "", "Log", false)]
    [InlineData("Audit.Log", "Other", "Log", false)]
    [InlineData("Log", "", "Log", true)]
    [InlineData("Log", "Any", "Log", true)]
    [InlineData("*Log*", "Console", "WriteLog", true)]
    [InlineData("Console.Write*", "Console", "WriteLine", true)]
    public void A_rules_call_matches_by_target_and_method(string rule, string receiver, string method, bool expected) =>
        Assert.Equal(expected, CallMatcher.Matches(rule, new CallSite(0, 1, receiver, method)));

    [Theory]
    [InlineData("Lo?", "", "Log", false)]
    [InlineData("Audit.*", "a.Audit", "Log", true)]
    [InlineData("*.Log", "x.Audit", "Log", true)]
    [InlineData("*", "x.y", "Log", true)]
    [InlineData("a.b.Log", "x.a.b", "Log", true)]
    [InlineData("a.b.Log", "b", "Log", false)]
    public void Matching_mirrors_strykers_ignore_methods(string rule, string receiver, string method, bool expected) =>
        Assert.Equal(expected, CallMatcher.Matches(rule, new CallSite(0, 1, receiver, method)));

    [Fact]
    public void A_null_conditional_call_has_no_receiver_so_a_qualified_rule_never_matches_it()
    {
        var site = Calls("x = a?.Log(1);").Single(c => c.Method == "Log");
        Assert.Equal("", site.Receiver);
        Assert.False(CallMatcher.Matches("Audit.Log", site));
        Assert.True(CallMatcher.Matches("Log", site));
    }

    [Fact]
    public void Offsets_follow_one_based_lines_and_columns()
    {
        Assert.Equal(0, CallMatcher.Offset("ab\ncd", 1, 1));
        Assert.Equal(4, CallMatcher.Offset("ab\ncd", 2, 2));
    }
}
