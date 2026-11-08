using System.Text.Json.Nodes;
using Xunit;

namespace StrykerNetAdapter.Tests;

public class ResolutionTests
{
    private static TempSolution Solution() => TempSolution.Fixture()
        .File("src/Core/Calculator.cs", "class Calculator {}")
        .File("src/Multi/Greeter.cs", "class Greeter {}")
        .File("tests/Core.Tests/CalculatorTests.cs", "namespace Core.Tests;\npublic class CalculatorTests {}\npublic class CalculatorEdgeTests {}")
        .File("tests/Integration.Tests/IntegrationTests.cs", "namespace Integration.Tests\n{\n    public class IntegrationTests {}\n}")
        .File("tests/Core.V3Tests/CalculatorV3Tests.cs", "namespace Core.V3Tests;\npublic class CalculatorV3Tests {}");

    private static StrykerTarget Resolve(TempSolution s, string target, string? tfm = null, params string[] tests) =>
        Resolution.Resolve(SolutionModel.Load(s.Root), target, tfm, tests);

    [Fact]
    public void A_target_resolves_to_its_project_file_name_and_every_referencing_vstest_project()
    {
        using var s = Solution();
        var t = Resolve(s, "src/Core/Calculator.cs");
        var args = Resolution.Arguments(t, s.Root, Path.Combine(s.Root, "out"));
        Assert.Equal("Core.csproj", args[args.IndexOf("-p") + 1]);
        Assert.DoesNotContain("-s", args);
        Assert.DoesNotContain("--solution", args);
        var tp = args.Select((a, i) => (a, i)).Where(x => x.a == "-tp").Select(x => args[x.i + 1]).ToList();
        Assert.Equal(
            [Path.GetFullPath(Path.Combine(s.Root, "tests/Core.Tests/Core.Tests.csproj")), Path.GetFullPath(Path.Combine(s.Root, "tests/Integration.Tests/Integration.Tests.csproj"))],
            tp.Select(Path.GetFullPath));
        Assert.DoesNotContain("--target-framework", args);
    }

    [Fact]
    public void Runs_from_the_first_test_project_folder()
    {
        using var s = Solution();
        Assert.Equal(Path.Combine(s.Root, "tests", "Core.Tests"), Path.GetFullPath(Resolution.WorkingDirectory(Resolve(s, "src/Core/Calculator.cs"), s.Root)));
    }

    [Fact]
    public void A_target_outside_every_csharp_source_project_is_an_error()
    {
        using var s = Solution().File("src/FsLib/Helper.cs", "x");
        Assert.Contains("src/FsLib/Helper.cs", Assert.Throws<AdapterException>(() => Resolve(s, "src/FsLib/Helper.cs")).Message);
    }

    [Fact]
    public void A_multi_target_project_uses_the_answer()
    {
        using var s = Solution();
        var args = Resolution.Arguments(Resolve(s, "src/Multi/Greeter.cs", "net8.0"), s.Root, Path.Combine(s.Root, "out"));
        Assert.Equal("net8.0", args[args.IndexOf("--target-framework") + 1]);
    }

    [Fact]
    public void A_multi_target_project_without_an_answer_is_an_error_naming_its_frameworks()
    {
        using var s = Solution();
        var message = Assert.Throws<AdapterException>(() => Resolve(s, "src/Multi/Greeter.cs")).Message;
        Assert.Contains("src/Multi/Multi.csproj", message);
        Assert.Contains("net8.0;net10.0", message);
    }

    [Fact]
    public void A_multi_target_project_not_targeting_the_answer_is_an_error_naming_the_project_and_frameworks()
    {
        using var s = Solution();
        var message = Assert.Throws<AdapterException>(() => Resolve(s, "src/Multi/Greeter.cs", "net6.0")).Message;
        Assert.Contains("src/Multi/Multi.csproj", message);
        Assert.Contains("net8.0;net10.0", message);
        Assert.Contains("net6.0", message);
    }

    [Fact]
    public void An_answer_the_source_has_but_a_selected_test_project_lacks_names_the_test_project()
    {
        using var s = Solution();
        var message = Assert.Throws<AdapterException>(() => Resolve(s, "src/Multi/Greeter.cs", "net10.0")).Message;
        Assert.Contains("tests/Core.Tests/Core.Tests.csproj", message);
        Assert.Contains("net10.0", message);
    }

    [Fact]
    public void Tests_become_a_test_case_filter_of_class_names_on_vstest_projects_only()
    {
        using var s = Solution();
        var t = Resolve(s, "src/Core/Calculator.cs", null,
            "tests/Core.Tests/CalculatorTests.cs", "tests/Integration.Tests/IntegrationTests.cs", "tests/Core.V3Tests/CalculatorV3Tests.cs");
        Assert.Equal(
            "FullyQualifiedName~Core.Tests.CalculatorEdgeTests|FullyQualifiedName~Core.Tests.CalculatorTests|FullyQualifiedName~Integration.Tests.IntegrationTests",
            t.TestCaseFilter);
    }

    [Fact]
    public void Only_mtp_tests_selected_leaves_no_filter()
    {
        using var s = Solution();
        Assert.Null(Resolve(s, "src/Core/Calculator.cs", null, "tests/Core.V3Tests/CalculatorV3Tests.cs").TestCaseFilter);
    }

    [Fact]
    public void No_tests_leaves_no_filter_and_no_config_file()
    {
        using var s = Solution();
        var t = Resolve(s, "src/Core/Calculator.cs");
        Assert.Null(t.TestCaseFilter);
        Assert.DoesNotContain("-f", Resolution.Arguments(t, s.Root, Path.Combine(s.Root, "out")));
    }

    [Fact]
    public void A_filter_goes_through_a_config_file_in_the_output_dir()
    {
        using var s = Solution();
        var output = Path.Combine(s.Root, "out dir ąę");
        var args = Resolution.Arguments(Resolve(s, "src/Core/Calculator.cs", null, "tests/Core.Tests/CalculatorTests.cs"), s.Root, output);
        var config = args[args.IndexOf("-f") + 1];
        Assert.Equal(Path.GetFullPath(output), Path.GetDirectoryName(Path.GetFullPath(config)));
        var json = JsonNode.Parse(File.ReadAllText(config))!;
        Assert.Equal(
            "FullyQualifiedName~Core.Tests.CalculatorEdgeTests|FullyQualifiedName~Core.Tests.CalculatorTests",
            (string?)json["stryker-config"]!["test-case-filter"]);
    }

    [Theory]
    [InlineData("[10:00:00 INF] Picking net8.0 as target framework", "net8.0")]
    [InlineData("nothing picked", "net8.0")]
    [InlineData("[10:00:00 INF] Picking net8.0", null)]
    public void A_picked_framework_matching_the_request_passes(string log, string? requested) =>
        Resolution.RequirePickedFramework(log, requested);

    [Fact]
    public void A_picked_framework_that_differs_from_the_request_fails()
    {
        var message = Assert.Throws<AdapterException>(() =>
            Resolution.RequirePickedFramework("[WRN] Failed to find a valid net10.0 target\n[INF] Picking net8.0", "net10.0")).Message;
        Assert.Contains("net10.0", message);
        Assert.Contains("net8.0", message);
    }

    /// <summary>The spike fixture's project-mode run reported `testFiles` from exactly these two projects.</summary>
    [Fact]
    public void On_the_spike_fixture_the_test_projects_equal_those_stryker_reported()
    {
        var fixture = Path.GetFullPath(Path.Combine(AppContext.BaseDirectory, "../../../../../../../spikes/stryker_net/fixture"));
        var t = Resolution.Resolve(SolutionModel.Load(fixture), "src/Core/Calculator.cs", null, []);
        Assert.Equal(["tests/Core.Tests/Core.Tests.csproj", "tests/Integration.Tests/Integration.Tests.csproj"], t.TestProjects.Select(p => p.Path));
        Assert.Equal(["tests/Core.V3Tests/Core.V3Tests.csproj"], t.SkippedMtp.Select(p => p.Path));
    }

    [Theory]
    [InlineData("", "<UseMicrosoftTestingPlatformRunner>true</UseMicrosoftTestingPlatformRunner>", true)]
    [InlineData("xunit.v3", "", true)]
    [InlineData("TUnit", "", true)]
    [InlineData("Microsoft.NET.Test.Sdk,xunit", "", false)]
    public void Mtp_is_detected_by_the_runner_property_or_an_xunit_v3_or_tunit_package(string packages, string properties, bool mtp)
    {
        using var s = new TempSolution().Project("T/T.csproj", packages: packages, properties: properties + "<IsTestProject>true</IsTestProject>");
        Assert.Equal(mtp, SolutionModel.Load(s.Root).Projects.Single().IsMtp);
    }
}
