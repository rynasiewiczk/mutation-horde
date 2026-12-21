using System.Text.Json;
using System.Text.Json.Nodes;

namespace StrykerNetAdapter;

/// <summary>Entry point: `describe --workspace DIR [--target-framework TFM]`, `listTargets --workspace DIR`, `listImports --workspace DIR`, `run ...` (see RunOptions; `--baseline-dir` opts into Stryker.NET's baseline mode), `cleanup --workspace DIR`.</summary>
public static class Program
{
    public static int Main(string[] args)
    {
        Console.OutputEncoding = new System.Text.UTF8Encoding(false);
        return Run(args, new SystemProcessRunner(), Console.Out, Console.Error);
    }

    public static int Run(string[] args, IProcessRunner runner, TextWriter stdout, TextWriter stderr)
    {
        try
        {
            var (command, options) = Parse(args);
            var workspace = options.GetValueOrDefault("--workspace") ?? Directory.GetCurrentDirectory();
            switch (command)
            {
                case "describe":
                    var description = Describe.Build(workspace, NullIfEmpty(options.GetValueOrDefault("--target-framework")), runner);
                    stdout.WriteLine(description.ToJsonString(new JsonSerializerOptions { WriteIndented = false }));
                    return 0;
                case "listTargets":
                    var targets = new JsonArray(Targets.List(workspace).Select(t => (JsonNode)new JsonObject
                    {
                        ["target"] = t.Target,
                        ["tests"] = new JsonArray(t.Tests.Select(x => (JsonNode)x!).ToArray()),
                    }).ToArray());
                    stdout.WriteLine(targets.ToJsonString());
                    return 0;
                case "listImports":
                    if (!Directory.Exists(workspace)) throw new AdapterException($"list imports: the workspace {workspace} is not a directory");
                    stdout.WriteLine(ProjectGraph.Json(ProjectGraph.Of(workspace, stderr.WriteLine)));
                    return 0;
                case "run":
                    return StrykerNetAdapter.Run.Execute(new RunOptions(
                        workspace,
                        List(options.GetValueOrDefault("--target"), ','),
                        List(options.GetValueOrDefault("--tests"), ';'),
                        NullIfEmpty(options.GetValueOrDefault("--jobs")),
                        NullIfEmpty(options.GetValueOrDefault("--target-framework")),
                        options.GetValueOrDefault("--events") ?? throw new AdapterException("run needs --events"),
                        options.GetValueOrDefault("--report") ?? throw new AdapterException("run needs --report"),
                        NullIfEmpty(options.GetValueOrDefault("--baseline-dir")),
                        NullIfEmpty(Environment.GetEnvironmentVariable(MutatorSelection.EnvName)),
                        NullIfEmpty(Environment.GetEnvironmentVariable(StrykerNetAdapter.Run.BaselineRunsEnvName)),
                        NullIfEmpty(Environment.GetEnvironmentVariable(StrykerNetAdapter.Run.RerunEnvName)) is not null,
                        options.GetValueOrDefault("--live") is "on" or "true"), runner, stderr);
                case "cleanup":
                    if (Cleanup.Rebuild(Path.GetFullPath(workspace), runner) is { } warning) stderr.WriteLine($"stryker-net adapter: warning: {warning}");
                    return 0;
                default:
                    throw new AdapterException($"unknown command '{command}': expected describe, listTargets, listImports, run or cleanup");
            }
        }
        catch (AdapterException e)
        {
            stderr.WriteLine($"stryker-net adapter: {e.Message}");
            return 2;
        }
    }

    private static (string Command, Dictionary<string, string> Options) Parse(string[] args)
    {
        if (args.Length == 0) throw new AdapterException("no command given: expected describe or listTargets");
        var options = new Dictionary<string, string>(StringComparer.Ordinal);
        for (var i = 1; i < args.Length; i++)
        {
            if (!args[i].StartsWith("--") || i + 1 >= args.Length) throw new AdapterException($"unexpected argument '{args[i]}'");
            options[args[i]] = args[++i];
        }
        return (args[0], options);
    }

    private static List<string> List(string? value, char separator) =>
        (value ?? "").Split(separator, StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries).ToList();

    private static string? NullIfEmpty(string? value) => string.IsNullOrEmpty(value) ? null : value;
}
