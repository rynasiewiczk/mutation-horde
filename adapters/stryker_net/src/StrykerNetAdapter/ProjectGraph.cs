using System.Text.Json;
using System.Text.Json.Nodes;

namespace StrykerNetAdapter;

/// <summary>
/// The protocol's `listImports` graph for C#, at project level and without MSBuild evaluation: a file depends on
/// every file of each project whose folder contains it (or that links it with `Compile Include`) and of the
/// projects in those projects' `ProjectReference` closure. Edges that over-approximate are sound: they only make
/// the controller test more (ADR 0030).
///
/// <para>Files outside every project, and files of a project that cannot be loaded or whose items need MSBuild
/// evaluation (<see cref="ProjectInfo.Opaque"/>), get edges to every file and from every file. The output keeps those
/// closures but not their size: a project's files form a ring (each file one edge to the next), a file has one edge to
/// the first file of each project in its closure, and the fallback files form one more ring, so the graph has O(files)
/// edges. As a result `staleness.transitiveDepth` counts ring hops, not project steps.</para>
/// </summary>
public static class ProjectGraph
{
    public static IReadOnlyDictionary<string, List<string>> Of(string root, Action<string> note)
    {
        var model = SolutionModel.Load(root, lenient: true);
        return Build(model, SolutionModel.Files(model.Root, "*.cs").ToList(), note);
    }

    public static IReadOnlyDictionary<string, List<string>> Build(SolutionModel model, IReadOnlyCollection<string> files, Action<string> note)
    {
        var keys = new HashSet<string>(files, StringComparer.Ordinal);
        var unloadable = model.Unloadable.ToDictionary(p => p, Folder, StringComparer.Ordinal);

        var members = model.Projects.ToDictionary(p => p.Path, p => files
            .Where(f => Contains(Folder(p.Path), f))
            .Concat(p.Compiles.Where(keys.Contains))
            .Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal).ToList(), StringComparer.Ordinal);

        var fallback = new SortedSet<string>(StringComparer.Ordinal);
        foreach (var project in model.Projects.Where(p => p.Opaque is not null))
        {
            note($"list imports: {project.Path}: {project.Opaque}; its files get edges to every file");
            fallback.UnionWith(members[project.Path]);
        }
        foreach (var (path, folder) in unloadable)
        {
            note($"list imports: {path}: could not be read as a project; its files get edges to every file");
            fallback.UnionWith(files.Where(f => Contains(folder, f)));
        }
        var owned = members.Values.SelectMany(m => m).ToHashSet(StringComparer.Ordinal);
        fallback.UnionWith(files.Where(f => !owned.Contains(f)));

        var graph = files.ToDictionary(f => f, _ => new SortedSet<string>(StringComparer.Ordinal), StringComparer.Ordinal);
        void Ring(IReadOnlyList<string> ring)
        {
            if (ring.Count < 2) return;
            for (var i = 0; i < ring.Count; i++) graph[ring[i]].Add(ring[(i + 1) % ring.Count]);
        }

        var byPath = model.Projects.ToDictionary(p => p.Path, StringComparer.OrdinalIgnoreCase);
        foreach (var project in model.Projects)
        {
            Ring(members[project.Path]);
            var heads = Closure(project, byPath).Where(p => members[p.Path].Count > 0).Select(p => members[p.Path][0]).ToList();
            foreach (var file in members[project.Path])
                foreach (var head in heads) graph[file].Add(head);
        }

        if (fallback.Count > 0)
        {
            var ring = fallback.ToList();
            Ring(ring);
            var heads = model.Projects.Where(p => members[p.Path].Count > 0).Select(p => members[p.Path][0]).ToList();
            foreach (var file in ring)
                foreach (var head in heads) graph[file].Add(head);
            foreach (var file in files.Where(f => !fallback.Contains(f))) graph[file].Add(ring[0]);
        }

        foreach (var (file, edges) in graph) edges.Remove(file);
        return graph.OrderBy(e => e.Key, StringComparer.Ordinal)
            .ToDictionary(e => e.Key, e => e.Value.ToList(), StringComparer.Ordinal);
    }

    public static string Json(IReadOnlyDictionary<string, List<string>> graph)
    {
        var tree = new JsonObject();
        foreach (var (file, edges) in graph.OrderBy(e => e.Key, StringComparer.Ordinal))
            tree[file] = new JsonArray(edges.Select(e => (JsonNode)e!).ToArray());
        return tree.ToJsonString(new JsonSerializerOptions { WriteIndented = false });
    }

    private static IEnumerable<ProjectInfo> Closure(ProjectInfo from, Dictionary<string, ProjectInfo> byPath)
    {
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase) { from.Path };
        var pending = new Stack<ProjectInfo>([from]);
        while (pending.Count > 0)
            foreach (var reference in pending.Pop().References)
                if (byPath.TryGetValue(reference, out var next) && seen.Add(next.Path))
                {
                    pending.Push(next);
                    yield return next;
                }
    }

    private static string Folder(string project) => project.Contains('/') ? project[..project.LastIndexOf('/')] : "";

    private static bool Contains(string folder, string file) =>
        folder.Length == 0 || file.StartsWith(folder + "/", StringComparison.OrdinalIgnoreCase);
}
