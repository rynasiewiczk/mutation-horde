namespace StrykerNetAdapter;

/// <summary>
/// The Unmutated test runs: `dotnet test` N times on the run's test projects before Stryker.NET starts, to name flaky
/// tests and to stop on a red suite. Each run uses the filter and framework Stryker.NET gets and writes one TRX file
/// per test project into the adapter's scratch directory.
/// </summary>
public static class UnmutatedRuns
{
    /// <summary>Set to 1 in the environment of every Unmutated test run, and of nothing else, so a fixture test can flip only there.</summary>
    public const string MarkerEnvName = "MUTATION_UNMUTATED_RUN";

    private static readonly IReadOnlyDictionary<string, string?> TestEnvironment =
        new Dictionary<string, string?>(Cleanup.Environment) { [MarkerEnvName] = "1" };

    /// <summary>The run count from `MUTATION_BASELINE_RUNS`: absent or 1 is one (Stryker's own initial run); a value below 1 or not a number warns and is one.</summary>
    public static int Count(string? raw, Action<string> warn)
    {
        if (raw is null) return 1;
        if (int.TryParse(raw.Trim(), out var n) && n >= 1) return n;
        warn($"{Run.BaselineRunsEnvName} must be a whole number >= 1, not '{raw}': no Unmutated test runs beyond Stryker.NET's own initial run");
        return 1;
    }

    private static readonly IReadOnlyDictionary<string, string?> LiveTestEnvironment =
        new Dictionary<string, string?>(Cleanup.LiveEnvironment) { [MarkerEnvName] = "1" };

    /// <param name="live">A Live events run: the tests run under the same forced proxy as the mutation run, so a test the proxy breaks fails here, where it stops the run, rather than being dropped by Stryker.NET's initial run.</param>
    public static UnmutatedVerdict Execute(StrykerTarget target, string root, string scratchDirectory, string? filter, string? configuration,
        int count, IProcessRunner runner, TextWriter log, bool live = false)
    {
        if (Directory.Exists(scratchDirectory)) Directory.Delete(scratchDirectory, recursive: true);
        Directory.CreateDirectory(scratchDirectory);
        var runs = new List<UnmutatedRun>();
        for (var run = 1; run <= count; run++)
        {
            var exit = 0;
            var files = new List<string>();
            for (var i = 0; i < target.TestProjects.Count; i++)
            {
                var project = Path.GetFullPath(Path.Combine(root, target.TestProjects[i].Path));
                var trx = Path.Combine(scratchDirectory, $"run{run}_{i + 1}.trx");
                files.Add(trx);
                var args = new List<string> { "test", project, "--nologo", "--results-directory", scratchDirectory, "--logger", $"trx;LogFileName={trx}" };
                if (target.TargetFramework is { } tfm) args.AddRange(["--framework", tfm]);
                if (configuration is { Length: > 0 }) args.AddRange(["-c", configuration]);
                if (filter is { Length: > 0 }) args.AddRange(["--filter", filter]);
                var result = runner.Run("dotnet", args, Resolution.WorkingDirectory(target, root), live ? LiveTestEnvironment : TestEnvironment);
                log.Write(result.Stdout);
                log.Write(result.Stderr);
                exit = exit != 0 ? exit : result.ExitCode;
            }
            runs.Add(new UnmutatedRun(exit, Read(files, exit)));
        }
        return FlakyComparison.Combine(runs);
    }

    /// <summary>
    /// One run's outcomes. A non-zero run whose files are missing or unreadable crashed (null). A zero run with a missing or
    /// malformed file, or in which no project ran a test, is a setup error; one project running nothing is fine.
    /// </summary>
    private static TrxRun? Read(IReadOnlyList<string> files, int exit)
    {
        TrxRun merged;
        try { merged = Trx.Merge(files.Select(f => Trx.Parse(f, allowEmpty: true))); }
        catch (AdapterException) when (exit != 0) { return null; }
        if (merged.Outcomes.Count > 0) return merged;
        if (exit != 0) return null;
        throw new AdapterException($"the Unmutated test run found no test results in {string.Join(", ", files)}");
    }
}
