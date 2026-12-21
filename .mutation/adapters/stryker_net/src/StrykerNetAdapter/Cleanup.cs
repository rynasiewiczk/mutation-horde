namespace StrykerNetAdapter;

/// <summary>
/// Restores the build output after a run. Stryker.NET injects the mutated assembly into every referencing
/// test project's `bin/`, and a killed run leaves it there; a plain build copies the real one back (spike).
/// Runs without node reuse, so no MSBuild node outlives it holding `obj/`/`bin/` locks.
/// </summary>
public static class Cleanup
{
    public const string FailedWarning = "cleanup build failed: bin/ may still hold a mutated assembly; rebuild";

    public static readonly IReadOnlyDictionary<string, string?> Environment =
        new Dictionary<string, string?> { ["MSBUILDDISABLENODEREUSE"] = "1" };

    /// <summary>The environment of a Stryker.NET run: a dashboard API key inherited from the parent must not reach it.</summary>
    public static readonly IReadOnlyDictionary<string, string?> StrykerEnvironment =
        new Dictionary<string, string?> { ["MSBUILDDISABLENODEREUSE"] = "1", ["STRYKER_DASHBOARD_API_KEY"] = null };

    public const string LoopbackNoProxy = "localhost,127.0.0.1,::1";
    public const string ClosedProxy = "http://127.0.0.1:1";

    /// <summary>
    /// A Live events run's environment: every request goes through an environment proxy on a closed loopback port, with
    /// loopback exempt, so the real-time reporter reaches the adapter's endpoint and any other outbound call fails. Forcing the
    /// environment proxy also stops .NET from falling back to a Windows system or PAC proxy.
    /// </summary>
    public static IReadOnlyDictionary<string, string?> LiveEnvironment { get; } = BuildLiveEnvironment();

    private static Dictionary<string, string?> BuildLiveEnvironment()
    {
        var env = new Dictionary<string, string?>(StrykerEnvironment);
        foreach (var name in new[] { "HTTP_PROXY", "HTTPS_PROXY", "http_proxy", "https_proxy" }) env[name] = ClosedProxy;
        foreach (var name in new[] { "ALL_PROXY", "all_proxy" }) env[name] = null;
        env["NO_PROXY"] = LoopbackNoProxy;
        env["no_proxy"] = LoopbackNoProxy;
        return env;
    }

    /// <summary>Builds the root solution, or each test project in a solution-less Workspace; null on success, else the warning.</summary>
    public static string? Rebuild(string root, IProcessRunner runner)
    {
        var failures = new List<string>();
        foreach (var target in BuildTargets(root))
        {
            var result = runner.Run("dotnet", ["build", target, "-nodeReuse:false"], root, Environment);
            if (result.ExitCode != 0) failures.Add($"{target}: {LastLine(result.Stdout + "\n" + result.Stderr) ?? $"exit code {result.ExitCode}"}");
        }
        return failures.Count == 0 ? null : $"{FailedWarning} ({string.Join("; ", failures)})";
    }

    private static IEnumerable<string> BuildTargets(string root)
    {
        var solution = new[] { "*.sln", "*.slnx" }
            .SelectMany(p => Directory.EnumerateFiles(root, p))
            .Order(StringComparer.Ordinal)
            .FirstOrDefault();
        if (solution is not null) return [Path.GetFullPath(solution)];
        return SolutionModel.Load(root).Projects.Where(p => p.IsTest)
            .Select(p => Path.GetFullPath(Path.Combine(root, p.Path)));
    }

    private static string? LastLine(string output) =>
        output.Split('\n', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
            .LastOrDefault(l => l.Contains("error", StringComparison.OrdinalIgnoreCase))
        ?? output.Split('\n', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries).LastOrDefault();
}
