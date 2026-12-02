using System.Text.Json;
using Xunit;

namespace StrykerNetAdapter.Tests;

public class ProjectGraphTests
{
    private static (IReadOnlyDictionary<string, List<string>> Graph, List<string> Notes) Build(TempSolution solution)
    {
        var notes = new List<string>();
        return (ProjectGraph.Of(solution.Root, notes.Add), notes);
    }

    /// <summary>Every file reachable from <paramref name="file"/> through the graph, itself included.</summary>
    private static HashSet<string> Closure(IReadOnlyDictionary<string, List<string>> graph, string file)
    {
        var seen = new HashSet<string> { file };
        var pending = new Stack<string>([file]);
        while (pending.Count > 0)
            foreach (var next in graph.GetValueOrDefault(pending.Pop()) ?? [])
                if (seen.Add(next)) pending.Push(next);
        return seen;
    }

    private static TempSolution TwoLayers() => new TempSolution()
        .Project("src/Core/Core.csproj")
        .Project("src/App/App.csproj", references: "../Core/Core.csproj")
        .Project("tests/App.Tests/App.Tests.csproj", references: "../../src/App/App.csproj", packages: "Microsoft.NET.Test.Sdk,xunit")
        .File("src/Core/A.cs", "class A {}")
        .File("src/Core/B.cs", "class B {}")
        .File("src/App/C.cs", "class C {}")
        .File("src/App/D.cs", "class D {}")
        .File("tests/App.Tests/CTests.cs", "class CTests {}");

    [Fact]
    public void Two_files_of_one_project_depend_on_each_other()
    {
        using var solution = TwoLayers();
        var (graph, _) = Build(solution);
        Assert.Contains("src/Core/B.cs", Closure(graph, "src/Core/A.cs"));
        Assert.Contains("src/Core/A.cs", Closure(graph, "src/Core/B.cs"));
    }

    [Fact]
    public void A_referencing_project_depends_on_the_referenced_one_but_not_the_reverse()
    {
        using var solution = TwoLayers();
        var (graph, _) = Build(solution);
        Assert.Superset(new HashSet<string> { "src/Core/A.cs", "src/Core/B.cs" }, Closure(graph, "src/App/C.cs"));
        Assert.DoesNotContain("src/App/C.cs", Closure(graph, "src/Core/A.cs"));
        Assert.DoesNotContain("src/App/D.cs", Closure(graph, "src/Core/B.cs"));
    }

    [Fact]
    public void The_reference_closure_is_transitive_and_a_test_project_reaches_the_source_project()
    {
        using var solution = TwoLayers();
        var (graph, _) = Build(solution);
        var tests = Closure(graph, "tests/App.Tests/CTests.cs");
        Assert.Superset(new HashSet<string> { "src/App/C.cs", "src/App/D.cs", "src/Core/A.cs", "src/Core/B.cs" }, tests);
        Assert.DoesNotContain("tests/App.Tests/CTests.cs", Closure(graph, "src/App/C.cs"));
    }

    [Fact]
    public void A_cs_file_outside_every_project_depends_on_every_file_and_the_reverse()
    {
        using var solution = TwoLayers().File("scripts/Loose.cs", "class Loose {}");
        var (graph, _) = Build(solution);
        var everything = graph.Keys.ToHashSet();
        Assert.Equal(everything, Closure(graph, "scripts/Loose.cs"));
        foreach (var file in everything.Where(f => f != "scripts/Loose.cs"))
            Assert.Contains("scripts/Loose.cs", Closure(graph, file));
    }

    [Fact]
    public void A_project_that_fails_to_load_gets_all_to_all_edges_and_a_stderr_note()
    {
        using var solution = TwoLayers()
            .File("src/Broken/Broken.csproj", "<Project><not closed>")
            .File("src/Broken/E.cs", "class E {}");
        var (graph, notes) = Build(solution);
        Assert.Contains(notes, n => n.Contains("src/Broken/Broken.csproj"));
        Assert.Equal(graph.Keys.ToHashSet(), Closure(graph, "src/Broken/E.cs"));
        Assert.Contains("src/Broken/E.cs", Closure(graph, "src/Core/A.cs"));
    }

    [Theory]
    [InlineData(@"<Compile Include=""**/*.cs"" />", "wildcard")]
    [InlineData(@"<Compile Include=""$(Shared)/X.cs"" />", "$(Var)")]
    [InlineData(@"<ProjectReference Include=""$(Other)/O.csproj"" />", "$(Var)")]
    [InlineData(@"<Import Project=""..\Shared\Shared.projitems"" />", ".projitems")]
    public void An_item_msbuild_would_expand_makes_the_project_all_to_all(string item, string reason)
    {
        using var solution = TwoLayers()
            .Project("src/Odd/Odd.csproj", items: item)
            .File("src/Odd/F.cs", "class F {}");
        var (graph, notes) = Build(solution);
        Assert.Contains(notes, n => n.Contains("src/Odd/Odd.csproj") && n.Contains(reason));
        Assert.Equal(graph.Keys.ToHashSet(), Closure(graph, "src/Odd/F.cs"));
        Assert.Contains("src/Odd/F.cs", Closure(graph, "src/Core/A.cs"));
    }

    [Theory]
    [InlineData("Directory.Build.props", @"<Project><ItemGroup><ProjectReference Include=""x.csproj"" /></ItemGroup></Project>")]
    [InlineData("Directory.Build.targets", @"<Project><ItemGroup><Compile Include=""x.cs"" /></ItemGroup></Project>")]
    public void Items_added_by_a_directory_build_file_make_the_projects_below_it_all_to_all(string file, string content)
    {
        using var solution = TwoLayers().File("src/" + file, content);
        var (graph, notes) = Build(solution);
        Assert.Contains(notes, n => n.Contains(file));
        Assert.Equal(graph.Keys.ToHashSet(), Closure(graph, "src/Core/A.cs"));
    }

    [Fact]
    public void A_directory_build_props_without_items_changes_nothing()
    {
        using var solution = TwoLayers().File("Directory.Build.props", "<Project><PropertyGroup><LangVersion>12</LangVersion></PropertyGroup></Project>");
        var (graph, notes) = Build(solution);
        Assert.Empty(notes);
        Assert.DoesNotContain("src/App/C.cs", Closure(graph, "src/Core/A.cs"));
    }

    [Fact]
    public void A_nested_project_folder_belongs_to_every_project_whose_folder_contains_it()
    {
        using var solution = new TempSolution()
            .Project("src/Outer/Outer.csproj")
            .Project("src/Outer/Inner/Inner.csproj")
            .File("src/Outer/O.cs", "class O {}")
            .File("src/Outer/Inner/I.cs", "class I {}");
        var (graph, _) = Build(solution);
        Assert.Contains("src/Outer/O.cs", Closure(graph, "src/Outer/Inner/I.cs"));
        Assert.Contains("src/Outer/Inner/I.cs", Closure(graph, "src/Outer/O.cs"));
    }

    [Fact]
    public void A_linked_file_belongs_to_the_linking_project_too()
    {
        using var solution = new TempSolution()
            .Project("src/Core/Core.csproj")
            .Project("src/Multi/Multi.csproj", items: @"<Compile Include=""..\Core\Shared.cs"" Link=""Shared.cs"" />")
            .File("src/Core/Shared.cs", "class Shared {}")
            .File("src/Multi/M.cs", "class M {}");
        var (graph, _) = Build(solution);
        Assert.Contains("src/Multi/M.cs", Closure(graph, "src/Core/Shared.cs"));
        Assert.Contains("src/Core/Shared.cs", Closure(graph, "src/Multi/M.cs"));
    }

    [Fact]
    public void Build_output_is_not_a_key()
    {
        using var solution = TwoLayers().File("src/Core/obj/Debug/X.cs", "x").File("src/Core/bin/Debug/Y.cs", "y");
        var (graph, _) = Build(solution);
        Assert.DoesNotContain(graph.Keys, k => k.Contains("/obj/") || k.Contains("/bin/"));
    }

    [Fact]
    public void Paths_are_workspace_relative_with_forward_slashes_and_a_reference_outside_the_workspace_never_leaks_its_path()
    {
        using var solution = new TempSolution()
            .Project("src/Core/Core.csproj", references: @"..\..\..\Elsewhere\Other.csproj")
            .File("src/Core/A.cs", "class A {}")
            .File("src/Core/B.cs", "class B {}");
        var (graph, _) = Build(solution);
        foreach (var (file, edges) in graph)
            foreach (var path in edges.Append(file))
            {
                Assert.DoesNotContain('\\', path);
                Assert.False(Path.IsPathRooted(path) || path.StartsWith("..") || path.Length > 1 && path[1] == ':', path);
                Assert.True(graph.ContainsKey(path) || path == ProjectGraph.UnresolvedMarker + "src/Core/Core.csproj", path);
            }
    }

    [Fact]
    public void A_multi_targeted_project_is_counted_once()
    {
        using var solution = new TempSolution()
            .Project("src/Multi/Multi.csproj", tfm: "net8.0;net10.0")
            .File("src/Multi/A.cs", "class A {}")
            .File("src/Multi/B.cs", "class B {}");
        var (graph, _) = Build(solution);
        Assert.Equal(graph["src/Multi/A.cs"].Distinct().Count(), graph["src/Multi/A.cs"].Count);
        Assert.Equal(["src/Multi/B.cs"], graph["src/Multi/A.cs"]);
    }

    [Fact]
    public void Every_tests_include_file_of_every_target_is_a_key()
    {
        using var solution = TwoLayers();
        var (graph, _) = Build(solution);
        foreach (var target in Targets.List(solution.Root))
            foreach (var test in target.Tests) Assert.Contains(test, graph.Keys);
        Assert.Contains("tests/App.Tests/CTests.cs", graph.Keys);
    }

    [Fact]
    public void Output_size_is_linear_in_the_files_of_one_project()
    {
        using var solution = new TempSolution().Project("src/Big/Big.csproj");
        for (var i = 0; i < 500; i++) solution.File($"src/Big/F{i:D3}.cs", "class X {}");
        var (graph, _) = Build(solution);
        Assert.Equal(500, graph.Count);
        Assert.True(graph.Values.Sum(e => e.Count) <= 500 * 2);
        Assert.Equal(graph.Keys.ToHashSet(), Closure(graph, "src/Big/F000.cs"));
    }

    [Fact]
    public void An_empty_workspace_gives_an_empty_graph()
    {
        using var solution = new TempSolution();
        var (graph, notes) = Build(solution);
        Assert.Empty(graph);
        Assert.Empty(notes);
    }

    [Fact]
    public void Json_is_one_object_of_arrays_in_key_order()
    {
        using var solution = TwoLayers();
        var (graph, _) = Build(solution);
        using var document = JsonDocument.Parse(ProjectGraph.Json(graph));
        Assert.Equal(JsonValueKind.Object, document.RootElement.ValueKind);
        Assert.Equal(graph.Keys.Order(StringComparer.Ordinal), document.RootElement.EnumerateObject().Select(p => p.Name));
    }
}

public class ProjectGraphReviewTests
{
    private static (IReadOnlyDictionary<string, List<string>> Graph, List<string> Notes) Build(TempSolution solution)
    {
        var notes = new List<string>();
        return (ProjectGraph.Of(solution.Root, notes.Add), notes);
    }

    private static HashSet<string> Closure(IReadOnlyDictionary<string, List<string>> graph, string file)
    {
        var seen = new HashSet<string> { file };
        var pending = new Stack<string>([file]);
        while (pending.Count > 0)
            foreach (var next in graph.GetValueOrDefault(pending.Pop()) ?? [])
                if (seen.Add(next)) pending.Push(next);
        return seen;
    }

    private static TempSolution Services() => new TempSolution()
        .Project("src/Core/Core.csproj")
        .Project("src/Data/Data.csproj")
        .File("src/Core/Rules.cs", "class Rules {}")
        .File("src/Data/Repo.cs", "class Repo {}");

    [Fact]
    public void A_semicolon_list_of_project_references_is_split()
    {
        using var solution = Services()
            .Project("src/App/App.csproj", references: @"..\Core\Core.csproj;..\Data\Data.csproj")
            .File("src/App/Service.cs", "class Service {}");
        var (graph, _) = Build(solution);
        Assert.Contains("src/Core/Rules.cs", Closure(graph, "src/App/Service.cs"));
        Assert.Contains("src/Data/Repo.cs", Closure(graph, "src/App/Service.cs"));
    }

    [Fact]
    public void A_semicolon_list_of_linked_compile_items_is_split()
    {
        using var solution = Services()
            .File("src/Core/Extra.cs", "class Extra {}")
            .Project("src/App/App.csproj", items: @"<Compile Include=""..\Core\Rules.cs;..\Core\Extra.cs"" />")
            .File("src/App/Service.cs", "class Service {}");
        var (graph, _) = Build(solution);
        Assert.Contains("src/App/Service.cs", Closure(graph, "src/Core/Extra.cs"));
        Assert.Contains("src/App/Service.cs", Closure(graph, "src/Core/Rules.cs"));
    }

    [Theory]
    [InlineData(@"<Compile Include=""Gen?.cs"" />")]
    [InlineData(@"<Compile Include=""@(Generated)"" />")]
    [InlineData(@"<Compile Include=""%(Item.Path)"" />")]
    public void Other_msbuild_item_syntax_makes_the_project_all_to_all(string item)
    {
        using var solution = Services().Project("src/Odd/Odd.csproj", items: item).File("src/Odd/F.cs", "class F {}");
        var (graph, notes) = Build(solution);
        Assert.Contains(notes, n => n.Contains("src/Odd/Odd.csproj"));
        Assert.Equal(graph.Keys.ToHashSet(), Closure(graph, "src/Odd/F.cs"));
    }

    [Theory]
    [InlineData(@"..\..\..\Elsewhere\Other.csproj")]
    [InlineData(@"..\Missing\Missing.csproj")]
    public void A_project_reference_the_graph_cannot_see_ties_every_file_to_an_unresolved_marker(string reference)
    {
        using var solution = Services()
            .Project("src/App/App.csproj", references: @"..\Core\Core.csproj," + reference)
            .Project("tests/App.Tests/App.Tests.csproj", references: @"..\..\src\App\App.csproj", packages: "Microsoft.NET.Test.Sdk,xunit")
            .File("src/App/Service.cs", "class Service {}")
            .File("tests/App.Tests/ServiceTests.cs", "class ServiceTests {}");
        var (graph, notes) = Build(solution);
        Assert.Contains(notes, n => n.Contains("src/App/App.csproj") && n.Contains("unresolved"));
        const string marker = ".mutation/unresolved/src/App/App.csproj";
        Assert.Contains(marker, Closure(graph, "src/App/Service.cs"));
        Assert.Contains(marker, Closure(graph, "tests/App.Tests/ServiceTests.cs"));
        Assert.DoesNotContain(marker, Closure(graph, "src/Core/Rules.cs"));
        Assert.DoesNotContain(marker, graph.Keys);
    }

    [Fact]
    public void A_linked_compile_item_whose_case_differs_from_the_file_still_joins_the_linking_project()
    {
        using var solution = Services()
            .Project("src/App/App.csproj", items: @"<Compile Include=""..\core\RULES.cs"" />")
            .File("src/App/Service.cs", "class Service {}");
        var (graph, _) = Build(solution);
        Assert.Contains("src/App/Service.cs", Closure(graph, "src/Core/Rules.cs"));
    }

    [Fact]
    public void An_import_that_is_not_an_sdk_import_makes_the_project_all_to_all()
    {
        using var solution = Services()
            .Project("src/Odd/Odd.csproj", items: @"<Import Project=""../build\Common.targets"" />")
            .File("src/Odd/F.cs", "class F {}");
        var (graph, notes) = Build(solution);
        Assert.Contains(notes, n => n.Contains("src/Odd/Odd.csproj") && n.Contains("Import"));
        Assert.Equal(graph.Keys.ToHashSet(), Closure(graph, "src/Odd/F.cs"));
    }

    [Fact]
    public void A_directory_build_props_that_imports_another_file_is_all_to_all()
    {
        using var solution = Services().File("src/Directory.Build.props", @"<Project><Import Project=""../build\Items.props"" /></Project>");
        var (graph, notes) = Build(solution);
        Assert.Contains(notes, n => n.Contains("Directory.Build.props"));
        Assert.Equal(graph.Keys.ToHashSet(), Closure(graph, "src/Core/Rules.cs"));
    }

    [Fact]
    public void A_directory_build_props_above_the_workspace_that_adds_items_is_all_to_all()
    {
        using var outer = new TempSolution()
            .File("Directory.Build.props", @"<Project><ItemGroup><ProjectReference Include=""gen/Gen.csproj"" /></ItemGroup></Project>")
            .Project("ws/src/Core/Core.csproj")
            .File("ws/src/Core/Rules.cs", "class Rules {}")
            .Project("ws/src/Data/Data.csproj")
            .File("ws/src/Data/Repo.cs", "class Repo {}");
        var notes = new List<string>();
        var graph = ProjectGraph.Of(Path.Combine(outer.Root, "ws"), notes.Add);
        Assert.Contains(notes, n => n.Contains("Directory.Build.props"));
        Assert.Equal(graph.Keys.ToHashSet(), Closure(graph, "src/Core/Rules.cs"));
    }
}

public class ListImportsVerbTests
{
    private static (int Exit, string Out, string Err, FakeRunner Runner) Run(params string[] args)
    {
        var runner = new FakeRunner(new());
        var stdout = new StringWriter();
        var stderr = new StringWriter();
        var exit = Program.Run(args, runner, stdout, stderr);
        return (exit, stdout.ToString(), stderr.ToString(), runner);
    }

    [Fact]
    public void Prints_the_graph_as_one_json_object_without_running_any_process()
    {
        using var solution = new TempSolution()
            .Project("src/Core/Core.csproj")
            .Project("tests/Core.Tests/Core.Tests.csproj", references: "../../src/Core/Core.csproj", packages: "Microsoft.NET.Test.Sdk,xunit")
            .File("src/Core/A.cs", "class A {}")
            .File("src/Core/B.cs", "class B {}")
            .File("tests/Core.Tests/ATests.cs", "class ATests {}");
        var (exit, output, error, runner) = Run("listImports", "--workspace", solution.Root);
        Assert.Equal(0, exit);
        Assert.Equal("", error);
        Assert.Empty(runner.Calls);
        using var document = JsonDocument.Parse(output);
        Assert.Equal(["src/Core/A.cs", "src/Core/B.cs", "tests/Core.Tests/ATests.cs"], document.RootElement.EnumerateObject().Select(p => p.Name));
        foreach (var property in document.RootElement.EnumerateObject())
            foreach (var edge in property.Value.EnumerateArray())
            {
                var path = edge.GetString()!;
                Assert.False(path.Contains('\\') || path.StartsWith('/') || path.Length > 1 && path[1] == ':', path);
            }
    }

    [Fact]
    public void A_fallback_is_named_on_stderr_and_still_exits_zero()
    {
        using var solution = new TempSolution()
            .Project("src/Core/Core.csproj", items: "<Compile Include=\"**/*.cs\" />")
            .File("src/Core/A.cs", "class A {}");
        var (exit, output, error, _) = Run("listImports", "--workspace", solution.Root);
        Assert.Equal(0, exit);
        Assert.Contains("src/Core/Core.csproj", error);
        Assert.Contains("src/Core/A.cs", output);
    }

    [Fact]
    public void A_workspace_that_is_not_a_directory_exits_two_with_nothing_on_stdout()
    {
        var (exit, output, error, _) = Run("listImports", "--workspace", Path.Combine(Path.GetTempPath(), "stryker-net-missing-" + Guid.NewGuid()));
        Assert.Equal(2, exit);
        Assert.Equal("", output);
        Assert.Contains("list imports", error);
    }

    [Fact]
    public void The_unknown_command_message_names_listImports()
    {
        var (exit, _, error, _) = Run("bogus");
        Assert.Equal(2, exit);
        Assert.Contains("listImports", error);
    }
}
