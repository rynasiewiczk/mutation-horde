using System.Text.Json.Nodes;
using Xunit;

namespace StrykerNetAdapter.Tests;

public class DescribeTests
{
    private static JsonObject Describe(TempSolution solution, IProcessRunner runner, string? tfm = null) =>
        StrykerNetAdapter.Describe.Build(solution.Root, tfm, runner);

    [Fact]
    public void Reports_adapter_tool_and_sdk_versions()
    {
        using var solution = TempSolution.Fixture();
        var json = Describe(solution, FakeRunner.WithStryker());
        Assert.Equal("stryker-net", (string?)json["adapter"]!["id"]);
        Assert.Equal("1.0.0", (string?)json["adapter"]!["version"]);
        Assert.Equal("dotnet-stryker", (string?)json["tool"]!["name"]);
        Assert.Equal("5.0.0", (string?)json["tool"]!["version"]);
        Assert.Equal("dotnet", (string?)json["sdk"]!["name"]);
        Assert.Equal("10.0.102", (string?)json["sdk"]!["version"]);
        var mutators = json["mutators"]!.AsArray().Select(n => (string)n!).ToList();
        Assert.Equal(mutators.Order(StringComparer.Ordinal).Distinct().ToList(), mutators);
        Assert.Superset(new HashSet<string> { "Arithmetic", "Equality", "Block", "Conditional", "Regex", "Assignment", "Update", "Unary", "Bitwise", "Boolean" }, mutators.ToHashSet());
        Assert.Equal(MutatorTypes.All, mutators);
    }

    [Fact]
    public void A_local_tool_wins_over_a_global_one()
    {
        using var solution = TempSolution.Fixture();
        Assert.Equal("5.0.0", (string?)Describe(solution, FakeRunner.WithStryker(local: "5.0.0", global: "4.4.0"))["tool"]!["version"]);
    }

    [Fact]
    public void A_global_tool_is_used_when_no_local_one_exists()
    {
        using var solution = TempSolution.Fixture();
        var runner = FakeRunner.WithStryker(local: null, global: "5.1.2");
        Assert.Equal("5.1.2", (string?)Describe(solution, runner)["tool"]!["version"]);
        Assert.Equal(["dotnet tool list --local", "dotnet tool list -g"], runner.Calls.Where(c => c.Contains("tool list")));
    }

    [Fact]
    public void Missing_dotnet_stryker_is_a_clear_error()
    {
        using var solution = TempSolution.Fixture();
        var error = Assert.Throws<AdapterException>(() => Describe(solution, FakeRunner.WithStryker(local: null, global: null)));
        Assert.Contains("dotnet-stryker", error.Message);
        Assert.Contains("dotnet tool install", error.Message);
    }

    [Fact]
    public void Main_exits_non_zero_with_the_error_on_stderr_when_dotnet_stryker_is_missing()
    {
        using var solution = TempSolution.Fixture();
        var stdout = new StringWriter();
        var stderr = new StringWriter();
        var code = Program.Run(["describe", "--workspace", solution.Root], FakeRunner.WithStryker(local: null, global: null), stdout, stderr);
        Assert.NotEqual(0, code);
        Assert.Equal("", stdout.ToString());
        Assert.Contains("dotnet-stryker", stderr.ToString());
    }

    [Fact]
    public void Main_prints_the_description_as_json()
    {
        using var solution = TempSolution.Fixture();
        var stdout = new StringWriter();
        var code = Program.Run(["describe", "--workspace", solution.Root, "--target-framework", "net8.0"], FakeRunner.WithStryker(), stdout, new StringWriter());
        Assert.Equal(0, code);
        var json = JsonNode.Parse(stdout.ToString())!;
        Assert.Equal("stryker-net", (string?)json["adapter"]!["id"]);
        Assert.Equal("net8.0", (string?)json["fingerprint"]!["targetFramework"]);
    }

    [Fact]
    public void Main_rejects_an_unknown_command()
    {
        var stderr = new StringWriter();
        Assert.NotEqual(0, Program.Run(["frobnicate"], FakeRunner.WithStryker(), new StringWriter(), stderr));
        Assert.Contains("frobnicate", stderr.ToString());
    }

    [Fact]
    public void Inputs_list_every_solution_project_file_and_build_props()
    {
        using var solution = TempSolution.Fixture()
            .File("Other.slnx", "<Solution />")
            .File("src/Core/Directory.Build.props", "<Project />")
            .Project("src/Core/obj/Ignored.csproj")
            .Project("src/Core/bin/Debug/Ignored.csproj");
        var inputs = Describe(solution, FakeRunner.WithStryker())["inputs"]!.AsArray().Select(n => (string)n!).ToList();
        Assert.Equal(
            [
                "Directory.Build.props", "Fixture.sln", "Other.slnx", "src/Core/Core.csproj", "src/Core/Directory.Build.props",
                "src/Multi/Multi.csproj", "tests/Core.Tests/Core.Tests.csproj", "tests/Core.V3Tests/Core.V3Tests.csproj",
                "tests/Integration.Tests/Integration.Tests.csproj",
            ],
            inputs);
    }

    [Fact]
    public void Fingerprint_carries_the_target_framework_and_each_source_projects_test_projects()
    {
        using var solution = TempSolution.Fixture();
        var fingerprint = Describe(solution, FakeRunner.WithStryker(), tfm: "net8.0")["fingerprint"]!.AsObject();
        Assert.Equal("net8.0", (string?)fingerprint["targetFramework"]);
        Assert.Equal(
            "tests/Core.Tests/Core.Tests.csproj;tests/Core.V3Tests/Core.V3Tests.csproj (mtp);tests/Integration.Tests/Integration.Tests.csproj",
            (string?)fingerprint["testProjects:src/Core/Core.csproj"]);
        Assert.Equal("tests/Core.Tests/Core.Tests.csproj", (string?)fingerprint["testProjects:src/Multi/Multi.csproj"]);
        Assert.False(fingerprint.ContainsKey("testProjects:src/FsLib/FsLib.fsproj"));
        Assert.False(fingerprint.ContainsKey("testProjects:tests/Core.Tests/Core.Tests.csproj"));
    }

    [Fact]
    public void Fingerprint_without_a_target_framework_answer_records_it_as_empty()
    {
        using var solution = TempSolution.Fixture();
        Assert.Equal("", (string?)Describe(solution, FakeRunner.WithStryker())["fingerprint"]!["targetFramework"]);
    }

    [Fact]
    public void A_test_project_reaching_the_source_transitively_is_listed()
    {
        using var solution = TempSolution.Fixture()
            .Project("src/App/App.csproj", references: "../Core/Core.csproj")
            .Project("tests/App.Tests/App.Tests.csproj", references: "../../src/App/App.csproj", packages: "Microsoft.NET.Test.Sdk,xunit");
        var fingerprint = Describe(solution, FakeRunner.WithStryker())["fingerprint"]!.AsObject();
        Assert.StartsWith("tests/App.Tests/App.Tests.csproj;", (string?)fingerprint["testProjects:src/Core/Core.csproj"]);
    }

    [Fact]
    public void Input_globs_cover_every_solution_project_and_build_props_file()
    {
        using var solution = TempSolution.Fixture();
        Assert.Equal(
            ["{*.sln,**/*.sln}", "{*.slnx,**/*.slnx}", "{*.csproj,**/*.csproj}", "{Directory.Build.props,**/Directory.Build.props}", "mutation-ignore.json", "{stryker-config.json,**/stryker-config.json}"],
            Describe(solution, FakeRunner.WithStryker())["inputGlobs"]!.AsArray().Select(n => (string)n!));
    }

    [Fact]
    public void A_new_test_project_referencing_the_source_changes_its_fingerprint_entry()
    {
        using var solution = TempSolution.Fixture();
        var before = (string?)Describe(solution, FakeRunner.WithStryker())["fingerprint"]!["testProjects:src/Core/Core.csproj"];
        solution.Project("tests/Core.MoreTests/Core.MoreTests.csproj", references: "../../src/Core/Core.csproj", packages: "Microsoft.NET.Test.Sdk,xunit");
        var after = (string?)Describe(solution, FakeRunner.WithStryker())["fingerprint"]!["testProjects:src/Core/Core.csproj"];
        Assert.NotEqual(before, after);
        Assert.Contains("tests/Core.MoreTests/Core.MoreTests.csproj", after);
    }

    [Fact]
    public void A_changed_target_framework_answer_changes_the_fingerprint()
    {
        using var solution = TempSolution.Fixture();
        Assert.NotEqual(
            (string?)Describe(solution, FakeRunner.WithStryker(), "net8.0")["fingerprint"]!["targetFramework"],
            (string?)Describe(solution, FakeRunner.WithStryker(), "net10.0")["fingerprint"]!["targetFramework"]);
    }

    [Fact]
    public void An_unchanged_solution_describes_identically()
    {
        using var solution = TempSolution.Fixture();
        Assert.Equal(
            Describe(solution, FakeRunner.WithStryker(), "net8.0").ToJsonString(),
            Describe(solution, FakeRunner.WithStryker(), "net8.0").ToJsonString());
    }
}

public class CapabilityTests
{
    [Fact]
    public void Claims_match_the_spike_evidence_with_only_vstest_projects()
    {
        Assert.Equal(["fileTarget", "testSelection"], Capabilities.Claimed(selectedTestProjectsAreAllVsTest: true));
        Assert.False(Capabilities.MutatesInPlace);
    }

    [Fact]
    public void Test_selection_is_not_claimed_when_an_mtp_project_is_selected() =>
        Assert.Equal(["fileTarget"], Capabilities.Claimed(selectedTestProjectsAreAllVsTest: false));

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public void Never_claims_stable_ids_mutant_timeout_or_live_events(bool allVsTest)
    {
        var claimed = Capabilities.Claimed(allVsTest);
        Assert.DoesNotContain("stableIds", claimed);
        Assert.DoesNotContain("mutantTimeout", claimed);
        Assert.DoesNotContain("liveEvents", claimed);
    }
}

public class StrykerVersionTests
{
    [Theory]
    [InlineData("[12:00:01 INF] Version: 5.0.0", "5.0.0")]
    [InlineData("Version: 5.12.3 (beta)", "5.12.3")]
    [InlineData("no banner here", null)]
    public void The_run_banner_yields_the_version(string log, string? expected) =>
        Assert.Equal(expected, StrykerVersion.FromBanner(log));

    [Theory]
    [InlineData("5.0.0", true)]
    [InlineData("5.0.1", true)]
    [InlineData("10.0.0", true)]
    [InlineData("4.9.9", false)]
    public void Versions_below_the_floor_are_rejected(string version, bool supported) =>
        Assert.Equal(supported, StrykerVersion.IsSupported(version));

    [Fact]
    public void A_banner_below_the_floor_fails_with_an_update_hint()
    {
        var error = Assert.Throws<AdapterException>(() => StrykerVersion.RequireSupportedBanner("Version: 4.4.0"));
        Assert.Contains("4.4.0", error.Message);
        Assert.Contains("dotnet tool update dotnet-stryker", error.Message);
    }

    [Fact]
    public void A_supported_banner_passes() => StrykerVersion.RequireSupportedBanner("Version: 5.0.0");

    private static JsonObject Fingerprint(TempSolution s) => StrykerNetAdapter.Describe.Build(s.Root, null, FakeRunner.WithStryker())["fingerprint"]!.AsObject();

    [Fact]
    public void Editing_only_the_ignore_file_changes_the_fingerprint_and_the_globs_name_both_files()
    {
        using var solution = TempSolution.Fixture();
        var none = Fingerprint(solution);
        Assert.Equal("none", (string?)none["ignoreFile"]);
        solution.File("mutation-ignore.json", "{\"rules\":[]}");
        var one = Fingerprint(solution);
        solution.File("mutation-ignore.json", "{\"rules\":[ ]}");
        var two = Fingerprint(solution);
        Assert.NotEqual((string?)none["ignoreFile"], (string?)one["ignoreFile"]);
        Assert.NotEqual((string?)one["ignoreFile"], (string?)two["ignoreFile"]);
        Assert.Equal((string?)two["ignoreFile"], (string?)Fingerprint(solution)["ignoreFile"]);
        var globs = StrykerNetAdapter.Describe.Build(solution.Root, null, FakeRunner.WithStryker())["inputGlobs"]!.AsArray().Select(n => (string)n!).ToList();
        Assert.Contains(globs, g => g.Contains("mutation-ignore.json"));
        Assert.Contains(globs, g => g.Contains("stryker-config.json"));
    }

    [Fact]
    public void Merged_config_keys_and_user_exclusions_change_the_fingerprint_but_dropped_keys_do_not()
    {
        using var solution = TempSolution.Fixture();
        var baseline = (string?)Fingerprint(solution)["strykerConfig"];
        string Hash(string json) { solution.File("tests/Core.Tests/stryker-config.json", json); return (string)Fingerprint(solution)["strykerConfig"]!; }
        var level = Hash("{\"stryker-config\":{\"mutation-level\":\"Advanced\"}}");
        Assert.NotEqual(baseline, level);
        Assert.Equal(level, Hash("{\"stryker-config\":{\"mutation-level\":\"Advanced\",\"concurrency\":3,\"thresholds\":{\"high\":99}}}"));
        var methods = Hash("{\"stryker-config\":{\"mutation-level\":\"Advanced\",\"ignore-methods\":[\"*Log*\"]}}");
        Assert.NotEqual(level, methods);
        Assert.NotEqual(methods, Hash("{\"stryker-config\":{\"mutation-level\":\"Advanced\",\"ignore-methods\":[\"*Log*\"],\"mutate\":[\"!**/Gen/**\"]}}"));
        Assert.NotEqual(level, Hash("{\"stryker-config\":{\"additional-timeout\":9000}}"));
    }

    [Fact]
    public void An_invalid_user_config_still_describes_with_a_distinct_fingerprint()
    {
        using var solution = TempSolution.Fixture();
        var valid = (string?)Fingerprint(solution)["strykerConfig"];
        solution.File("tests/Core.Tests/stryker-config.json", "{ nope");
        Assert.NotEqual(valid, (string?)Fingerprint(solution)["strykerConfig"]);
    }
}
