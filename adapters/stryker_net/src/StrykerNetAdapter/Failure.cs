using System.Text.RegularExpressions;

namespace StrykerNetAdapter;

/// <summary>Reads why a Stryker.NET run ended without results, from its console log.</summary>
public static partial class Failure
{
    /// <summary>A one-line reason for a non-zero exit: baseline, build, or the last error line logged.</summary>
    public static string Reason(string log, int exitCode)
    {
        var lines = log.Split('\n', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        if (lines.FirstOrDefault(l => Baseline().IsMatch(l)) is { } baseline) return $"baseline tests fail: {baseline}";
        if (lines.FirstOrDefault(l => Build().IsMatch(l)) is { } build)
        {
            var compiler = lines.FirstOrDefault(l => CompilerError().IsMatch(l));
            return $"build failed before mutation: {compiler ?? build}";
        }
        var last = lines.LastOrDefault(l => ErrorLine().IsMatch(l));
        return last is null
            ? $"Stryker.NET exited with code {exitCode}"
            : $"Stryker.NET exited with code {exitCode}: {last}";
    }

    /// <summary>The log says the initial test run failed: a red suite, not a broken tool. "No test has been detected" is a setup problem and stays an error.</summary>
    public static bool IsBaselineFailure(string log) => InitialRunFailed().IsMatch(log);

    /// <summary>Stryker.NET found nothing to mutate and wrote no report: an empty run, not an error.</summary>
    public static bool NoMutants(string log) => NoMutantsPattern().IsMatch(log);

    [GeneratedRegex(@"initial test ?run failed", RegexOptions.IgnoreCase)]
    private static partial Regex InitialRunFailed();

    [GeneratedRegex(@"initial test ?run failed|no test (result|has been detected)", RegexOptions.IgnoreCase)]
    private static partial Regex Baseline();

    [GeneratedRegex(@"build failed|failed to build", RegexOptions.IgnoreCase)]
    private static partial Regex Build();

    [GeneratedRegex(@"error (CS|MSB|NU)\d+")]
    private static partial Regex CompilerError();

    [GeneratedRegex(@"\[(ERR|FTL)\]|Unhandled exception|Exception:")]
    private static partial Regex ErrorLine();

    [GeneratedRegex(@"mutant-free world|no mutants (found|to test)", RegexOptions.IgnoreCase)]
    private static partial Regex NoMutantsPattern();
}
