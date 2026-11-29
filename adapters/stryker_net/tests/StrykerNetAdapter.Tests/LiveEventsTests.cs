using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using Xunit;

namespace StrykerNetAdapter.Tests;

/// <summary>Live events: the loopback endpoint and the translation of Stryker.NET's real-time calls into protocol events.</summary>
[Collection("process environment")]
public class LiveEventsTests
{
    private const string Target = "src/Core/Calculator.cs";

    /// <summary>One HTTP request over a raw socket, as the reporter sends it; returns the status code.</summary>
    internal static int Send(string url, string method, string path, string body, bool chunked = false)
    {
        var uri = new Uri(url);
        using var client = new TcpClient();
        client.Connect(uri.Host, uri.Port);
        using var stream = client.GetStream();
        var payload = Encoding.UTF8.GetBytes(body);
        var head = new StringBuilder($"{method} {path} HTTP/1.1\r\nHost: {uri.Authority}\r\nContent-Type: application/json\r\n");
        head.Append(chunked ? "Transfer-Encoding: chunked\r\n\r\n" : $"Content-Length: {payload.Length}\r\n\r\n");
        stream.Write(Encoding.ASCII.GetBytes(head.ToString()));
        if (chunked)
        {
            foreach (var part in Chunks(payload, 7))
            {
                stream.Write(Encoding.ASCII.GetBytes($"{part.Length:X}\r\n"));
                stream.Write(part);
                stream.Write("\r\n"u8);
            }
            stream.Write("0\r\n\r\n"u8);
        }
        else stream.Write(payload);
        var buffer = new byte[256];
        var read = stream.Read(buffer, 0, buffer.Length);
        var line = Encoding.ASCII.GetString(buffer, 0, read).Split("\r\n")[0];
        return int.Parse(line.Split(' ')[1]);
    }

    private static IEnumerable<byte[]> Chunks(byte[] bytes, int size)
    {
        for (var i = 0; i < bytes.Length; i += size) yield return bytes[i..Math.Min(bytes.Length, i + size)];
    }

    private static string LiveUrl(string output) =>
        (string)JsonNode.Parse(File.ReadAllText(Path.Combine(output, "stryker-config.json")))!["stryker-config"]!["dashboard-url"]!;

    private static JsonObject Plan(TempSolution s, params JsonObject[] mutants) => RunTests.Report((RunTests.Abs(s, Target), mutants));

    private static string Real(string path) => path.Replace("\\", "/");

    private static RunTests.Outcome Live(TempSolution s, FakeStryker stryker) => ExecuteLive(s, stryker);

    private static RunTests.Outcome ExecuteLive(TempSolution s, FakeStryker stryker)
    {
        var events = Path.Combine(s.Root, "run", "events.jsonl");
        var report = Path.Combine(s.Root, "run", "report.json");
        var stderr = new StringWriter();
        var code = Program.Run(["run", "--workspace", s.Root, "--target", Target, "--tests", "", "--jobs", "1", "--events", events, "--report", report, "--live", "true"], stryker, new StringWriter(), stderr);
        var lines = File.Exists(events) ? File.ReadAllLines(events).Where(l => l.Length > 0).Select(l => JsonNode.Parse(l)!).ToList() : [];
        return new RunTests.Outcome(code, lines, File.Exists(report) ? JsonNode.Parse(File.ReadAllText(report)) : null, stderr.ToString(), stryker);
    }

    private static List<JsonNode> OfType(RunTests.Outcome o, string type) => o.Events.Where(e => (string?)e["type"] == type).ToList();

    private static string[] Ids(IEnumerable<JsonNode> tested) => tested.Select(e => (string)e["mutant"]!["id"]!).ToArray();

    private static JsonObject Pending(string id) => RunTests.Mutant(id, "Pending");

    private static string PlanBody(TempSolution s, params JsonObject[] mutants) => Plan(s, mutants).ToJsonString();

    private static string Batch(params JsonObject[] mutants) => new JsonArray(mutants.Select(m => (JsonNode)m).ToArray()).ToJsonString();

    [Fact]
    public void TheEndpointBindsLoopbackOnly()
    {
        using var endpoint = new LiveEndpoint(_ => { });
        Assert.Equal(IPAddress.Loopback, endpoint.LocalEndPoint.Address);
        Assert.NotEqual(IPAddress.Any, endpoint.LocalEndPoint.Address);
        Assert.Matches(@"^http://127\.0\.0\.1:\d+$", endpoint.Url);
    }

    [Fact]
    public void ALiveRunPointsTheReporterAtTheLoopbackEndpointWithADummyKeyAndOnlyTheExpectedReporters()
    {
        using var s = RunTests.Solution();
        string? url = null;
        var o = Live(s, new FakeStryker(() => Plan(s, RunTests.Mutant("0", "Killed")), onStryker: output => url = LiveUrl(output)));
        Assert.Equal(0, o.Code);
        Assert.Matches(@"^http://127\.0\.0\.1:\d+$", url);
        var args = o.Stryker.Args;
        Assert.Equal(["json", "RealTimeDashboard"], args.Select((a, i) => (a, i)).Where(x => x.a == "-r").Select(x => args[x.i + 1]).ToArray());
        Assert.Equal(Run.LiveApiKey, args[args.ToList().IndexOf("--dashboard-api-key") + 1]);
        Assert.DoesNotContain("Dashboard", args);
        var config = File.ReadAllText(Path.Combine(Run.OutputDirectory(Path.Combine(s.Root, "run", "report.json")), "stryker-config.json"));
        Assert.DoesNotContain("reporters", config);
        Assert.DoesNotContain("dashboard-api-key", config);
    }

    [Fact]
    public void ALiveRunExemptsLoopbackAndForcesAnEnvironmentProxyOnAClosedPort()
    {
        using var s = RunTests.Solution();
        var o = Live(s, new FakeStryker(() => Plan(s, RunTests.Mutant("0", "Killed"))));
        var env = o.Stryker.StrykerCall.Env!;
        Assert.Equal("localhost,127.0.0.1,::1", env["NO_PROXY"]);
        Assert.Equal("localhost,127.0.0.1,::1", env["no_proxy"]);
        foreach (var name in new[] { "HTTP_PROXY", "HTTPS_PROXY", "http_proxy", "https_proxy" }) Assert.Equal("http://127.0.0.1:1", env[name]);
        Assert.Null(env["ALL_PROXY"]);
        Assert.Null(env["STRYKER_DASHBOARD_API_KEY"]);
    }

    [Fact]
    public void ARunWithoutLiveKeepsTheArgvAndEnvironmentItHad()
    {
        using var s = RunTests.Solution();
        var o = RunTests.Execute(s, new FakeStryker(() => Plan(s, RunTests.Mutant("0", "Killed"))));
        Assert.DoesNotContain("RealTimeDashboard", o.Stryker.Args);
        Assert.DoesNotContain("--dashboard-api-key", o.Stryker.Args);
        Assert.False(o.Stryker.StrykerCall.Env!.ContainsKey("HTTP_PROXY"));
    }

    [Fact]
    public void AUserDashboardUrlStillFailsClosedOnALiveRun()
    {
        using var s = RunTests.Solution().File("tests/Core.Tests/stryker-config.json", "{\"stryker-config\":{\"dashboard-url\":\"https://example.invalid\"}}");
        var o = Live(s, new FakeStryker(() => Plan(s)));
        Assert.NotEqual(0, o.Code);
        Assert.DoesNotContain(o.Stryker.Calls, c => c.Args.Count > 0 && c.Args[0] == "stryker");
    }

    [Fact]
    public void TheInitialPutBecomesOnePlanReadyAndEmitsTheMutantsStrykerAlreadyDecided()
    {
        using var s = RunTests.Solution();
        var o = Live(s, new FakeStryker(
            () => Plan(s, RunTests.Mutant("0", "Killed"), RunTests.Mutant("1", "Ignored", "Removed by mutate filter"), RunTests.Mutant("2", "NoCoverage"), RunTests.Mutant("3", "CompileError"), RunTests.Mutant("4", "Survived")),
            onStryker: output =>
            {
                var url = LiveUrl(output);
                Assert.Equal(200, Send(url, "PUT", "/api/real-time/mutation/live", PlanBody(s, Pending("0"), RunTests.Mutant("1", "Ignored", "Removed by mutate filter"), RunTests.Mutant("2", "NoCoverage"), RunTests.Mutant("3", "CompileError"), Pending("4")), chunked: true));
                Assert.Equal(200, Send(url, "POST", "/api/real-time/mutation/live", Batch(RunTests.Mutant("0", "Killed"), RunTests.Mutant("4", "Survived"))));
                Assert.Equal(200, Send(url, "DELETE", "/api/real-time/mutation/live", ""));
                Assert.Equal(200, Send(url, "PUT", "/api/reports/mutation/live", "{}"));
            }));
        Assert.Equal(0, o.Code);
        var plan = Assert.Single(OfType(o, "planReady"));
        Assert.Equal(5, plan["mutants"]!.AsArray().Count);
        Assert.Equal(["1", "2", "3", "0", "4"], Ids(OfType(o, "mutantTested")));
        var tested = OfType(o, "mutantTested");
        Assert.Equal(["Ignored", "NoCoverage", "CompileError", "Killed", "Survived"], tested.Select(e => (string)e["mutant"]!["status"]!).ToArray());
        Assert.All(tested, e => Assert.Equal(Target, (string)e["file"]!));
        Assert.Null(OfType(o, "runFinished").Single()["error"]);
    }

    [Fact]
    public void ADuplicateMutantInTwoBatchesIsOneEvent()
    {
        using var s = RunTests.Solution();
        var o = Live(s, new FakeStryker(() => Plan(s, RunTests.Mutant("0", "Killed")), onStryker: output =>
        {
            var url = LiveUrl(output);
            Send(url, "PUT", "/api/real-time/mutation/live", PlanBody(s, Pending("0")));
            Send(url, "POST", "/api/real-time/mutation/live", Batch(RunTests.Mutant("0", "Killed")));
            Send(url, "POST", "/api/real-time/mutation/live", Batch(RunTests.Mutant("0", "Killed")));
        }));
        Assert.Equal(["0"], Ids(OfType(o, "mutantTested")));
    }

    [Fact]
    public void AMalformedBodyIsAnsweredOkWarnedAboutAndLaterBatchesStillCount()
    {
        using var s = RunTests.Solution();
        var statuses = new List<int>();
        var o = Live(s, new FakeStryker(() => Plan(s, RunTests.Mutant("0", "Killed")), onStryker: output =>
        {
            var url = LiveUrl(output);
            statuses.Add(Send(url, "PUT", "/api/real-time/mutation/live", PlanBody(s, Pending("0"))));
            statuses.Add(Send(url, "POST", "/api/real-time/mutation/live", "{not json"));
            statuses.Add(Send(url, "PUT", "/api/real-time/mutation/live", "[1,2"));
            statuses.Add(Send(url, "POST", "/api/real-time/mutation/live", Batch(RunTests.Mutant("0", "Killed"))));
        }));
        Assert.All(statuses, st => Assert.Equal(200, st));
        Assert.Equal(["0"], Ids(OfType(o, "mutantTested")));
        var warnings = OfType(o, "runFinished").Single()["warnings"]!.AsArray().Select(w => (string)w!).ToList();
        Assert.Contains(warnings, w => w.Contains("malformed batch body"));
        Assert.Contains(warnings, w => w.Contains("malformed plan body"));
    }

    [Fact]
    public void ASlowConsumerNeverStallsTheEndpoint()
    {
        var gate = new ManualResetEventSlim(false);
        var consumed = 0;
        using var endpoint = new LiveEndpoint(_ => { gate.Wait(TimeSpan.FromSeconds(20)); Interlocked.Increment(ref consumed); });
        var sw = System.Diagnostics.Stopwatch.StartNew();
        for (var i = 0; i < 5; i++) Assert.Equal(200, Send(endpoint.Url, "POST", "/api/real-time/x/y", "[]"));
        Assert.True(sw.Elapsed < TimeSpan.FromSeconds(10), "answers waited for the consumer");
        gate.Set();
        endpoint.Complete();
        Assert.Equal(5, consumed);
    }

    [Fact]
    public void TheFinalReportDoesNotRepeatLiveEventsButCorrectsWhatLiveMissed()
    {
        using var s = RunTests.Solution();
        var o = Live(s, new FakeStryker(() => Plan(s, RunTests.Mutant("0", "Killed"), RunTests.Mutant("1", "Survived")), onStryker: output =>
        {
            var url = LiveUrl(output);
            Send(url, "PUT", "/api/real-time/mutation/live", PlanBody(s, Pending("0"), Pending("1")));
            Send(url, "POST", "/api/real-time/mutation/live", Batch(RunTests.Mutant("0", "Killed")));
        }));
        Assert.Single(OfType(o, "planReady"));
        Assert.Equal(["0", "1"], Ids(OfType(o, "mutantTested")));
    }

    [Fact]
    public void ACancelledRunKeepsTheEventsItReceivedAndTheirResultsInAPartialReport()
    {
        using var s = RunTests.Solution();
        var o = Live(s, new FakeStryker(() => null, exitCode: 130, onStryker: output =>
        {
            var url = LiveUrl(output);
            Send(url, "PUT", "/api/real-time/mutation/live", PlanBody(s, Pending("0"), Pending("1")));
            Send(url, "POST", "/api/real-time/mutation/live", Batch(RunTests.Mutant("0", "Killed")));
        }));
        Assert.NotEqual(0, o.Code);
        Assert.Equal(["0"], Ids(OfType(o, "mutantTested")));
        Assert.Single(OfType(o, "planReady"));
        var finished = OfType(o, "runFinished").Single();
        Assert.NotNull(finished["error"]);
        Assert.True((bool?)finished["partial"]);
        var kept = o.Report!["files"]![Target]!["mutants"]!.AsArray();
        Assert.Equal(["0"], kept.Select(m => (string)m!["id"]!).ToArray());
        Assert.Equal("Killed", (string?)kept[0]!["status"]);
    }

    [Fact]
    public void AMutantThatDiffersFromItsLiveEventIsNeverSentTwiceAndTheRunWarnsOnce()
    {
        using var s = RunTests.Solution();
        var o = Live(s, new FakeStryker(() => Plan(s, RunTests.Mutant("0", "Killed")), onStryker: output =>
        {
            var url = LiveUrl(output);
            Send(url, "PUT", "/api/real-time/mutation/live", PlanBody(s, Pending("0")));
            Send(url, "POST", "/api/real-time/mutation/live", Batch(RunTests.Mutant("0", "Survived")));
        }));
        Assert.Equal(["0"], Ids(OfType(o, "mutantTested")));
        var warnings = OfType(o, "runFinished").Single()["warnings"]!.AsArray().Select(w => (string)w!).ToList();
        Assert.Single(warnings, w => w.Contains("differ between the live events and the final report"));
    }

    [Fact]
    public void AReporterThatNeverCallsTheEndpointStillCompletesFromTheFinalReportWithOneWarning()
    {
        using var s = RunTests.Solution();
        var o = Live(s, new FakeStryker(() => Plan(s, RunTests.Mutant("0", "Killed"))));
        Assert.Equal(0, o.Code);
        Assert.Single(OfType(o, "planReady"));
        Assert.Equal(["0"], Ids(OfType(o, "mutantTested")));
        var warnings = OfType(o, "runFinished").Single()["warnings"]!.AsArray().Select(w => (string)w!).Where(w => w.Contains("Live events")).ToList();
        Assert.Single(warnings);
        Assert.Contains("sent nothing", warnings[0]);
    }

    [Fact]
    public void AnInitialTestRunFailingUnderTheForcedProxyNamesTheCauseOnce()
    {
        using var s = RunTests.Solution();
        var o = Live(s, new FakeStryker(() => null, log: "[ERR] Initial testrun failed: 1 test failed\nUnfortunately, the initial test run failed\n", exitCode: 1));
        var warnings = OfType(o, "runFinished").Single()["warnings"]?.AsArray().Select(w => (string)w!).ToList() ?? [];
        Assert.Single(warnings, w => w == Run.LiveInitialRunWarning);
    }

    [Fact]
    public void RelabelledAndTypeFilteredMutantsAreTheSameLiveAndInTheFinalReport()
    {
        using var s = RunTests.Solution();
        var typeFiltered = RunTests.Mutant("9", "Ignored", Mapping.MutationTypeFilterReason);
        var final = Plan(s, RunTests.Mutant("0", "Killed"), typeFiltered);
        var o = Live(s, new FakeStryker(() => final, onStryker: output =>
        {
            var url = LiveUrl(output);
            Send(url, "PUT", "/api/real-time/mutation/live", PlanBody(s, Pending("0"), RunTests.Mutant("9", "Ignored", Mapping.MutationTypeFilterReason)));
            Send(url, "POST", "/api/real-time/mutation/live", Batch(RunTests.Mutant("0", "Killed")));
        }));
        Assert.Equal(["0"], Ids(OfType(o, "mutantTested")));
        Assert.DoesNotContain(OfType(o, "runFinished").Single()["warnings"]?.AsArray().Select(w => (string)w!) ?? [], w => w.Contains("override"));
        Assert.Single(JsonNode.Parse(File.ReadAllText(Path.Combine(s.Root, "run", "report.json")))!["files"]![Target]!["mutants"]!.AsArray());
    }

    [Fact]
    public void TimeoutAndRuntimeErrorBatchStatusesAreSentLive()
    {
        using var s = RunTests.Solution();
        var o = Live(s, new FakeStryker(() => Plan(s, RunTests.Mutant("0", "Timeout"), RunTests.Mutant("1", "RuntimeError")), onStryker: output =>
        {
            var url = LiveUrl(output);
            Send(url, "PUT", "/api/real-time/mutation/live", PlanBody(s, Pending("0"), Pending("1")));
            Send(url, "POST", "/api/real-time/mutation/live", Batch(RunTests.Mutant("0", "Timeout"), RunTests.Mutant("1", "RuntimeError")));
        }));
        Assert.Equal(["Timeout", "RuntimeError"], OfType(o, "mutantTested").Select(e => (string)e["mutant"]!["status"]!).ToArray());
        Assert.Equal(["0", "1"], Ids(OfType(o, "mutantTested")));
    }

    [Fact]
    public void AFaultInTheConsumerBecomesAWarningAndTheUnusableCallsAreSaid()
    {
        using var s = RunTests.Solution();
        var noId = RunTests.Mutant("x", "Killed");
        noId.Remove("id");
        var o = Live(s, new FakeStryker(() => Plan(s, RunTests.Mutant("0", "Killed")), onStryker: output =>
        {
            Assert.Equal(200, Send(LiveUrl(output), "PUT", "/api/real-time/mutation/live", Plan(s, noId).ToJsonString()));
        }));
        Assert.Equal(0, o.Code);
        var warnings = OfType(o, "runFinished").Single()["warnings"]!.AsArray().Select(w => (string)w!).ToList();
        Assert.Contains(warnings, w => w.Contains("could not process PUT"));
        Assert.Contains(warnings, w => w.Contains("calls were unusable"));
        Assert.Equal(["0"], Ids(OfType(o, "mutantTested")));
        Assert.Single(OfType(o, "planReady"));
    }

    [Fact]
    public void TheUnmutatedTestRunsOfALiveRunUseTheSameForcedProxyAsTheMutationRun()
    {
        using var s = RunTests.Solution();
        var stryker = new FakeStryker(() => Plan(s), test: _ => new ProcessResult(1, "", ""));
        var events = Path.Combine(s.Root, "run", "events.jsonl");
        var report = Path.Combine(s.Root, "run", "report.json");
        Environment.SetEnvironmentVariable(Run.BaselineRunsEnvName, "2");
        try { Program.Run(["run", "--workspace", s.Root, "--target", Target, "--tests", "", "--jobs", "1", "--events", events, "--report", report, "--live", "on"], stryker, new StringWriter(), new StringWriter()); }
        finally { Environment.SetEnvironmentVariable(Run.BaselineRunsEnvName, null); }
        var tests = stryker.Calls.Where(c => c.Args.Count > 0 && c.Args[0] == "test").ToList();
        Assert.NotEmpty(tests);
        Assert.All(tests, c =>
        {
            Assert.Equal("http://127.0.0.1:1", c.Env!["HTTP_PROXY"]);
            Assert.Equal("localhost,127.0.0.1,::1", c.Env["NO_PROXY"]);
            Assert.Equal("1", c.Env[UnmutatedRuns.MarkerEnvName]);
        });
    }

    [Fact]
    public void AllowsOnlyOnAndTrueToTurnLiveOn()
    {
        using var s = RunTests.Solution();
        var o = RunTests.Execute(s, new FakeStryker(() => Plan(s, RunTests.Mutant("0", "Killed"))));
        Assert.DoesNotContain("RealTimeDashboard", o.Stryker.Args);
        var events = Path.Combine(s.Root, "run2", "events.jsonl");
        var stryker = new FakeStryker(() => Plan(s, RunTests.Mutant("0", "Killed")));
        Program.Run(["run", "--workspace", s.Root, "--target", Target, "--tests", "", "--jobs", "1", "--events", events, "--report", Path.Combine(s.Root, "run2", "report.json"), "--live", "off"], stryker, new StringWriter(), new StringWriter());
        Assert.DoesNotContain("RealTimeDashboard", stryker.Args);
        Assert.False(stryker.StrykerCall.Env!.ContainsKey("HTTP_PROXY"));
    }
}
