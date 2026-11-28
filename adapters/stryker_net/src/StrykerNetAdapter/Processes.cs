using System.Diagnostics;

namespace StrykerNetAdapter;

/// <summary>A finished process: its exit code and captured output.</summary>
public sealed record ProcessResult(int ExitCode, string Stdout, string Stderr);

/// <summary>Runs an external command to completion; the seam tests replace with a fake.</summary>
public interface IProcessRunner
{
    /// <param name="environment">Variables set for the child; a null value removes the variable.</param>
    ProcessResult Run(string file, IReadOnlyList<string> args, string workingDirectory, IReadOnlyDictionary<string, string?>? environment = null);
}

/// <summary>A failure the adapter reports to the controller as a message and a non-zero exit.</summary>
public sealed class AdapterException(string message) : Exception(message);

/// <summary>Runs real processes, capturing stdout and stderr.</summary>
public sealed class SystemProcessRunner : IProcessRunner
{
    public ProcessResult Run(string file, IReadOnlyList<string> args, string workingDirectory, IReadOnlyDictionary<string, string?>? environment = null)
    {
        var start = new ProcessStartInfo(file)
        {
            WorkingDirectory = workingDirectory,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            UseShellExecute = false,
        };
        foreach (var arg in args) start.ArgumentList.Add(arg);
        foreach (var (key, value) in environment ?? new Dictionary<string, string?>())
            if (value is null) start.Environment.Remove(key);
            else start.Environment[key] = value;
        try
        {
            using var process = Process.Start(start)!;
            var stderr = process.StandardError.ReadToEndAsync();
            var stdout = process.StandardOutput.ReadToEnd();
            process.WaitForExit();
            return new ProcessResult(process.ExitCode, stdout, stderr.Result);
        }
        catch (System.ComponentModel.Win32Exception e)
        {
            return new ProcessResult(127, "", $"{file}: {e.Message}");
        }
    }
}
