using System.Text.Json.Nodes;
using Xunit;

namespace StrykerNetAdapter.Tests;

public class ConfigMergeTests
{
    private static JsonObject Merge(string? userJson, List<string>? warnings = null, JsonObject? generated = null)
    {
        var settings = generated ?? new JsonObject();
        var user = userJson is null ? null : ConfigMerge.Parse(userJson, "stryker-config.json");
        ConfigMerge.Apply(settings, user, (warnings ?? []).Add);
        return settings;
    }

    private static string[] Strings(JsonNode? array) => array!.AsArray().Select(n => (string)n!).ToArray();

    [Fact]
    public void No_user_file_leaves_only_the_break_threshold_and_never_a_baseline_section()
    {
        var settings = Merge(null);
        Assert.Equal(0, (int)settings["thresholds"]!["break"]!);
        Assert.Equal(["thresholds"], settings.Select(p => p.Key).ToArray());
    }

    [Theory]
    [InlineData("additional-timeout", "5000")]
    [InlineData("mutation-level", "\"Advanced\"")]
    [InlineData("coverage-analysis", "\"perTest\"")]
    [InlineData("disable-bail", "true")]
    [InlineData("configuration", "\"Release\"")]
    public void Each_allowlisted_scalar_key_is_kept(string key, string value)
    {
        var warnings = new List<string>();
        var settings = Merge($"{{\"stryker-config\":{{\"{key}\":{value}}}}}", warnings);
        Assert.Equal(JsonNode.Parse(value)!.ToJsonString(), settings[key]!.ToJsonString());
        Assert.Empty(warnings);
    }

    [Fact]
    public void A_user_baseline_section_never_reaches_the_generated_file()
    {
        var warnings = new List<string>();
        var settings = Merge("{\"stryker-config\":{\"baseline\":{\"enabled\":true,\"fallback-version\":\"main\",\"provider\":\"Disk\",\"s3-bucket-name\":\"b\"}}}", warnings);
        Assert.Null(settings["baseline"]);
        foreach (var key in new[] { "enabled", "fallback-version", "provider", "s3-bucket-name" }.Where(k => k != "provider"))
            Assert.Single(warnings, w => w.Contains($"'baseline.{key}'"));
    }

    [Fact]
    public void The_solution_key_is_dropped_with_a_warning_because_runs_use_project_mode()
    {
        var warnings = new List<string>();
        var settings = Merge("{\"stryker-config\":{\"solution\":\"X.sln\"}}", warnings);
        Assert.Null(settings["solution"]);
        Assert.Single(warnings, w => w.Contains("'solution'"));
    }

    [Theory]
    [InlineData("{\"test-case-filter\":5}", "test-case-filter")]
    [InlineData("{\"mutate\":[1]}", "mutate")]
    [InlineData("{\"ignore-methods\":\"Log\"}", "ignore-methods")]
    [InlineData("{\"ignore-mutations\":[null]}", "ignore-mutations")]
    [InlineData("{\"baseline\":{\"provider\":3}}", "baseline.provider")]
    public void A_value_of_the_wrong_type_is_an_adapter_error_naming_the_key(string json, string key)
    {
        var e = Assert.Throws<AdapterException>(() => Merge("{\"stryker-config\":" + json + "}"));
        Assert.Contains($"'{key}'", e.Message);
    }

    [Fact]
    public void A_bare_object_without_the_stryker_config_wrapper_is_read_too()
    {
        Assert.Equal("Release", (string?)Merge("{\"configuration\":\"Release\"}")["configuration"]);
    }

    [Fact]
    public void Other_keys_are_dropped_with_one_warning_each_naming_them()
    {
        var warnings = new List<string>();
        var settings = Merge("{\"stryker-config\":{\"concurrency\":9,\"thresholds\":{\"high\":90,\"low\":70},\"reporters\":[\"html\"],\"since\":true,\"with-baseline\":\"main\",\"open-report\":\"html\",\"project-name\":\"x\"}}", warnings);
        Assert.Null(settings["concurrency"]);
        Assert.Null(settings["reporters"]);
        Assert.Null(settings["since"]);
        Assert.Null(settings["with-baseline"]);
        Assert.Null(settings["open-report"]);
        Assert.Null(settings["project-name"]);
        Assert.Null(settings["thresholds"]!["high"]);
        string[] named = ["concurrency", "thresholds.high", "thresholds.low", "reporters", "since", "with-baseline", "open-report", "project-name"];
        foreach (var key in named) Assert.Single(warnings, w => w.Contains($"'{key}'"));
        Assert.Equal(named.Length, warnings.Count);
    }

    [Fact]
    public void A_user_break_threshold_never_reaches_the_generated_file()
    {
        var warnings = new List<string>();
        var settings = Merge("{\"stryker-config\":{\"thresholds\":{\"break\":80}}}", warnings);
        Assert.Equal(0, (int)settings["thresholds"]!["break"]!);
        Assert.Single(warnings, w => w.Contains("'thresholds.break'"));
    }

    [Fact]
    public void Ignore_lists_are_unioned_with_the_adapters_and_duplicates_written_once()
    {
        var generated = new JsonObject { ["ignore-mutations"] = new JsonArray("String", "Linq") };
        var settings = Merge("{\"stryker-config\":{\"ignore-mutations\":[\"Linq\",\"Math\"],\"ignore-methods\":[\"*Log*\",\"*Log*\",\"Console.Write*\"]}}", generated: generated);
        Assert.Equal(["String", "Linq", "Math"], Strings(settings["ignore-mutations"]));
        Assert.Equal(["*Log*", "Console.Write*"], Strings(settings["ignore-methods"]));
    }

    [Fact]
    public void A_user_dashboard_url_is_an_adapter_error()
    {
        var e = Assert.Throws<AdapterException>(() => Merge("{\"stryker-config\":{\"dashboard-url\":\"https://example.test\"}}"));
        Assert.Contains("dashboard-url", e.Message);
    }

    [Fact]
    public void A_baseline_provider_other_than_disk_is_an_adapter_error()
    {
        var e = Assert.Throws<AdapterException>(() => Merge("{\"stryker-config\":{\"baseline\":{\"provider\":\"AzureFileStorage\"}}}"));
        Assert.Contains("AzureFileStorage", e.Message);
    }

    [Fact]
    public void A_baseline_azure_fileshare_url_is_dropped_with_a_warning()
    {
        var warnings = new List<string>();
        var settings = Merge("{\"stryker-config\":{\"baseline\":{\"azure-fileshare-url\":\"https://x.test\"}}}", warnings);
        Assert.Null(settings["baseline"]);
        Assert.Single(warnings, w => w.Contains("'baseline.azure-fileshare-url'"));
    }

    [Fact]
    public void A_malformed_user_file_is_an_adapter_error_naming_the_file()
    {
        var e = Assert.Throws<AdapterException>(() => Merge("{ not json"));
        Assert.Contains("stryker-config.json", e.Message);
    }

    [Fact]
    public void A_user_file_that_is_not_an_object_is_an_adapter_error()
    {
        Assert.Throws<AdapterException>(() => Merge("[1]"));
    }

    [Fact]
    public void ReadUser_returns_null_without_a_file_and_rejects_yaml()
    {
        using var s = new TempSolution();
        Assert.Null(ConfigMerge.ReadUser(s.Root));
        s.File("stryker-config.yml", "stryker-config:\n  concurrency: 1\n");
        Assert.Contains("yml", Assert.Throws<AdapterException>(() => ConfigMerge.ReadUser(s.Root)).Message);
    }

    [Fact]
    public void ReadUser_reads_the_json_file_in_the_working_directory()
    {
        using var s = new TempSolution().File("stryker-config.json", "{\"stryker-config\":{\"configuration\":\"Release\"}}");
        Assert.Equal("Release", (string?)ConfigMerge.ReadUser(s.Root)!["configuration"]);
    }

    [Fact]
    public void The_user_test_case_filter_is_combined_with_the_adapters()
    {
        var generated = new JsonObject { ["test-case-filter"] = "FullyQualifiedName~A" };
        var settings = Merge("{\"stryker-config\":{\"test-case-filter\":\"Category=Fast\"}}", generated: generated);
        Assert.Equal("(Category=Fast)&(FullyQualifiedName~A)", (string?)settings["test-case-filter"]);
    }

    [Theory]
    [InlineData("")]
    [InlineData("   ")]
    public void An_empty_user_test_case_filter_leaves_the_adapters_alone(string user)
    {
        var generated = new JsonObject { ["test-case-filter"] = "FullyQualifiedName~A" };
        var settings = Merge($"{{\"stryker-config\":{{\"test-case-filter\":\"{user}\"}}}}", generated: generated);
        Assert.Equal("FullyQualifiedName~A", (string?)settings["test-case-filter"]);
    }

    [Fact]
    public void A_user_test_case_filter_alone_is_kept_when_the_adapter_has_none()
    {
        Assert.Equal("Category=Fast", (string?)Merge("{\"stryker-config\":{\"test-case-filter\":\"Category=Fast\"}}")["test-case-filter"]);
    }

    [Fact]
    public void Only_the_negated_mutate_patterns_are_taken_and_never_written_to_the_settings()
    {
        var warnings = new List<string>();
        var user = ConfigMerge.Parse("{\"stryker-config\":{\"mutate\":[\"**/*.cs\",\"!**/Generated/**\",\"!Legacy/*.cs\"]}}", "stryker-config.json");
        var settings = new JsonObject();
        ConfigMerge.Apply(settings, user, warnings.Add);
        Assert.Null(settings["mutate"]);
        Assert.Equal(["!**/Generated/**", "!Legacy/*.cs"], ConfigMerge.ExcludePatterns(user));
        Assert.Single(warnings, w => w.Contains("'mutate'"));
    }

    [Fact]
    public void No_user_file_has_no_exclude_patterns()
    {
        Assert.Empty(ConfigMerge.ExcludePatterns(null));
    }
}
