using System.Diagnostics;
using System.Text;
using Xunit;

namespace StrykerNetAdapter.Tests;

/// <summary>A fact that runs the real Stryker.NET; skipped, not failed, on a machine without `dotnet`.</summary>
public sealed class DotnetFactAttribute : FactAttribute
{
    public DotnetFactAttribute()
    {
        try
        {
            using var p = Process.Start(new ProcessStartInfo("dotnet", "--version") { RedirectStandardOutput = true, UseShellExecute = false })!;
            p.WaitForExit();
            if (p.ExitCode != 0) Skip = "dotnet is not installed";
        }
        catch (System.ComponentModel.Win32Exception)
        {
            Skip = "dotnet is not installed";
        }
    }
}

/// <summary>
/// Runs the adapter against a copy of the test fixture (`tests/fixture`) with the real Stryker.NET (version pinned
/// by `tests/dotnet-tools.json`): the build output it leaves behind and the processes that outlive a kill.
/// </summary>
[Trait("Category", "adapter")]
[Collection(RealStryker.Collection)]
public sealed class ProcessHygieneTests : IDisposable
{
    private const string Marker = "ActiveMutantNotInitValue";
    /// <summary>`adapters/stryker_net/tests`: the fixture solution and the tool manifest that pins Stryker.NET.</summary>
    internal static readonly string TestsDir = Path.GetFullPath(Path.Combine(AppContext.BaseDirectory, "../../../.."));
    private readonly string _dir = Directory.CreateTempSubdirectory("stryker-net-hygiene-").FullName;
    private string Fixture => Path.Combine(_dir, "fixture");

    public ProcessHygieneTests()
    {
        File.Copy(Path.Combine(TestsDir, "dotnet-tools.json"), Path.Combine(_dir, "dotnet-tools.json"));
        Copy(Path.Combine(TestsDir, "fixture"), Fixture);
        Must("dotnet", "tool restore", _dir);
        Must("dotnet", "build Fixture.sln -nodeReuse:false -v q", Fixture);
    }

    [DotnetFact]
    public void After_a_normal_run_no_test_bin_holds_a_mutated_assembly()
    {
        Assert.Equal(0, Adapter().WaitForExitCode());
        Assert.Equal(0, Markers());
    }

    [DotnetFact]
    public void A_killed_run_leaves_no_process_behind_and_cleanup_restores_the_baseline()
    {
        var before = Survivors();
        var run = Adapter();
        var deadline = DateTime.UtcNow.AddMinutes(4);
        while (Markers() == 0 && !run.Process.HasExited && DateTime.UtcNow < deadline) Thread.Sleep(200);
        Assert.True(Markers() > 0, "Stryker never injected a mutated assembly");
        run.Process.Kill(entireProcessTree: true);
        run.Process.WaitForExit();
        Thread.Sleep(3000);

        Assert.Empty(Survivors().Except(before));
        Assert.Equal(0, Run("dotnet", $"\"{AdapterDll}\" cleanup --workspace \"{Fixture}\"", Fixture).Code);
        Assert.Equal(0, Markers());
        foreach (var project in new[] { "tests/Core.Tests", "tests/Integration.Tests" })
        {
            var baseline = Run("dotnet", $"test {project} --no-build", Fixture);
            Assert.True(baseline.Code == 0, baseline.Output);
        }

        Assert.Equal(0, Adapter().WaitForExitCode());
    }

    private static string AdapterDll => Path.Combine(AppContext.BaseDirectory, "stryker-net-adapter.dll");

    private sealed record Started(Process Process, StringBuilder Output)
    {
        public int WaitForExitCode()
        {
            Process.WaitForExit();
            return Process.ExitCode;
        }
    }

    private Started Adapter()
    {
        var run = Path.Combine(_dir, "run");
        var start = new ProcessStartInfo("dotnet")
        {
            WorkingDirectory = Fixture,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            UseShellExecute = false,
        };
        foreach (var a in new[] { AdapterDll, "run", "--workspace", Fixture, "--target", "src/Core/Calculator.cs", "--tests", "", "--jobs", "2",
                     "--events", Path.Combine(run, "events.jsonl"), "--report", Path.Combine(run, "report.json") })
            start.ArgumentList.Add(a);
        var output = new StringBuilder();
        var process = Process.Start(start)!;
        process.OutputDataReceived += (_, e) => { lock (output) output.AppendLine(e.Data); };
        process.ErrorDataReceived += (_, e) => { lock (output) output.AppendLine(e.Data); };
        process.BeginOutputReadLine();
        process.BeginErrorReadLine();
        return new Started(process, output);
    }

    /// <summary>Occurrences of Stryker's mutant switch across the test projects' copies of Core.dll.</summary>
    private int Markers() =>
        Directory.EnumerateFiles(Path.Combine(Fixture, "tests"), "Core.dll", SearchOption.AllDirectories)
            .Where(f => f.Contains($"{Path.DirectorySeparatorChar}bin{Path.DirectorySeparatorChar}"))
            .Sum(f =>
            {
                try { return Count(File.ReadAllBytes(f), Encoding.UTF8.GetBytes(Marker)); }
                catch (IOException) { return 0; }
            });

    private static int Count(byte[] haystack, byte[] needle)
    {
        var count = 0;
        for (var i = 0; i + needle.Length <= haystack.Length; i++)
            if (haystack.AsSpan(i, needle.Length).SequenceEqual(needle)) count++;
        return count;
    }

    /// <summary>Process ids of the kinds a run may leave behind holding locks.</summary>
    private static HashSet<int> Survivors() =>
        new[] { "testhost", "vstest.console", "MSBuild" }.SelectMany(Process.GetProcessesByName)
            .Concat(Process.GetProcessesByName("dotnet").Where(IsBuildNode))
            .Select(p => p.Id).ToHashSet();

    /// <summary>A `dotnet MSBuild.dll /nodemode` worker: its loaded modules include MSBuild.dll.</summary>
    private static bool IsBuildNode(Process p)
    {
        try { return !p.HasExited && p.Modules.Cast<ProcessModule>().Any(m => string.Equals(m.ModuleName, "MSBuild.dll", StringComparison.OrdinalIgnoreCase)); }
        catch (Exception e) when (e is InvalidOperationException or System.ComponentModel.Win32Exception) { return false; }
    }

    internal static (int Code, string Output) Run(string file, string args, string cwd)
    {
        var start = new ProcessStartInfo(file, args) { WorkingDirectory = cwd, RedirectStandardOutput = true, RedirectStandardError = true, UseShellExecute = false };
        start.Environment["MSBUILDDISABLENODEREUSE"] = "1";
        using var p = Process.Start(start)!;
        var err = p.StandardError.ReadToEndAsync();
        var output = p.StandardOutput.ReadToEnd();
        p.WaitForExit();
        return (p.ExitCode, output + err.Result);
    }

    internal static void Must(string file, string args, string cwd)
    {
        var (code, output) = Run(file, args, cwd);
        if (code != 0) throw new InvalidOperationException($"{file} {args} failed: {output}");
    }

    internal static void Copy(string from, string to)
    {
        foreach (var dir in Directory.EnumerateDirectories(from, "*", SearchOption.AllDirectories))
        {
            var rel = Path.GetRelativePath(from, dir);
            if (rel.Split(Path.DirectorySeparatorChar).Any(s => s is "bin" or "obj" or "StrykerOutput")) continue;
            Directory.CreateDirectory(Path.Combine(to, rel));
        }
        Directory.CreateDirectory(to);
        foreach (var file in Directory.EnumerateFiles(from, "*", SearchOption.AllDirectories))
        {
            var rel = Path.GetRelativePath(from, file);
            if (rel.Split(Path.DirectorySeparatorChar).Any(s => s is "bin" or "obj" or "StrykerOutput")) continue;
            File.Copy(file, Path.Combine(to, rel));
        }
    }

    public void Dispose()
    {
        Run("dotnet", "build-server shutdown", _dir);
        try { Directory.Delete(_dir, recursive: true); } catch (IOException) { } catch (UnauthorizedAccessException) { }
    }
}

/// <summary>Real Stryker.NET runs share one collection: run in parallel, one's processes read as another's survivors.</summary>
public static class RealStryker
{
    public const string Collection = "real Stryker.NET";
}
