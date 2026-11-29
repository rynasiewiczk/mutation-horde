using System.Collections.Concurrent;
using System.Net;
using System.Net.Sockets;
using System.Text;

namespace StrykerNetAdapter;

/// <summary>One request the Stryker.NET `RealTimeDashboard` reporter sent.</summary>
public sealed record LiveRequest(string Method, string Path, string Body);

/// <summary>
/// A loopback-only HTTP endpoint standing in for the Stryker dashboard, so Stryker.NET's real-time reporter has
/// somewhere to post and nothing leaves the machine. It binds `127.0.0.1` on a free port (a raw `TcpListener` needs no
/// URL ACL on Windows) and answers every request 2xx, a malformed body included, so the reporter never retries or fails
/// the run. Bodies go to a consumer thread, so a slow consumer never stalls the reporter.
/// </summary>
public sealed class LiveEndpoint : IDisposable
{
    private static readonly byte[] Ok = Encoding.ASCII.GetBytes("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\nConnection: keep-alive\r\n\r\n{}");
    private readonly TcpListener _listener = new(IPAddress.Loopback, 0);
    private readonly BlockingCollection<LiveRequest> _queue = new();
    private readonly Thread _consumer;
    private readonly List<TcpClient> _clients = [];
    private volatile bool _stopped;

    public LiveEndpoint(Action<LiveRequest> consume)
    {
        _listener.Start();
        _consumer = new Thread(() =>
        {
            foreach (var request in _queue.GetConsumingEnumerable())
                try { consume(request); } catch (Exception) { /* a consumer fault must never reach the reporter */ }
        }) { IsBackground = true, Name = "live-consume" };
        _consumer.Start();
        new Thread(AcceptLoop) { IsBackground = true, Name = "live-accept" }.Start();
    }

    public IPEndPoint LocalEndPoint => (IPEndPoint)_listener.LocalEndpoint;

    public string Url => $"http://127.0.0.1:{LocalEndPoint.Port}";

    /// <summary>Stops accepting and waits until every request received so far has been consumed.</summary>
    public void Complete()
    {
        if (_stopped) return;
        _stopped = true;
        _listener.Stop();
        lock (_clients) foreach (var c in _clients) c.Dispose();
        _queue.CompleteAdding();
        // Stryker has exited, so the queue is finite; the caller reads the consumer's state next, so it must be done.
        _consumer.Join();
    }

    public void Dispose() => Complete();

    private void AcceptLoop()
    {
        while (!_stopped)
        {
            TcpClient client;
            try { client = _listener.AcceptTcpClient(); }
            catch (Exception) { return; }
            lock (_clients) _clients.Add(client);
            new Thread(() => Serve(client)) { IsBackground = true, Name = "live-conn" }.Start();
        }
    }

    private void Serve(TcpClient client)
    {
        try
        {
            using var stream = client.GetStream();
            while (ReadRequest(stream) is { } request)
            {
                try { _queue.Add(request); } catch (InvalidOperationException) { }
                stream.Write(Ok);
            }
        }
        catch (Exception) { /* a dropped connection ends only that connection */ }
        finally { client.Dispose(); }
    }

    /// <summary>The next request on a connection; null at its end. Handles `Content-Length` and chunked bodies.</summary>
    private static LiveRequest? ReadRequest(Stream stream)
    {
        var head = ReadHead(stream);
        if (head is null) return null;
        var lines = head.Split("\r\n", StringSplitOptions.RemoveEmptyEntries);
        var parts = lines[0].Split(' ');
        long length = 0;
        var chunked = false;
        foreach (var line in lines.Skip(1))
        {
            var colon = line.IndexOf(':');
            if (colon < 0) continue;
            var name = line[..colon].Trim();
            var value = line[(colon + 1)..].Trim();
            if (name.Equals("Content-Length", StringComparison.OrdinalIgnoreCase)) long.TryParse(value, out length);
            if (name.Equals("Transfer-Encoding", StringComparison.OrdinalIgnoreCase) && value.Contains("chunked", StringComparison.OrdinalIgnoreCase)) chunked = true;
        }
        var body = chunked ? ReadChunked(stream) : ReadExactly(stream, length);
        return new LiveRequest(parts[0], parts.Length > 1 ? parts[1] : "", Encoding.UTF8.GetString(body));
    }

    private static string? ReadHead(Stream stream)
    {
        var bytes = new List<byte>();
        var one = new byte[1];
        while (stream.Read(one, 0, 1) == 1)
        {
            bytes.Add(one[0]);
            var n = bytes.Count;
            if (n >= 4 && bytes[n - 4] == '\r' && bytes[n - 3] == '\n' && bytes[n - 2] == '\r' && bytes[n - 1] == '\n')
                return Encoding.ASCII.GetString([.. bytes]);
            if (n > 65536) return null;
        }
        return null;
    }

    private static byte[] ReadExactly(Stream stream, long length)
    {
        var buffer = new byte[length];
        var read = 0;
        while (read < length)
        {
            var n = stream.Read(buffer, read, (int)length - read);
            if (n == 0) break;
            read += n;
        }
        return buffer[..read];
    }

    private static byte[] ReadChunked(Stream stream)
    {
        var body = new MemoryStream();
        while (true)
        {
            var size = ReadLine(stream);
            var semicolon = size.IndexOf(';');
            if (!int.TryParse(semicolon >= 0 ? size[..semicolon] : size, System.Globalization.NumberStyles.HexNumber, null, out var n) || n == 0)
            {
                while (ReadLine(stream).Length > 0) { }
                return body.ToArray();
            }
            body.Write(ReadExactly(stream, n));
            ReadLine(stream);
        }
    }

    private static string ReadLine(Stream stream)
    {
        var sb = new StringBuilder();
        var one = new byte[1];
        while (stream.Read(one, 0, 1) == 1)
        {
            if (one[0] == '\n') break;
            if (one[0] != '\r') sb.Append((char)one[0]);
        }
        return sb.ToString();
    }
}
