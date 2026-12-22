using System.Text;

namespace StrykerNetAdapter.Tests;

/// <summary>A throwaway solution tree on disk, deleted on dispose.</summary>
internal sealed class TempSolution : IDisposable
{
    public string Root { get; } = Directory.CreateTempSubdirectory("stryker-net-adapter-").FullName;

    public TempSolution File(string relative, string content = "")
    {
        var path = Path.Combine(Root, relative);
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        System.IO.File.WriteAllText(path, content, new UTF8Encoding(false));
        return this;
    }

    public TempSolution Project(string relative, string tfm = "net8.0", string references = "", string packages = "", string properties = "", string items = "")
    {
        var tfmElement = tfm.Contains(';') ? $"<TargetFrameworks>{tfm}</TargetFrameworks>" : $"<TargetFramework>{tfm}</TargetFramework>";
        var refs = string.Join("", references.Split(',', StringSplitOptions.RemoveEmptyEntries).Select(r => $"<ProjectReference Include=\"{r}\" />"));
        var pkgs = string.Join("", packages.Split(',', StringSplitOptions.RemoveEmptyEntries).Select(p => $"<PackageReference Include=\"{p}\" Version=\"1.0.0\" />"));
        return File(relative, $"<Project Sdk=\"Microsoft.NET.Sdk\"><PropertyGroup>{tfmElement}{properties}</PropertyGroup><ItemGroup>{refs}{pkgs}{items}</ItemGroup></Project>");
    }

    /// <summary>The test fixture's layout (`tests/fixture`): Core with two VSTest test projects and an MTP one, a multi-target project, an F# library.</summary>
    public static TempSolution Fixture() => new TempSolution()
        .File("Fixture.sln")
        .File("Directory.Build.props", "<Project />")
        .Project("src/Core/Core.csproj")
        .Project("src/Multi/Multi.csproj", tfm: "net8.0;net10.0")
        .Project("src/FsLib/FsLib.fsproj")
        .Project("tests/Core.Tests/Core.Tests.csproj", references: "../../src/Core/Core.csproj,../../src/Multi/Multi.csproj", packages: "Microsoft.NET.Test.Sdk,xunit")
        .Project("tests/Integration.Tests/Integration.Tests.csproj", references: "../../src/Core/Core.csproj", packages: "Microsoft.NET.Test.Sdk,xunit")
        .Project("tests/Core.V3Tests/Core.V3Tests.csproj", references: "../../src/Core/Core.csproj", packages: "xunit.v3",
            properties: "<UseMicrosoftTestingPlatformRunner>true</UseMicrosoftTestingPlatformRunner>");

    public void Dispose()
    {
        try { Directory.Delete(Root, recursive: true); } catch (IOException) { } catch (UnauthorizedAccessException) { }
    }
}

/// <summary>A process runner answering from a table keyed by "file arg arg ...".</summary>
internal sealed class FakeRunner(Dictionary<string, ProcessResult> answers) : IProcessRunner
{
    public List<string> Calls { get; } = [];

    public ProcessResult Run(string file, IReadOnlyList<string> args, string workingDirectory, IReadOnlyDictionary<string, string?>? environment = null)
    {
        var key = string.Join(' ', new[] { file }.Concat(args));
        Calls.Add(key);
        return answers.TryGetValue(key, out var result) ? result : new ProcessResult(1, "", $"unexpected command: {key}");
    }

    /// <summary>`dotnet tool list` output as a Polish-localised SDK prints it; null means the tool is absent.</summary>
    public static FakeRunner WithStryker(string? local = "5.0.0", string? global = null, string sdk = "10.0.102")
    {
        static ProcessResult List(string? version) => new(0,
            "Identyfikator pakietu      Wersja      Polecenia\n------------------------------------------------\n" +
            (version is null ? "" : $"dotnet-stryker             {version}       dotnet-stryker\n"), "");
        return new FakeRunner(new()
        {
            ["dotnet tool list --local"] = List(local),
            ["dotnet tool list -g"] = List(global),
            ["dotnet --version"] = new(0, sdk + "\n", ""),
        });
    }
}
