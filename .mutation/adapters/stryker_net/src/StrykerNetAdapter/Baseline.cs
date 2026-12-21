namespace StrykerNetAdapter;

/// <summary>
/// Stryker.NET's `--with-baseline` mode, opt-in through `run --baseline-dir`. The mode is experimental
/// and implicitly a `--since` run: it reuses earlier statuses by a git diff against the since-target,
/// not by the inputs the controller hashes. So it is used only where that diff is trustworthy, and
/// every other case runs in full:
/// a work tree with uncommitted changes (the diff's handling of them is unverified), a detached HEAD
/// (the baseline is named by branch), a shallow clone (the since-target may be missing) and a folder
/// that is not a git work tree. The report is kept in `--baseline-dir`, which the controller owns and
/// clears with the settings fingerprint; Stryker reads and writes it under its own output folder.
/// </summary>
public static class Baseline
{
    public const string StrykerFolder = "Baselines";
    public const string ReuseWarning =
        "stryker-net: ran with a baseline; results Stryker.NET reused came from its baseline report, are not counted as reused and are not freshly verified";

    /// <summary>Null when a baseline run is safe; otherwise the reason this run is a full run.</summary>
    public static string? FullRunReason(string root, IProcessRunner runner)
    {
        var inside = runner.Run("git", ["rev-parse", "--is-inside-work-tree"], root);
        if (inside.ExitCode != 0 || inside.Stdout.Trim() != "true") return "the workspace is not a git work tree";
        if (runner.Run("git", ["rev-parse", "--is-shallow-repository"], root).Stdout.Trim() == "true") return "the clone is shallow";
        var branch = runner.Run("git", ["symbolic-ref", "--quiet", "--short", "HEAD"], root);
        if (branch.ExitCode != 0 || branch.Stdout.Trim().Length == 0) return "HEAD is detached";
        var status = runner.Run("git", ["status", "--porcelain"], root);
        if (status.ExitCode != 0) return "git status failed";
        if (status.Stdout.Trim().Length > 0) return "the work tree has uncommitted changes";
        return null;
    }

    public static bool Present(string baselineDir) =>
        Directory.Exists(baselineDir) && Directory.EnumerateFiles(baselineDir, "*", SearchOption.AllDirectories).Any();

    /// <summary>Copies the kept baseline into Stryker's output folder before the run.</summary>
    public static void Seed(string baselineDir, string output) => Copy(baselineDir, Path.Combine(output, StrykerFolder));

    /// <summary>Keeps the baseline Stryker wrote or refreshed.</summary>
    public static void Keep(string output, string baselineDir)
    {
        var written = Path.Combine(output, StrykerFolder);
        if (!Directory.Exists(written)) return;
        if (Directory.Exists(baselineDir)) Directory.Delete(baselineDir, recursive: true);
        Copy(written, baselineDir);
    }

    private static void Copy(string from, string to)
    {
        if (!Directory.Exists(from)) return;
        foreach (var file in Directory.EnumerateFiles(from, "*", SearchOption.AllDirectories))
        {
            var target = Path.Combine(to, Path.GetRelativePath(from, file));
            Directory.CreateDirectory(Path.GetDirectoryName(target)!);
            File.Copy(file, target, overwrite: true);
        }
    }
}
