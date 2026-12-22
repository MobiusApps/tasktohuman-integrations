using System.Net;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace TaskToHuman.Tests;

/// <summary>A request as it reached the fake API.</summary>
internal sealed record Recorded(string Method, string Url, Dictionary<string, string> Headers, byte[] Body, Version Version)
{
    public string Text => Encoding.UTF8.GetString(Body);
    public string PathAndQuery => new Uri(Url).PathAndQuery;
    public string? Header(string name) => Headers.GetValueOrDefault(name);
    public Dictionary<string, string> Form => Text.Split('&').Select(p => p.Split('=')).ToDictionary(p => p[0], p => Uri.UnescapeDataString(p[1].Replace('+', ' ')));
}

/// <summary>Stands in for the network: answers in order, the last answer again for any extra request. Never a real host.</summary>
internal sealed class FakeApi(params Func<Recorded, CancellationToken, Task<HttpResponseMessage>>[] answers) : HttpMessageHandler
{
    public const string BaseUrl = "https://api.example.test";
    public static readonly string ApiKey = "tth_" + "test_" + "FAKEKEYfakekey";

    private readonly object _lock = new();
    public List<Recorded> Requests { get; } = [];
    public bool Disposed { get; private set; }
    public TestTime Time { get; } = new();

    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
    {
        var headers = request.Headers.Concat(request.Content?.Headers ?? Enumerable.Empty<KeyValuePair<string, IEnumerable<string>>>())
            .ToDictionary(h => h.Key, h => string.Join(h.Key == "User-Agent" ? " " : ", ", h.Value), StringComparer.OrdinalIgnoreCase);
        var body = request.Content is null ? [] : await request.Content.ReadAsByteArrayAsync(cancellationToken);
        var recorded = new Recorded(request.Method.Method, request.RequestUri!.AbsoluteUri, headers, body, request.Version);
        int index;
        lock (_lock)
        {
            index = Requests.Count;
            Requests.Add(recorded);
        }

        var response = await answers[Math.Min(index, answers.Length - 1)](recorded, cancellationToken);
        response.RequestMessage = request;
        return response;
    }

    protected override void Dispose(bool disposing) => Disposed = true;

    public TaskToHumanClient Client(Action<TaskToHumanOptions>? configure = null)
    {
        var options = new TaskToHumanOptions { ApiKey = ApiKey, BaseUrl = new(BaseUrl), TimeProvider = Time };
        configure?.Invoke(options);
        return new TaskToHumanClient(new HttpClient(this), options);
    }

    public static Func<Recorded, CancellationToken, Task<HttpResponseMessage>> Json(int status, object? body, params (string Name, string Value)[] headers) =>
        Text(status, body as string ?? JsonSerializer.Serialize(body), "application/json", headers);

    public static Func<Recorded, CancellationToken, Task<HttpResponseMessage>> Text(int status, string body, string type = "text/html", params (string Name, string Value)[] headers) =>
        Bytes(status, Encoding.UTF8.GetBytes(body), type, headers);

    public static Func<Recorded, CancellationToken, Task<HttpResponseMessage>> Bytes(int status, byte[] body, string type, params (string Name, string Value)[] headers) =>
        (_, _) =>
        {
            var response = new HttpResponseMessage((HttpStatusCode)status) { Content = new ByteArrayContent(body) };
            response.Content.Headers.TryAddWithoutValidation("Content-Type", type);
            foreach (var (name, value) in headers)
            {
                if (!response.Headers.TryAddWithoutValidation(name, value))
                {
                    response.Content.Headers.TryAddWithoutValidation(name, value);
                }
            }

            return Task.FromResult(response);
        };

    public static Func<Recorded, CancellationToken, Task<HttpResponseMessage>> Problem(int status, string code, params (string Name, string Value)[] headers) =>
        Json(status, new { title = "Refused.", status, code }, headers);

    public static Func<Recorded, CancellationToken, Task<HttpResponseMessage>> Throw(Func<Exception> error) => (_, _) => throw error();

    public static readonly Func<Recorded, CancellationToken, Task<HttpResponseMessage>> Drop = Throw(() => new HttpRequestException("connection reset"));

    /// <summary>Never answers: ends only when the request is cancelled.</summary>
    public static readonly Func<Recorded, CancellationToken, Task<HttpResponseMessage>> Hang = async (_, ct) =>
    {
        await Task.Delay(Timeout.Infinite, ct);
        throw new InvalidOperationException();
    };
}

/// <summary>
/// A clock that never makes a test wait: a delay passes at once, moves the clock and is written down. The per-attempt
/// timeout is the exception (30 s, 15 s for a refresh, and 14 s for a test that sets it): it is written down too, but
/// only fires when <see cref="RequestTimeouts"/> says so.
/// </summary>
internal sealed class TestTime : TimeProvider
{
    private readonly object _lock = new();
    private DateTimeOffset _now = new(2026, 12, 22, 12, 0, 0, TimeSpan.Zero);

    public List<double> Delays { get; } = [];
    public List<double> Timeouts { get; } = [];
    /// <summary>When each attempt with a timeout started.</summary>
    public List<DateTimeOffset> Attempts { get; } = [];
    public bool RequestTimeouts { get; set; }
    public bool StopDelays { get; set; }

    public void Advance(TimeSpan time)
    {
        lock (_lock)
        {
            _now += time;
        }
    }

    public override DateTimeOffset GetUtcNow()
    {
        lock (_lock)
        {
            return _now;
        }
    }

    public override long TimestampFrequency => TimeSpan.TicksPerSecond;
    public override long GetTimestamp() => GetUtcNow().Ticks;

    public override ITimer CreateTimer(TimerCallback callback, object? state, TimeSpan dueTime, TimeSpan period)
    {
        var requestTimeout = dueTime.TotalSeconds is 14 or 15 or 30;
        if (dueTime != Timeout.InfiniteTimeSpan)
        {
            lock (_lock)
            {
                (requestTimeout ? Timeouts : Delays).Add(dueTime.TotalSeconds);
                if (requestTimeout)
                {
                    Attempts.Add(_now);
                }
            }
        }

        if (dueTime != Timeout.InfiniteTimeSpan && (requestTimeout ? RequestTimeouts : !StopDelays))
        {
            Advance(dueTime);
            ThreadPool.QueueUserWorkItem(_ => callback(state));
        }

        return new Timer();
    }

    private sealed class Timer : ITimer
    {
        public bool Change(TimeSpan dueTime, TimeSpan period) => true;
        public void Dispose() { }
        public ValueTask DisposeAsync() => ValueTask.CompletedTask;
    }
}

/// <summary>The repository's shared fixtures, read where they are.</summary>
internal static class Repo
{
    private static readonly string Root = FindRoot();

    public static string Read(string path) => File.ReadAllText(Path.Combine(Root, path));
    public static JsonNode Json(string path) => JsonNode.Parse(Read(path))!;

    /// <summary>One of fixtures/api/*.json: the docs' request and answer, checked against the real API.</summary>
    public static Fixture Fixture(string name)
    {
        var json = Json($"fixtures/api/{name}.json");
        return new(
            json["request"]!["path"]!.GetValue<string>(), json["request"]!["body"], json["request"]!["headers"]?["Idempotency-Key"]?.GetValue<string>(),
            json["response"]!["status"]!.GetValue<int>(), json["response"]!["body"]!);
    }

    private static string FindRoot()
    {
        for (var directory = new DirectoryInfo(AppContext.BaseDirectory); directory is not null; directory = directory.Parent)
        {
            if (File.Exists(Path.Combine(directory.FullName, "fixtures", "callback-signature.json")))
            {
                return directory.FullName;
            }
        }

        throw new InvalidOperationException("The tests run inside the tasktohuman-integrations repository, for its fixtures/.");
    }
}

internal sealed record Fixture(string Path, JsonNode? RequestBody, string? IdempotencyKey, int Status, JsonNode Body)
{
    public Func<Recorded, CancellationToken, Task<HttpResponseMessage>> Answer => FakeApi.Json(Status, Body.ToJsonString());
}

internal static class SameJson
{
    /// <summary>Compares what was parsed with what was sent: a null equals a missing property, and times are compared as times.</summary>
    public static void Assert(JsonNode? expected, JsonNode? actual) =>
        Xunit.Assert.Equal(Normal(expected)?.ToJsonString(), Normal(actual)?.ToJsonString());

    public static void Assert<T>(JsonNode expected, T actual) where T : class =>
        Assert(expected, JsonSerializer.SerializeToNode(actual, typeof(T), ApiJson.Default));

    private static JsonNode? Normal(JsonNode? node) => node switch
    {
        JsonObject o => new JsonObject(o
            .Where(p => p.Value is not null && !(p.Key == "removed" && p.Value.GetValueKind() == JsonValueKind.False))
            .OrderBy(p => p.Key, StringComparer.Ordinal).Select(p => KeyValuePair.Create(p.Key, Normal(p.Value)))),
        JsonArray a => new JsonArray([.. a.Select(Normal)]),
        JsonValue v when v.GetValueKind() == JsonValueKind.String && v.ToString() is { Length: > 18 } s && s[10] == 'T' && DateTimeOffset.TryParse(s, out var time) => time.UtcTicks,
        _ => node?.DeepClone(),
    };
}
