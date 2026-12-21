using System.Collections.Concurrent;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace StrykerNetAdapter;

/// <summary>
/// Turns the `RealTimeDashboard` calls into protocol events. The first PUT is the whole plan (it already holds the
/// Ignored, CompileError and NoCoverage mutants); each POST batch carries only the mutants just tested. A batch is folded
/// into the report-shaped state and the state goes through the same translation as the final report (rule attribution,
/// comment ignores, `Mapping.Map`), so a mutant reads the same live and at the end. Each mutant is emitted once, the
/// first time it has a status other than Pending; a repeat, or a later change, emits nothing.
/// </summary>
internal sealed class LiveEvents(
    string root, IReadOnlyList<string> targets, string projectFolder, IgnoreRules ignore, JsonObject? user, bool audit, bool filtered,
    IReadOnlyList<string> droppedTestFolders, Run.EventWriter events, bool narrowed = false)
{
    private readonly ConcurrentQueue<string> _warnings = new();
    private readonly Dictionary<string, string> _emitted = new(StringComparer.Ordinal);
    private JsonObject? _state;

    public bool PlanSent { get; private set; }

    /// <summary>`mutantTested` events sent from the reporter's calls (not from the final report).</summary>
    public int LiveEmitted { get; private set; }

    /// <summary>Calls the endpoint consumed, of any kind.</summary>
    public int Calls { get; private set; }

    public IReadOnlyList<string> Warnings => [.. _warnings];

    public void Consume(LiveRequest request)
    {
        Calls++;
        var path = request.Path.Split('?')[0];
        try
        {
            if (request.Method == "PUT" && path.StartsWith("/api/real-time", StringComparison.Ordinal)) Plan(request);
            else if (request.Method == "POST" && path.StartsWith("/api/real-time", StringComparison.Ordinal)) Batch(request);
            // DELETE /api/real-time and PUT /api/reports are only acknowledged: the final report is read from disk.
        }
        catch (Exception e)
        {
            // A fault here must never reach the reporter, but it must not hide that the live path is not working either.
            if (_faults++ < 3) _warnings.Enqueue($"stryker-net: Live events: could not process {request.Method} {request.Path}: {e.Message}");
        }
    }

    private int _faults;

    /// <summary>The live state as a report without its Pending mutants; null before a plan arrived.</summary>
    public JsonObject? Snapshot() => _state is null ? null : Mapping.WithoutPending(Translate(null), out _);

    private void Plan(LiveRequest request)
    {
        if (Parse(request.Body) is not JsonObject report || report["files"] is not JsonObject)
        {
            _warnings.Enqueue($"stryker-net: Live events: ignored a malformed plan body ({request.Method} {request.Path})");
            return;
        }
        _state = report;
        var planned = Translate(null);
        if (!PlanSent)
        {
            events.Plan(planned);
            PlanSent = true;
        }
        EmitChanged(planned);
    }

    private void Batch(LiveRequest request)
    {
        if (Parse(request.Body) is not JsonArray batch)
        {
            _warnings.Enqueue($"stryker-net: Live events: ignored a malformed batch body ({request.Method} {request.Path})");
            return;
        }
        if (_state is null)
        {
            _warnings.Enqueue("stryker-net: Live events: a batch arrived before the plan; the final report will carry it");
            return;
        }
        var byId = new Dictionary<string, JsonObject>(StringComparer.Ordinal);
        foreach (var (_, file) in _state["files"]!.AsObject())
            foreach (var m in file!["mutants"]?.AsArray() ?? [])
                if ((string?)m!["id"] is { } id) byId[id] = m.AsObject();
        foreach (var node in batch)
        {
            if (node is not JsonObject incoming || (string?)incoming["id"] is not { } id || !byId.TryGetValue(id, out var known)) continue;
            foreach (var key in new[] { "status", "statusReason", "killedBy", "coveredBy" })
            {
                if (incoming.ContainsKey(key)) known[key] = incoming[key]?.DeepClone();
                else if (key == "statusReason") known.Remove(key);
            }
        }
        var touched = new HashSet<string>(StringComparer.Ordinal);
        foreach (var (key, file) in _state["files"]!.AsObject())
            foreach (var m in file!["mutants"]?.AsArray() ?? [])
                if ((string?)m!["id"] is { } mid && batch.Any(b => (string?)b?["id"] == mid)) touched.Add(key);
        EmitChanged(Translate(touched));
    }

    /// <summary>
    /// The state through the final report's translation, on a copy, warnings discarded: staleness is judged on the final
    /// report. <paramref name="onlyFiles"/> limits the copy to the files a batch touched, so a batch costs its files, not the report.
    /// </summary>
    private JsonObject Translate(ISet<string>? onlyFiles)
    {
        var copy = _state!.DeepClone().AsObject();
        if (onlyFiles is not null)
            foreach (var key in copy["files"]!.AsObject().Select(f => f.Key).Where(k => !onlyFiles.Contains(k)).ToList())
                copy["files"]!.AsObject().Remove(key);
        RuleAttribution.Apply(copy, root, targets, projectFolder, ignore, user, _ => { }, audit, narrowed);
        CommentIgnores.Apply(copy, root, targets, _ => { });
        return Mapping.Map(copy, root, targets, filtered, _ => { }, droppedTestFolders);
    }

    private void EmitChanged(JsonObject planned)
    {
        foreach (var (file, mutant) in Mapping.Mutants(planned))
        {
            if ((string?)mutant["status"] == "Pending") continue;
            var id = (string?)mutant["id"] ?? "";
            // One mutantTested per id (the protocol's DuplicateTested rule): a later change is left to the final report.
            if (_emitted.ContainsKey(id)) continue;
            events.Tested(file, mutant);
            _emitted[id] = Signature(file, mutant);
            LiveEmitted++;
        }
    }

    /// <summary>Whether a `mutantTested` for this final mutant already went out live.</summary>
    public bool Emitted(string file, JsonObject mutant) => (string?)mutant["id"] is { } id && _emitted.ContainsKey(id);

    /// <summary>Whether this final mutant differs from the form emitted live (false when none was emitted).</summary>
    public bool Differs(string file, JsonObject mutant) =>
        (string?)mutant["id"] is { } id && _emitted.TryGetValue(id, out var text) && text != Signature(file, mutant);

    /// <summary>What must agree between a live event and the final report (the protocol's matched fields, plus the reason and the file).</summary>
    private static string Signature(string file, JsonObject mutant) =>
        string.Join("\n", file, mutant["location"]?.ToJsonString(), (string?)mutant["mutatorName"], (string?)mutant["status"], (string?)mutant["statusReason"]);

    private static JsonNode? Parse(string body)
    {
        try { return JsonNode.Parse(body); }
        catch (JsonException) { return null; }
    }
}
