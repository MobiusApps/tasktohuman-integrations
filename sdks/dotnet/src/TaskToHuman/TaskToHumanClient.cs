using System.Globalization;
using System.Net.Http.Headers;
using System.Runtime.CompilerServices;
using System.Text.Json;
using System.Text.Json.Serialization.Metadata;
using System.Text.RegularExpressions;

namespace TaskToHuman;

/// <summary>The TaskToHuman API client. Thread-safe; keep one and share it. Server-side only: it holds your credentials.</summary>
public sealed class TaskToHumanClient : ITaskToHumanClient, IDisposable
{
    private const string JsonType = "application/json";

    private readonly HttpTransport _transport;
    private readonly HttpClient? _ownedHttp;
    private readonly string _baseUrl;
    private readonly string? _credential;
    private readonly IAccessTokenSource? _tokenSource;
    private readonly TimeProvider _time;

    /// <summary>Creates a client with an HttpClient of its own; dispose the client to close it.</summary>
    public TaskToHumanClient(TaskToHumanOptions options) : this(HttpTransport.CreateHttpClient(), options, ownsHttp: true) { }

    /// <summary>
    /// Creates a client that sends through your HttpClient, with whatever handlers, proxy, certificates or resilience
    /// pipeline it has. The SDK never changes it (no base address, default headers or timeout) and never disposes it.
    /// Set <c>AllowAutoRedirect = false</c> on its primary handler: the SDK refuses redirects, but only sees those that are
    /// not followed.
    /// </summary>
    public TaskToHumanClient(HttpClient httpClient, TaskToHumanOptions options) : this(httpClient, options, ownsHttp: false) { }

    private TaskToHumanClient(HttpClient httpClient, TaskToHumanOptions options, bool ownsHttp)
    {
        ArgumentNullException.ThrowIfNull(httpClient);
        ArgumentNullException.ThrowIfNull(options);
        if (new object?[] { options.ApiKey, options.AccessToken, options.AccessTokenSource }.Count(c => c is not null) != 1)
        {
            throw new ArgumentException("Give exactly one of ApiKey, AccessToken and AccessTokenSource.", nameof(options));
        }

        _tokenSource = options.AccessTokenSource;
        _credential = (options.ApiKey ?? options.AccessToken)?.Trim();
        if (_credential is not null && !Check.IsVisibleAscii(_credential))
        {
            // Never echo it: it may be a real key with a stray character.
            throw new ArgumentException("The API key or access token must be printable ASCII without spaces.", nameof(options));
        }

        _baseUrl = Check.BaseUrl(options.BaseUrl, nameof(options.BaseUrl));
        _time = options.TimeProvider;
        _ownedHttp = ownsHttp ? httpClient : null;
        _transport = new HttpTransport(httpClient, options.Timeout, options.MaxRetries, options.TimeProvider);
    }

    /// <inheritdoc/>
    public async Task<HumanTask> CreateTaskAsync(CreateTaskRequest request, string? idempotencyKey = null, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(request);
        idempotencyKey ??= Guid.NewGuid().ToString();
        if (!IsIdempotencyKey(idempotencyKey))
        {
            throw new ArgumentException("An idempotency key is 1 to 255 printable ASCII characters, with no space at either end.", nameof(idempotencyKey));
        }

        try
        {
            // The API matches a retry by the files' content and names, not their ids: calling again with the same key and
            // files uploads them again and returns the same task.
            var files = new List<string>();
            foreach (var file in request.Files ?? [])
            {
                files.Add(file.Id ?? (await UploadAttachmentAsync(file.Upload!, cancellationToken).ConfigureAwait(false)).Id);
            }

            // An empty list is left out: the API reads [] as a different request when it compares a retry.
            var body = JsonSerializer.SerializeToUtf8Bytes(
                new CreateTaskBody(
                    request.TaskType, request.Title, request.Payload, request.CallbackUrl, request.DeadlineMinutes, request.Owner,
                    request.Approvers is { Count: > 0 } approvers ? approvers : null,
                    request.Chain is { Count: > 0 } chain ? chain : null,
                    request.Urgency,
                    files.Count > 0 ? files : null),
                ApiJson.Default.CreateTaskBody);
            var call = new Call(HttpMethod.Post, "/v1/tasks")
            {
                IdempotencyKey = idempotencyKey,
                Content = () => new ByteArrayContent(body) { Headers = { ContentType = new MediaTypeHeaderValue(JsonType) } },
            };
            return await SendAsync(call, ApiJson.Default.HumanTask, cancellationToken).ConfigureAwait(false);
        }
        catch (TaskToHumanException error)
        {
            error.IdempotencyKey = idempotencyKey;
            throw;
        }
    }

    /// <inheritdoc/>
    public async Task<StagedFile> UploadAttachmentAsync(FileUpload file, CancellationToken cancellationToken = default)
    {
        ArgumentNullException.ThrowIfNull(file);
        ArgumentException.ThrowIfNullOrWhiteSpace(file.Name, nameof(file));
        var call = new Call(HttpMethod.Post, "/v1/attachments")
        {
            Content = () =>
            {
                var part = new ReadOnlyMemoryContent(file.Content);
                part.Headers.ContentType = new MediaTypeHeaderValue("application/octet-stream");
                part.Headers.ContentDisposition = new ContentDispositionHeaderValue("form-data")
                {
                    Name = "\"file\"",
                    // The plain name can't hold a quote; the extended one (RFC 5987) has the exact name.
                    FileName = $"\"{file.Name.Replace('"', '_').Replace('\\', '_')}\"",
                    FileNameStar = file.Name,
                };
                return new MultipartFormDataContent { part };
            },
        };
        return await SendAsync(call, ApiJson.Default.StagedFile, cancellationToken).ConfigureAwait(false);
    }

    /// <inheritdoc/>
    public async Task<HumanTask> GetTaskAsync(string id, CancellationToken cancellationToken = default) =>
        await SendAsync(new Call(HttpMethod.Get, $"/v1/tasks/{Uuid(id, nameof(id))}"), ApiJson.Default.HumanTask, cancellationToken).ConfigureAwait(false);

    /// <inheritdoc/>
    public async Task<DownloadedFile> DownloadTaskAttachmentAsync(string id, string attachmentId, CancellationToken cancellationToken = default)
    {
        // Built from the ids, never from the entry's url, so the credentials go only to the base URL.
        var call = new Call(HttpMethod.Get, $"/v1/tasks/{Uuid(id, nameof(id))}/attachments/{Uuid(attachmentId, nameof(attachmentId))}")
        {
            Accept = "application/octet-stream, application/problem+json",
        };
        var answer = await SendAsync(call, cancellationToken).ConfigureAwait(false);
        return new DownloadedFile { Content = answer.Body, FileName = answer.Disposition?.FileNameStar ?? Unquote(answer.Disposition?.FileName) };
    }

    /// <inheritdoc/>
    public Task<TaskList> ListTasksAsync(ListTasksParams? parameters = null, CancellationToken cancellationToken = default) =>
        ListTasksAsync(parameters ?? new(), parameters?.Cursor, parameters?.Limit, cancellationToken);

    /// <inheritdoc/>
    public async IAsyncEnumerable<HumanTask> ListAllTasksAsync(ListTasksParams? parameters = null, [EnumeratorCancellation] CancellationToken cancellationToken = default)
    {
        parameters ??= new();
        var cursor = parameters.Cursor;
        do
        {
            var page = await ListTasksAsync(parameters, cursor, parameters.Limit ?? 100, cancellationToken).ConfigureAwait(false);
            foreach (var task in page.Data)
            {
                yield return task;
            }

            cursor = page.NextCursor;
        }
        while (!string.IsNullOrEmpty(cursor));
    }

    /// <inheritdoc/>
    public async Task<HumanTask> CancelTaskAsync(string id, CancellationToken cancellationToken = default) =>
        // A cancel that succeeded but whose answer was lost would come back from a retry as a misleading 409.
        await SendAsync(
            new Call(HttpMethod.Post, $"/v1/tasks/{Uuid(id, nameof(id))}/cancel") { Retry = RetryMode.RateLimitOnly },
            ApiJson.Default.HumanTask, cancellationToken).ConfigureAwait(false);

    /// <inheritdoc/>
    public Task<TaskTypeList> ListTaskTypesAsync(ListTaskTypesParams? parameters = null, CancellationToken cancellationToken = default) =>
        SendAsync(
            new Call(HttpMethod.Get, "/v1/task-types" + Query(("limit", parameters?.Limit), ("cursor", parameters?.Cursor))),
            ApiJson.Default.TaskTypeList, cancellationToken);

    /// <inheritdoc/>
    public async Task<TaskType> GetTaskTypeAsync(string key, CancellationToken cancellationToken = default)
    {
        // Anything else could change the request's path.
        if (key is not { Length: >= 1 and <= 255 } || !key.All(c => char.IsAsciiLetterOrDigit(c) || c is '_' or '-'))
        {
            throw new ArgumentException("A task type key is letters, digits, _ and - (such as approve_refund).", nameof(key));
        }

        return await SendAsync(new Call(HttpMethod.Get, $"/v1/task-types/{key}"), ApiJson.Default.TaskType, cancellationToken).ConfigureAwait(false);
    }

    /// <inheritdoc/>
    public Task<HumanList> ListHumansAsync(ListHumansParams? parameters = null, CancellationToken cancellationToken = default) =>
        SendAsync(
            new Call(HttpMethod.Get, "/v1/humans" + Query(("group", parameters?.Group), ("limit", parameters?.Limit), ("cursor", parameters?.Cursor))),
            ApiJson.Default.HumanList, cancellationToken);

    /// <inheritdoc/>
    public Task<Me> GetMeAsync(CancellationToken cancellationToken = default) =>
        SendAsync(new Call(HttpMethod.Get, "/v1/me"), ApiJson.Default.Me, cancellationToken);

    /// <inheritdoc/>
    public Task<PlanEntitlements> GetEntitlementsAsync(CancellationToken cancellationToken = default) =>
        SendAsync(new Call(HttpMethod.Get, "/v1/entitlements"), ApiJson.Default.PlanEntitlements, cancellationToken);

    /// <inheritdoc/>
    public async Task<HumanTask> WaitForDecisionAsync(string id, WaitOptions? options = null, CancellationToken cancellationToken = default)
    {
        options ??= new();
        if (options.InitialInterval <= TimeSpan.Zero || options.MaxInterval <= TimeSpan.Zero)
        {
            throw new ArgumentException("The intervals must be positive.", nameof(options));
        }

        var started = _time.GetTimestamp();
        var interval = options.InitialInterval;
        while (true)
        {
            var task = await GetTaskAsync(id, cancellationToken).ConfigureAwait(false);
            if (task.State is TaskStates.Resolved or TaskStates.Expired or TaskStates.Cancelled)
            {
                return task;
            }

            var remaining = options.Timeout - _time.GetElapsedTime(started);
            if (remaining <= TimeSpan.Zero)
            {
                throw new WaitTimeoutException(task, options.Timeout);
            }

            await Task.Delay(interval < remaining ? interval : remaining, _time, cancellationToken).ConfigureAwait(false);
            interval = interval * 2 < options.MaxInterval ? interval * 2 : options.MaxInterval;
        }
    }

    /// <summary>Closes the HttpClient the SDK made. An HttpClient you gave is left alone.</summary>
    public void Dispose() => _ownedHttp?.Dispose();

    private Task<TaskList> ListTasksAsync(ListTasksParams filter, string? cursor, int? limit, CancellationToken cancellationToken) =>
        SendAsync(
            new Call(HttpMethod.Get, "/v1/tasks" + Query(
                ("state", filter.State), ("task_type", filter.TaskType), ("created_after", filter.CreatedAfter), ("created_before", filter.CreatedBefore),
                ("finished_after", filter.FinishedAfter), ("expand", filter.Expand), ("cursor", cursor), ("limit", limit))),
            ApiJson.Default.TaskList, cancellationToken);

    /// <summary>One API call. The content is made again for every attempt.</summary>
    private sealed record Call(HttpMethod Method, string PathAndQuery)
    {
        public Func<HttpContent>? Content { get; init; }
        public string? IdempotencyKey { get; init; }
        public string Accept { get; init; } = JsonType;
        public RetryMode Retry { get; init; } = RetryMode.Safe;
    }

    private async Task<T> SendAsync<T>(Call call, JsonTypeInfo<T> typeInfo, CancellationToken cancellationToken) where T : class
    {
        var answer = await SendAsync(call, cancellationToken).ConfigureAwait(false);
        return JsonHelp.TryParse(answer.Body, typeInfo)
            ?? throw new TaskToHumanException($"The API answered {answer.Status} with a body that is not the expected JSON.");
    }

    private async Task<Answer> SendAsync(Call call, CancellationToken cancellationToken)
    {
        var token = await GetTokenAsync(null, cancellationToken).ConfigureAwait(false);
        var answer = await _transport.SendAsync(() => CreateRequest(call, token), call.Retry, cancellationToken).ConfigureAwait(false);
        if (answer.TokenRefused && _tokenSource is not null)
        {
            // Refused before anything was done: safe to send once more, whatever the call.
            token = await GetTokenAsync(token, cancellationToken).ConfigureAwait(false);
            answer = await _transport.SendAsync(() => CreateRequest(call, token), call.Retry, cancellationToken).ConfigureAwait(false);
        }

        return answer.IsSuccess ? answer : throw ApiException.From(answer);
    }

    private async ValueTask<string> GetTokenAsync(string? refusedToken, CancellationToken cancellationToken)
    {
        if (_tokenSource is null)
        {
            return _credential!;
        }

        var token = await _tokenSource.GetAccessTokenAsync(refusedToken, cancellationToken).ConfigureAwait(false);
        return token is not null && Check.IsVisibleAscii(token)
            ? token
            : throw new InvalidOperationException("The access token source returned a value that is not printable ASCII without spaces.");
    }

    private HttpRequestMessage CreateRequest(Call call, string token)
    {
        var request = new HttpRequestMessage(call.Method, _baseUrl + call.PathAndQuery) { Content = call.Content?.Invoke() };
        request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        request.Headers.Accept.ParseAdd(call.Accept);
        if (call.IdempotencyKey is not null)
        {
            request.Headers.TryAddWithoutValidation("Idempotency-Key", call.IdempotencyKey);
        }

        return request;
    }

    /// <summary>The query string: values that are not set are left out, a time is sent as ISO 8601 in UTC.</summary>
    private static string Query(params (string Name, object? Value)[] parameters)
    {
        var pairs = parameters.Where(p => p.Value is not null).Select(p =>
        {
            var text = p.Value is DateTimeOffset time
                ? time.UtcDateTime.ToString("yyyy-MM-dd'T'HH:mm:ss.FFFFFFF'Z'", CultureInfo.InvariantCulture)
                : Convert.ToString(p.Value, CultureInfo.InvariantCulture)!;
            return $"{p.Name}={Uri.EscapeDataString(text)}";
        }).ToList();
        return pairs.Count == 0 ? "" : "?" + string.Join('&', pairs);
    }

    /// <summary>The id in its standard form. Anything that is not a UUID is refused before it can change the request's path.</summary>
    private static string Uuid(string id, string name) =>
        id?.Length == 36 && Guid.TryParseExact(id, "D", out var uuid) ? uuid.ToString("D") : throw new ArgumentException("The id must be a UUID.", name);

    private static bool IsIdempotencyKey(string key) =>
        key.Length is >= 1 and <= 255 && key.All(c => c is >= ' ' and <= '~') && key[0] != ' ' && key[^1] != ' ';

    /// <summary>A header's quoted string without its quotes (newer .NET versions remove them already) and escapes.</summary>
    private static string? Unquote(string? value)
    {
        if (value is { Length: >= 2 } && value[0] == '"' && value[^1] == '"')
        {
            value = value[1..^1];
        }

        return value is null ? null : Regex.Replace(value, @"\\(.)", "$1");
    }
}
