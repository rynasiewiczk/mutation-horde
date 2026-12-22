using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json.Nodes;
using Xunit;

namespace StrykerNetAdapter.Tests;

/// <summary>
/// Live events against the real Stryker.NET on a copy of the test fixture: the adapter's endpoint gets the reporter's
/// calls while a recording proxy named by the parent's `HTTP_PROXY` gets none, and a test calling a `localhost` server
/// passes under the forced proxy.
/// </summary>
[Trait("Category", "adapter")]
[Collection(RealStryker.Collection)]
public sealed class RealLiveEventsTests : IDisposable
{
    private readonly string _dir = Directory.CreateTempSubdirectory("stryker-net-live-").FullName;
    private string Fixture => Path.Combine(_dir, "fixture");

    public RealLiveEventsTests()
    {
        File.Copy(Path.Combine(ProcessHygieneTests.TestsDir, "dotnet-tools.json"), Path.Combine(_dir, "dotnet-tools.json"));
        ProcessHygieneTests.Copy(Path.Combine(ProcessHygieneTests.TestsDir, "fixture"), Fixture);
        ProcessHygieneTests.Must("dotnet", "tool restore", _dir);
    }

    /// <summary>A loopback TCP server that counts connections and answers each request 200.</summary>
    private sealed class Counter : IDisposable
    {
        private readonly TcpListener _listener = new(IPAddress.Loopback, 0);
        private int _hits;
        private readonly System.Collections.Concurrent.ConcurrentQueue<string> _requests = new();
        public int Hits => Volatile.Read(ref _hits);
        public IReadOnlyList<string> Requests => [.. _requests];
        public int Port => ((IPEndPoint)_listener.LocalEndpoint).Port;

        public Counter()
        {
            _listener.Start();
            new Thread(() =>
            {
                while (true)
                {
                    TcpClient c;
                    try { c = _listener.AcceptTcpClient(); } catch (Exception) { return; }
                    Interlocked.Increment(ref _hits);
                    new Thread(() => Answer(c)) { IsBackground = true }.Start();
                }
            }) { IsBackground = true }.Start();
        }

        private void Answer(TcpClient c)
        {
            try
            {
                using var s = c.GetStream();
                var buffer = new byte[4096];
                var n = s.Read(buffer, 0, buffer.Length);
                _requests.Enqueue(Encoding.ASCII.GetString(buffer, 0, Math.Max(0, n)).Split((char)13)[0]);
                s.Write(Encoding.ASCII.GetBytes("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"));
            }
            catch (Exception) { }
            finally { c.Dispose(); }
        }

        public void Dispose() => _listener.Stop();
    }

    [DotnetFact]
    public void TheEndpointGetsTheReportersCallsNoProxyGetsAnyAndALocalhostTestPassesUnderTheForcedProxy()
    {
        using var proxy = new Counter();
        using var local = new Counter();
        File.WriteAllText(Path.Combine(Fixture, "tests", "Core.Tests", "LocalHttpTests.cs"),
            "using System.Net.Http;\nusing Xunit;\nnamespace Core.Tests;\npublic class LocalHttpTests\n{\n" +
            "    [Fact] public async System.Threading.Tasks.Task ReachesLocalhost()\n    {\n" +
            "        using var client = new HttpClient();\n" +
            "        var body = await client.GetStringAsync(\"http://localhost:\" + System.Environment.GetEnvironmentVariable(\"LIVE_LOCAL_PORT\") + \"/\");\n" +
            "        Assert.Equal(\"ok\", body);\n    }\n}\n");
        var saved = new Dictionary<string, string?>();
        foreach (var (name, value) in new Dictionary<string, string?>
        {
            ["HTTP_PROXY"] = $"http://127.0.0.1:{proxy.Port}", ["HTTPS_PROXY"] = $"http://127.0.0.1:{proxy.Port}",
            ["http_proxy"] = $"http://127.0.0.1:{proxy.Port}", ["https_proxy"] = $"http://127.0.0.1:{proxy.Port}",
            ["LIVE_LOCAL_PORT"] = local.Port.ToString(),
        })
        {
            saved[name] = Environment.GetEnvironmentVariable(name);
            Environment.SetEnvironmentVariable(name, value);
        }
        try
        {
            var run = Path.Combine(_dir, "run");
            var events = Path.Combine(run, "events.jsonl");
            var report = Path.Combine(run, "report.json");
            var (code, output) = ProcessHygieneTests.Run("dotnet",
                $"\"{Path.Combine(AppContext.BaseDirectory, "stryker-net-adapter.dll")}\" run --workspace \"{Fixture}\" --target src/Core/Calculator.cs --jobs 2 --events \"{events}\" --report \"{report}\" --live true", Fixture);
            Assert.True(code == 0, output);
            var lines = File.ReadAllLines(events).Where(l => l.Length > 0).Select(l => JsonNode.Parse(l)!).ToList();
            var tested = lines.Where(e => (string?)e["type"] == "mutantTested").ToList();
            var finalMutants = JsonNode.Parse(File.ReadAllText(report))!["files"]!.AsObject().Sum(f => f.Value!["mutants"]!.AsArray().Count);
            Assert.NotEmpty(tested);
            Assert.Equal(finalMutants, tested.Count);
            Assert.Contains($"live events: {finalMutants} mutantTested sent live", output);
            Assert.DoesNotContain(lines.Last()["warnings"]?.AsArray().Select(w => (string)w!) ?? [], w => w.Contains("sent nothing"));
            // The adapter's own `dotnet build` and NuGet use the parent's proxy; Stryker.NET's reporter must not.
            Assert.DoesNotContain(proxy.Requests, r => r.Contains("/api/", StringComparison.Ordinal));
            Assert.True(local.Hits > 0, "the localhost test never reached its server");
            Assert.DoesNotContain("Failed to upload", output);
        }
        finally
        {
            foreach (var (name, value) in saved) Environment.SetEnvironmentVariable(name, value);
        }
    }

    [DotnetFact]
    public void ARelabelledAndANoCoverageMutantOfTheShopFixtureAreSentOnceEachAndTheCountMatchesTheReport()
    {
        var shop = Path.Combine(_dir, "shop");
        ProcessHygieneTests.Copy(Path.GetFullPath(Path.Combine(ProcessHygieneTests.TestsDir, "../../../validation/dotnet")), shop);
        File.Copy(Path.Combine(shop, "ignore-variants", "equivalent-abs.json"), Path.Combine(shop, "mutation-ignore.json"));
        var run = Path.Combine(_dir, "shoprun");
        var events = Path.Combine(run, "events.jsonl");
        var report = Path.Combine(run, "report.json");
        var (code, output) = ProcessHygieneTests.Run("dotnet",
            $"\"{Path.Combine(AppContext.BaseDirectory, "stryker-net-adapter.dll")}\" run --workspace \"{shop}\" --target src/Shop/MathUtil.cs,src/Shop/Pricing.cs --jobs 2 --events \"{events}\" --report \"{report}\" --live true", shop);
        Assert.True(code == 0, output);
        var lines = File.ReadAllLines(events).Where(l => l.Length > 0).Select(l => JsonNode.Parse(l)!).ToList();
        var tested = lines.Where(e => (string?)e["type"] == "mutantTested").ToList();
        var final = JsonNode.Parse(File.ReadAllText(report))!["files"]!.AsObject().SelectMany(f => f.Value!["mutants"]!.AsArray()).ToList();
        Assert.Equal(final.Count, tested.Count);
        Assert.Contains($"live events: {final.Count} mutantTested sent live", output);
        Assert.Equal(tested.Count, tested.Select(e => (string)e["mutant"]!["id"]!).Distinct().Count());
        Assert.Contains(final, m => (string?)m!["status"] == "NoCoverage");
        Assert.Contains(tested, e => (string?)e["mutant"]!["status"] == "Ignored" && ((string?)e["mutant"]!["statusReason"] ?? "").Contains("equivalent"));
        Assert.Single(lines, e => (string?)e["type"] == "planReady");
        Assert.DoesNotContain(lines.Last()["warnings"]?.AsArray().Select(w => (string)w!) ?? [], w => w.Contains("sent nothing") || w.Contains("differ between"));
    }

    public void Dispose()
    {
        ProcessHygieneTests.Run("dotnet", "build-server shutdown", _dir);
        try { Directory.Delete(_dir, recursive: true); } catch (IOException) { } catch (UnauthorizedAccessException) { }
    }
}
