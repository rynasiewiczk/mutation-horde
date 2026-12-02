using System.Xml.Linq;

namespace StrykerNetAdapter;

public enum ProjectLanguage { CSharp, FSharp, VisualBasic }

/// <summary>
/// One project file as read from its XML, without MSBuild evaluation. <see cref="Path"/> is
/// workspace-relative with `/` separators; <see cref="References"/> and <see cref="Compiles"/> (explicit
/// `Compile Include` items, such as linked files) are resolved the same way.
/// </summary>
public sealed record ProjectInfo(
    string Path,
    ProjectLanguage Language,
    IReadOnlyList<string> TargetFrameworks,
    IReadOnlyList<string> References,
    bool IsTest,
    bool IsMtp,
    IReadOnlyList<string> Compiles,
    string? Opaque = null)
{
    public string FileName => System.IO.Path.GetFileName(Path);
}

/// <summary>The projects under a Workspace root and the `ProjectReference` graph between them.</summary>
public sealed class SolutionModel
{
    private static readonly string[] SkippedDirectories = ["bin", "obj", "StrykerOutput", "node_modules", "TestResults"];
    private static readonly string[] MtpPackages = ["xunit.v3", "TUnit"];
    private static readonly string[] TestPackages = ["Microsoft.NET.Test.Sdk", .. MtpPackages];

    public string Root { get; }
    public IReadOnlyList<ProjectInfo> Projects { get; }

    /// <summary>Workspace-relative paths of project files that could not be parsed; empty unless loaded with `lenient`.</summary>
    public IReadOnlyList<string> Unloadable { get; }

    private SolutionModel(string root, IReadOnlyList<ProjectInfo> projects, IReadOnlyList<string> unloadable)
    {
        Root = root;
        Projects = projects;
        Unloadable = unloadable;
    }

    /// <summary>A project that is not well-formed XML throws, unless <paramref name="lenient"/>, which lists it in <see cref="Unloadable"/> instead.</summary>
    public static SolutionModel Load(string root, bool lenient = false)
    {
        var full = System.IO.Path.GetFullPath(root);
        var projects = new List<ProjectInfo>();
        var unloadable = new List<string>();
        foreach (var path in Files(full, "*.csproj", "*.fsproj", "*.vbproj"))
        {
            try { projects.Add(Read(full, path)); }
            catch (System.Xml.XmlException) when (lenient) { unloadable.Add(path); }
        }
        return new SolutionModel(full, projects.OrderBy(p => p.Path, StringComparer.Ordinal).ToList(),
            unloadable.Order(StringComparer.Ordinal).ToList());
    }

    /// <summary>
    /// Workspace-relative `/` paths of the files matching <paramref name="patterns"/>, skipping build
    /// output and the other workspaces' roots the controller passed in <see cref="NestedRoots.Variable"/>.
    /// </summary>
    public static IEnumerable<string> Files(string root, params string[] patterns) =>
        Files(root, NestedRoots.FromEnvironment(), patterns);

    /// <summary>As <see cref="Files(string, string[])"/>, skipping the workspace-relative `/` folders in <paramref name="skipped"/>.</summary>
    public static IEnumerable<string> Files(string root, IReadOnlySet<string> skipped, params string[] patterns)
    {
        var pending = new Stack<string>([root]);
        while (pending.Count > 0)
        {
            var directory = pending.Pop();
            foreach (var pattern in patterns)
                foreach (var file in Directory.EnumerateFiles(directory, pattern))
                    yield return Relative(root, file);
            foreach (var child in Directory.EnumerateDirectories(directory))
            {
                var name = System.IO.Path.GetFileName(child);
                if (!name.StartsWith('.') && !SkippedDirectories.Contains(name, StringComparer.OrdinalIgnoreCase) && !skipped.Contains(Relative(root, child))) pending.Push(child);
            }
        }
    }

    public IEnumerable<ProjectInfo> SourceProjects => Projects.Where(p => p.Language == ProjectLanguage.CSharp && !p.IsTest);

    /// <summary>The test projects whose `ProjectReference` closure reaches <paramref name="source"/>, by path.</summary>
    public IReadOnlyList<ProjectInfo> TestProjectsReaching(ProjectInfo source) =>
        Projects.Where(p => p.IsTest && Reaches(p, source.Path)).ToList();

    private bool Reaches(ProjectInfo from, string target)
    {
        var byPath = Projects.ToDictionary(p => p.Path, StringComparer.OrdinalIgnoreCase);
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var pending = new Stack<string>(from.References);
        while (pending.Count > 0)
        {
            var path = pending.Pop();
            if (!seen.Add(path)) continue;
            if (string.Equals(path, target, StringComparison.OrdinalIgnoreCase)) return true;
            if (byPath.TryGetValue(path, out var next)) foreach (var reference in next.References) pending.Push(reference);
        }
        return false;
    }

    private static ProjectInfo Read(string root, string relative)
    {
        var path = System.IO.Path.Combine(root, relative);
        var document = XDocument.Load(path);
        var elements = document.Descendants().ToList();
        string? Property(string name) => elements.LastOrDefault(e => e.Name.LocalName == name)?.Value.Trim();
        IEnumerable<string> Items(string name) => elements.Where(e => e.Name.LocalName == name)
            .Select(e => (string?)e.Attribute("Include")).OfType<string>()
            .SelectMany(include => include.Split(';', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries));

        var frameworks = (Property("TargetFrameworks") ?? Property("TargetFramework") ?? "")
            .Split(';', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        var directory = System.IO.Path.GetDirectoryName(path)!;
        string Resolve(string item) => Relative(root, System.IO.Path.GetFullPath(System.IO.Path.Combine(directory, item.Replace('\\', '/'))));
        var references = Items("ProjectReference").Select(Resolve).ToList();
        var compiles = Items("Compile").Where(c => !c.Contains('*')).Select(Resolve).ToList();
        var packages = Items("PackageReference").ToList();
        var isMtp = IsTrue(Property("UseMicrosoftTestingPlatformRunner"))
            || packages.Any(p => MtpPackages.Contains(p, StringComparer.OrdinalIgnoreCase));
        var isTest = isMtp || IsTrue(Property("IsTestProject"))
            || packages.Any(p => TestPackages.Contains(p, StringComparer.OrdinalIgnoreCase));
        return new ProjectInfo(relative, LanguageOf(relative), frameworks, references, isTest, isMtp, compiles,
            OpaqueReason(root, directory, elements));
    }

    /// <summary>Why the project's files cannot be listed without MSBuild evaluation, or null.</summary>
    private static string? OpaqueReason(string root, string directory, List<XElement> elements)
    {
        foreach (var item in elements.Where(e => e.Name.LocalName is "Compile" or "ProjectReference"))
        {
            var include = (string?)item.Attribute("Include") ?? "";
            if (include.Contains('*') || include.Contains('?')) return "wildcard " + item.Name.LocalName + " Include";
            if (include.Contains("$(")) return "$(Var) path in " + item.Name.LocalName;
            if (include.Contains("@(") || include.Contains("%(")) return "item list or metadata in " + item.Name.LocalName;
        }
        if (elements.Any(e => e.Name.LocalName == "Import"
                && ((string?)e.Attribute("Project") ?? "").EndsWith(".projitems", StringComparison.OrdinalIgnoreCase)))
            return ".projitems import";
        if (elements.FirstOrDefault(IsFileImport) is { } import) return $"<Import> of {(string?)import.Attribute("Project")}";
        for (var folder = directory; folder is not null; folder = System.IO.Path.GetDirectoryName(folder))
            foreach (var name in new[] { "Directory.Build.props", "Directory.Build.targets" })
            {
                var file = System.IO.Path.Combine(folder, name);
                if (System.IO.File.Exists(file) && AddsItems(file)) return $"{Relative(root, file)} adds Compile or ProjectReference items, or imports another file";
            }
        return null;
    }

    /// <summary>An `Import` of a file; an SDK import (`Sdk` attribute) is the SDK's own, which adds only the default globs.</summary>
    private static bool IsFileImport(XElement e) =>
        e.Name.LocalName == "Import" && e.Attribute("Project") is not null && e.Attribute("Sdk") is null;

    private static bool AddsItems(string file)
    {
        try
        {
            return XDocument.Load(file).Descendants().Any(e => IsFileImport(e) || e.Name.LocalName is "Compile" or "ProjectReference"
                && (e.Attribute("Include") is not null || e.Attribute("Update") is not null));
        }
        catch (System.Xml.XmlException) { return true; }
    }

    private static bool IsTrue(string? value) => string.Equals(value, "true", StringComparison.OrdinalIgnoreCase);

    private static ProjectLanguage LanguageOf(string path) => System.IO.Path.GetExtension(path).ToLowerInvariant() switch
    {
        ".fsproj" => ProjectLanguage.FSharp,
        ".vbproj" => ProjectLanguage.VisualBasic,
        _ => ProjectLanguage.CSharp,
    };

    public static string Relative(string root, string path) =>
        System.IO.Path.GetRelativePath(root, path).Replace('\\', '/');
}
