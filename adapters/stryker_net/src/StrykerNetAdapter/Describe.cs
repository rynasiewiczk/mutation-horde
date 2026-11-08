using System.Reflection;
using System.Text.Json.Nodes;

namespace StrykerNetAdapter;

/// <summary>
/// The protocol's `describe` output. Staleness stays adapter-agnostic: every solution, C# project and
/// `Directory.Build.props` is an input, and the test projects each source project runs plus the
/// target-framework answer go into `fingerprint` (ADR 0027, amended 2026-11-08).
/// </summary>
public static class Describe
{
    public const string AdapterId = "stryker-net";

    public static JsonObject Build(string root, string? targetFramework, IProcessRunner runner)
    {
        var model = SolutionModel.Load(root);
        var tool = StrykerVersion.Installed(runner, model.Root);
        var sdk = runner.Run("dotnet", ["--version"], model.Root);

        var fingerprint = new JsonObject { ["targetFramework"] = targetFramework ?? "" };
        foreach (var source in model.SourceProjects)
        {
            var tests = model.TestProjectsReaching(source);
            if (tests.Count == 0) continue;
            fingerprint[$"testProjects:{source.Path}"] = string.Join(';', tests.Select(t => t.IsMtp ? $"{t.Path} (mtp)" : t.Path));
        }

        var description = new JsonObject
        {
            ["adapter"] = new JsonObject { ["id"] = AdapterId, ["version"] = AdapterVersion },
            ["tool"] = new JsonObject { ["name"] = StrykerVersion.PackageId, ["version"] = tool },
            ["mutators"] = null,
            ["inputs"] = new JsonArray(Inputs(model).Select(i => (JsonNode)i!).ToArray()),
            ["fingerprint"] = fingerprint,
        };
        if (sdk.ExitCode == 0 && sdk.Stdout.Trim() is { Length: > 0 } version)
            description["sdk"] = new JsonObject { ["name"] = "dotnet", ["version"] = version };
        return description;
    }

    private static IEnumerable<string> Inputs(SolutionModel model) =>
        SolutionModel.Files(model.Root, "*.sln", "*.slnx", "*.csproj", "Directory.Build.props")
            .OrderBy(p => p, StringComparer.Ordinal);

    private static string AdapterVersion =>
        typeof(Describe).Assembly.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion.Split('+')[0] ?? "0.0.0";
}
