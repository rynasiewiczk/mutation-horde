using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace StrykerNetAdapter;

/// <summary>
/// What one Stryker.NET run mutates and tests: the target's source project, the VSTest projects that
/// reach it (MTP ones are skipped by Stryker.NET 5.0.0 and listed apart), the framework to build, and
/// the `test-case-filter` built from the run's selected test files.
/// </summary>
public sealed record StrykerTarget(
    ProjectInfo Source,
    IReadOnlyList<ProjectInfo> TestProjects,
    IReadOnlyList<ProjectInfo> SkippedMtp,
    string? TargetFramework,
    string? TestCaseFilter);

/// <summary>
/// Turns a target file into Stryker.NET arguments. Runs use project mode (`-p` plus one `-tp` per
/// test project, no `-s`), because `-tp` is ignored in solution mode.
/// </summary>
public static partial class Resolution
{
    public const string ConfigFileName = "stryker-config.json";

    public static StrykerTarget Resolve(SolutionModel model, string target, string? targetFramework, IReadOnlyList<string> tests)
    {
        var source = model.SourceProjects
            .Where(p => target.StartsWith(Folder(p) + "/", StringComparison.OrdinalIgnoreCase) || string.Equals(target, Folder(p), StringComparison.OrdinalIgnoreCase) || Folder(p).Length == 0)
            .OrderByDescending(p => Folder(p).Length)
            .FirstOrDefault()
            ?? throw new AdapterException($"{target} is not in a C# source project");
        var reaching = model.TestProjectsReaching(source);
        var vstest = reaching.Where(p => !p.IsMtp).ToList();
        var mtp = reaching.Where(p => p.IsMtp).ToList();
        if (vstest.Count == 0 && mtp.Count > 0)
            throw new AdapterException(
                $"{target} is tested only by Microsoft.Testing.Platform projects, which Stryker.NET does not run: {string.Join(", ", mtp.Select(p => p.Path))}");
        var framework = Framework(source, vstest, targetFramework);

        var classes = tests
            .Where(t => vstest.Any(p => t.StartsWith(Folder(p) + "/", StringComparison.OrdinalIgnoreCase)))
            .SelectMany(t => ClassNames(model.Root, t))
            .Distinct()
            .Order(StringComparer.Ordinal)
            .ToList();
        var filter = classes.Count == 0 ? null : string.Join('|', classes.Select(c => $"FullyQualifiedName~{c}"));
        return new StrykerTarget(source, vstest, mtp, framework, filter);
    }

    /// <summary>The run's working directory: the first test project's folder, as project mode needs.</summary>
    public static string WorkingDirectory(StrykerTarget target, string root) =>
        Path.Combine(root, Folder(target.TestProjects.Count > 0 ? target.TestProjects[0] : target.Source));

    /// <summary>Stryker.NET arguments; writes the `-f` config file into <paramref name="outputDir"/> when a filter, an ignore list or a user config applies.</summary>
    public static List<string> Arguments(StrykerTarget target, string root, string outputDir, IReadOnlyList<string>? ignoreMutations = null, Action<string>? warn = null, IgnoreRules? rules = null, string? liveUrl = null)
    {
        var args = new List<string> { "-p", target.Source.FileName };
        foreach (var test in target.TestProjects) args.AddRange(["-tp", Path.GetFullPath(Path.Combine(root, test.Path))]);
        if (target.TargetFramework is { } tfm) args.AddRange(["--target-framework", tfm]);
        var ignore = ignoreMutations ?? [];
        var user = ConfigMerge.ReadUser(WorkingDirectory(target, root));
        foreach (var exclude in ConfigMerge.ExcludePatterns(user)) args.AddRange(["-m", exclude]);
        // Mutator-filtered rules are not given to Stryker.NET (it cannot filter by mutator here); see RuleAttribution.
        var excludeGlobs = rules is null ? [] : RuleAttribution.ExcludeGlobs(rules, Folder(target.Source));
        var ignoreMethods = rules is null ? [] : RuleAttribution.IgnoreMethods(rules);
        foreach (var glob in excludeGlobs) args.AddRange(["-m", "!" + glob]);
        if (target.TestCaseFilter is not null || ignore.Count > 0 || user is not null || ignoreMethods.Count > 0 || liveUrl is not null)
        {
            Directory.CreateDirectory(outputDir);
            var config = Path.GetFullPath(Path.Combine(outputDir, ConfigFileName));
            var settings = new JsonObject();
            if (target.TestCaseFilter is { } filter) settings["test-case-filter"] = filter;
            if (ignore.Count > 0) settings["ignore-mutations"] = new JsonArray(ignore.Select(i => (JsonNode)i!).ToArray());
            if (ignoreMethods.Count > 0) settings["ignore-methods"] = new JsonArray(ignoreMethods.Select(m => (JsonNode)m!).ToArray());
            ConfigMerge.Apply(settings, user, warn ?? (_ => { }));
            // After the merge, which refuses a user dashboard-url: this one is the adapter's own loopback endpoint.
            if (liveUrl is not null)
            {
                // No project-info: a project version would switch Stryker.NET's baseline mode on; the empty name only makes the paths end in `//`.
                settings["dashboard-url"] = liveUrl;
            }
            var json = new JsonObject { ["stryker-config"] = settings };
            File.WriteAllText(config, json.ToJsonString(), new System.Text.UTF8Encoding(false));
            args.AddRange(["-f", config]);
        }
        return args;
    }

    /// <summary>
    /// Stryker.NET falls back to another framework with only a warning; a differing `Picking` fails the run.
    /// A missing `Picking` line cannot confirm the framework, so it returns a warning.
    /// </summary>
    public static string? RequirePickedFramework(string log, string? requested)
    {
        if (requested is null) return null;
        var picked = PickingPattern().Match(log);
        if (!picked.Success) return $"Stryker.NET did not log which target framework it built; requested {requested}";
        if (picked.Success && !string.Equals(picked.Groups[1].Value, requested, StringComparison.OrdinalIgnoreCase))
            throw new AdapterException($"Stryker.NET built {picked.Groups[1].Value} instead of the requested target framework {requested}");
        return null;
    }

    private static string? Framework(ProjectInfo source, IReadOnlyList<ProjectInfo> tests, string? answer)
    {
        if (source.TargetFrameworks.Count <= 1) return null;
        var frameworks = string.Join(';', source.TargetFrameworks);
        if (answer is null)
            throw new AdapterException($"{source.Path} targets {frameworks}; answer targetFramework to pick one");
        if (!source.TargetFrameworks.Contains(answer, StringComparer.OrdinalIgnoreCase))
            throw new AdapterException($"{source.Path} targets {frameworks}, not the targetFramework answer {answer}");
        foreach (var test in tests.Where(t => !t.TargetFrameworks.Contains(answer, StringComparer.OrdinalIgnoreCase)))
            throw new AdapterException($"test project {test.Path} targets {string.Join(';', test.TargetFrameworks)}, not the targetFramework answer {answer}");
        return answer;
    }

    /// <summary>`Namespace.Class` for each class declared in a test file; the file name when none parses.</summary>
    private static IEnumerable<string> ClassNames(string root, string file)
    {
        var path = Path.Combine(root, file);
        if (!File.Exists(path)) return [Path.GetFileNameWithoutExtension(file)];
        var text = File.ReadAllText(path);
        var ns = NamespacePattern().Match(text);
        var classes = ClassPattern().Matches(text).Select(m => m.Groups[1].Value).ToList();
        if (classes.Count == 0) classes.Add(Path.GetFileNameWithoutExtension(file));
        return classes.Select(c => ns.Success ? $"{ns.Groups[1].Value}.{c}" : c);
    }

    public static string Folder(ProjectInfo project) =>
        project.Path.Contains('/') ? project.Path[..project.Path.LastIndexOf('/')] : "";

    [GeneratedRegex(@"\bnamespace\s+([\w.]+)")]
    private static partial Regex NamespacePattern();

    [GeneratedRegex(@"\bclass\s+(\w+)")]
    private static partial Regex ClassPattern();

    [GeneratedRegex(@"Picking (\S+)")]
    private static partial Regex PickingPattern();
}
