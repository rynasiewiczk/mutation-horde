namespace StrykerNetAdapter;

/// <summary>
/// The Unmutated test runs: `dotnet test` N times on the run's test projects before Stryker.NET starts, to name flaky
/// tests and to stop on a red suite. Each run uses the filter and framework Stryker.NET gets and writes one TRX file
/// per test project into the adapter's scratch directory.
/// </summary>
public static class UnmutatedRuns
{
    /// <summary>The run count from `MUTATION_BASELINE_RUNS`: absent or 1 is one (Stryker's own initial run); a value below 1 or not a number warns and is one.</summary>
    public static int Count(string? raw, Action<string> warn)
    {
        if (raw is null) return 1;
        if (int.TryParse(raw.Trim(), out var n) && n >= 1) return n;
        warn($"{Run.BaselineRunsEnvName} must be a whole number >= 1, not '{raw}': no Unmutated test runs beyond Stryker.NET's own initial run");
        return 1;
    }

    public static UnmutatedVerdict Execute(StrykerTarget target, string root, string scratchDirectory, string? filter, string? configuration,
        int count, IProcessRunner runner, TextWriter log)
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
                var result = runner.Run("dotnet", args, Resolution.WorkingDirectory(target, root), Cleanup.Environment);
                log.Write(result.Stdout);
                log.Write(result.Stderr);
                exit = exit != 0 ? exit : result.ExitCode;
            }
            runs.Add(new UnmutatedRun(exit, Read(files, exit)));
        }
        return FlakyComparison.Combine(runs);
    }

    /// <summary>One run's outcomes; null when a non-zero run wrote a TRX file short. A zero run with a file missing is a setup error.</summary>
    private static TrxRun? Read(IReadOnlyList<string> files, int exit)
    {
        if (exit != 0 && files.Any(f => !File.Exists(f))) return null;
        return Trx.Merge(files.Select(Trx.Parse));
    }
}
