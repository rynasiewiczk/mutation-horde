using System.Text.RegularExpressions;

namespace StrykerNetAdapter;

/// <summary>
/// Finding the installed Stryker.NET version and checking it against the floor. `dotnet stryker --version`
/// is not a version query, so the version comes from `dotnet tool list` before a run and from the run
/// banner (`Version: x.y.z`) during one; the banner is the truth.
/// </summary>
public static partial class StrykerVersion
{
    /// <summary>The oldest version the adapter was tested against.</summary>
    public static readonly Version Floor = new(5, 0, 0);

    public const string PackageId = "dotnet-stryker";

    /// <summary>
    /// The version of a local tool (manifest at or above <paramref name="root"/>), else of a global one;
    /// throws when neither is installed. The output's header row is localised, so only the package row is read.
    /// </summary>
    public static string Installed(IProcessRunner runner, string root)
    {
        foreach (var scope in new[] { "--local", "-g" })
        {
            var result = runner.Run("dotnet", ["tool", "list", scope], root);
            if (result.ExitCode != 0) continue;
            var match = ToolListRow().Match(result.Stdout);
            if (match.Success) return match.Groups[1].Value;
        }
        throw new AdapterException(
            $"{PackageId} is not installed: install it with `dotnet tool install {PackageId}` (add --global for a global tool), version {Floor} or newer");
    }

    /// <summary>The version printed in a run's banner, or null when the log has none.</summary>
    public static string? FromBanner(string log)
    {
        var match = BannerVersion().Match(log);
        return match.Success ? match.Groups[1].Value : null;
    }

    public static bool IsSupported(string version) => Version.TryParse(version, out var parsed) && parsed >= Floor;

    /// <summary>Fails when the banner names a version below <see cref="Floor"/>; a missing banner returns a warning.</summary>
    public static string? RequireSupportedBanner(string log)
    {
        var version = FromBanner(log);
        if (version is null) return "Stryker.NET logged no version banner; the run's version is unchecked";
        if (!IsSupported(version))
            throw new AdapterException($"Stryker.NET {version} is older than the supported {Floor}: run `dotnet tool update {PackageId}`");
        return null;
    }

    [GeneratedRegex(@"^dotnet-stryker\s+(\d+\.\d+\.\d+)", RegexOptions.Multiline | RegexOptions.IgnoreCase)]
    private static partial Regex ToolListRow();

    [GeneratedRegex(@"Version:\s*(\d+\.\d+\.\d+)")]
    private static partial Regex BannerVersion();
}
