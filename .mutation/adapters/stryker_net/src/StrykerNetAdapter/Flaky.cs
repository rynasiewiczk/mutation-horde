using System.Xml.Linq;

namespace StrykerNetAdapter;

/// <summary>What a test did in one Unmutated test run; skipped and inconclusive tests did not run.</summary>
public enum TestOutcome { Passed, Failed, NotRun }

/// <summary>The outcomes one `dotnet test` run wrote, by test name (`Namespace.Class.Method`), and whether the run was aborted.</summary>
public sealed record TrxRun(IReadOnlyDictionary<string, TestOutcome> Outcomes, bool Aborted);

/// <summary>Reads Visual Studio test result (TRX) files.</summary>
public static class Trx
{
    private static readonly XNamespace Ns = "http://microsoft.com/schemas/VisualStudio/TeamTest/2010";

    /// <summary>
    /// Outcomes by test name. Every row of a data-driven test shares one name; a failed row fails the name, and a
    /// row that ran passes it. A missing or malformed file is an <see cref="AdapterException"/> naming it, and so is an empty one
    /// unless <paramref name="allowEmpty"/> (a project whose filter matched no test writes one).
    /// </summary>
    public static TrxRun Parse(string path, bool allowEmpty = false)
    {
        if (!File.Exists(path)) throw new AdapterException($"{path}: no TRX file was written");
        XDocument doc;
        try { doc = XDocument.Load(path); }
        catch (System.Xml.XmlException e) { throw new AdapterException($"{path} is not valid XML: {e.Message}"); }

        var names = doc.Descendants(Ns + "UnitTest")
            .Where(u => u.Attribute("id") is not null && u.Element(Ns + "TestMethod") is not null)
            .GroupBy(u => (string)u.Attribute("id")!, StringComparer.OrdinalIgnoreCase)
            .ToDictionary(g => g.Key, g =>
            {
                var method = g.First().Element(Ns + "TestMethod")!;
                var cls = (string?)method.Attribute("className");
                var name = (string?)method.Attribute("name") ?? "";
                return string.IsNullOrEmpty(cls) ? name : $"{cls}.{name}";
            }, StringComparer.OrdinalIgnoreCase);

        var outcomes = new Dictionary<string, TestOutcome>(StringComparer.Ordinal);
        foreach (var result in doc.Descendants(Ns + "UnitTestResult").Where(r => !r.Descendants(Ns + "UnitTestResult").Any()))
        {
            var id = (string?)result.Attribute("testId") ?? "";
            var name = names.TryGetValue(id, out var known) ? known : (string?)result.Attribute("testName") ?? id;
            var outcome = Map((string?)result.Attribute("outcome"));
            outcomes[name] = outcomes.TryGetValue(name, out var seen) ? Worst(seen, outcome) : outcome;
        }
        if (outcomes.Count == 0 && !allowEmpty) throw new AdapterException($"{path} holds no test results");
        var summary = (string?)doc.Descendants(Ns + "ResultSummary").FirstOrDefault()?.Attribute("outcome");
        return new TrxRun(outcomes, string.Equals(summary, "Aborted", StringComparison.OrdinalIgnoreCase));
    }

    /// <summary>One run's outcomes from several test projects' files; a name seen twice keeps its worst outcome.</summary>
    public static TrxRun Merge(IEnumerable<TrxRun> runs)
    {
        var merged = new Dictionary<string, TestOutcome>(StringComparer.Ordinal);
        var aborted = false;
        foreach (var run in runs)
        {
            aborted |= run.Aborted;
            foreach (var (name, outcome) in run.Outcomes)
                merged[name] = merged.TryGetValue(name, out var seen) ? Worst(seen, outcome) : outcome;
        }
        return new TrxRun(merged, aborted);
    }

    private static TestOutcome Map(string? trx) => trx switch
    {
        "Passed" or "Completed" or "Warning" or "PassedButRunAborted" => TestOutcome.Passed,
        "Failed" or "Error" or "Timeout" or "Aborted" or "Disconnected" or "NotRunnable" => TestOutcome.Failed,
        _ => TestOutcome.NotRun,
    };

    private static TestOutcome Worst(TestOutcome a, TestOutcome b) =>
        a == TestOutcome.Failed || b == TestOutcome.Failed ? TestOutcome.Failed
        : a == TestOutcome.Passed || b == TestOutcome.Passed ? TestOutcome.Passed
        : TestOutcome.NotRun;
}

/// <summary>One Unmutated test run: its `dotnet test` exit code and the outcomes it wrote, null when it wrote none.</summary>
public sealed record UnmutatedRun(int ExitCode, TrxRun? Trx)
{
    /// <summary>Exited non-zero without naming a failing test, or was aborted: its outcomes do not describe the tests.</summary>
    public bool Crashed => ExitCode != 0 && (Trx is null || Trx.Aborted || !Trx.Outcomes.Values.Contains(TestOutcome.Failed));
}

/// <summary>What a shard's Unmutated test runs add up to.</summary>
public sealed record UnmutatedVerdict(bool Green, IReadOnlyList<string> Flaky, IReadOnlyList<string> Warnings, IReadOnlyList<string> Failures, bool AllCrashed = false);

/// <summary>Compares Unmutated test runs. A test whose outcome differs between runs, or that ran in only one, is flaky; one that failed in every usable run makes the baseline red.</summary>
public static class FlakyComparison
{
    public static UnmutatedVerdict Combine(IReadOnlyList<UnmutatedRun> runs)
    {
        var warnings = runs.Select((r, i) => (r, n: i + 1)).Where(x => x.r.Crashed)
            .Select(x => $"Unmutated test run {x.n} crashed (exit code {x.r.ExitCode}, no failing test named); dropped from the flaky comparison").ToList();
        var usable = runs.Where(r => !r.Crashed).ToList();
        if (usable.Count == 0) return new UnmutatedVerdict(false, [], warnings, [], AllCrashed: true);
        if (usable.Count == 1)
        {
            var only = usable[0];
            return only.ExitCode != 0
                ? new UnmutatedVerdict(false, [], warnings, FailedNames(only.Trx!))
                : new UnmutatedVerdict(true, [], warnings, []);
        }
        var unreadable = runs.Select((r, i) => (r, n: i + 1)).Where(x => !x.r.Crashed && x.r.Trx is null).ToList();
        if (unreadable.Count > 0)
        {
            warnings.AddRange(unreadable.Select(x => $"Unmutated test run {x.n} wrote no readable test report; flaky test detection is off"));
            return new UnmutatedVerdict(true, [], warnings, []);
        }
        var first = usable[0].Trx!.Outcomes;
        var flaky = new SortedSet<string>(StringComparer.Ordinal);
        HashSet<string>? failures = null;
        foreach (var run in usable.Skip(1))
        {
            var other = run.Trx!.Outcomes;
            var failed = new HashSet<string>(StringComparer.Ordinal);
            foreach (var name in first.Keys.Union(other.Keys))
            {
                var a = first.GetValueOrDefault(name, TestOutcome.NotRun);
                var b = other.GetValueOrDefault(name, TestOutcome.NotRun);
                if (a != b) flaky.Add(name);
                else if (a == TestOutcome.Failed) failed.Add(name);
            }
            if (failures is null) failures = failed;
            else failures.IntersectWith(failed);
        }
        return failures!.Count > 0
            ? new UnmutatedVerdict(false, [], warnings, [.. failures.Order(StringComparer.Ordinal)])
            : new UnmutatedVerdict(true, [.. flaky], warnings, []);
    }

    private static IReadOnlyList<string> FailedNames(TrxRun run) =>
        [.. run.Outcomes.Where(o => o.Value == TestOutcome.Failed).Select(o => o.Key).Order(StringComparer.Ordinal)];
}
