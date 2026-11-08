using System.Text.Json;

namespace StrykerNetAdapter;

/// <summary>Entry point: `describe --workspace DIR [--target-framework TFM]`.</summary>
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
                default:
                    throw new AdapterException($"unknown command '{command}': expected describe");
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
        if (args.Length == 0) throw new AdapterException("no command given: expected describe");
        var options = new Dictionary<string, string>(StringComparer.Ordinal);
        for (var i = 1; i < args.Length; i++)
        {
            if (!args[i].StartsWith("--") || i + 1 >= args.Length) throw new AdapterException($"unexpected argument '{args[i]}'");
            options[args[i]] = args[++i];
        }
        return (args[0], options);
    }

    private static string? NullIfEmpty(string? value) => string.IsNullOrEmpty(value) ? null : value;
}
