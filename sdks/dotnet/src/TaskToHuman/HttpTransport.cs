using System.Net.Http.Headers;

namespace TaskToHuman;

/// <summary>Which failures a request may be retried on.</summary>
internal enum RetryMode
{
    /// <summary>429, 500, 502, 503, 504, network failures and timeouts: sending it twice does no harm.</summary>
    Safe,

    /// <summary>Only a 429, which the server refused before doing anything: a lost success followed by a retry would mislead or do harm.</summary>
    RateLimitOnly,
}

/// <summary>Tighter limits for a request that does harm when it is repeated late.</summary>
/// <param name="AttemptTimeout">The longest an attempt may take, unless the caller chose a shorter time or none.</param>
/// <param name="LastStart">No attempt starts later than this after the first one started.</param>
internal sealed record RetryLimits(TimeSpan AttemptTimeout, TimeSpan LastStart);

/// <summary>An answer, read completely.</summary>
internal sealed record Answer(int Status, byte[] Body, TimeSpan? RetryAfter, bool TokenRefused, ContentDispositionHeaderValue? Disposition)
{
    public bool IsSuccess => Status is >= 200 and < 300;
}

/// <summary>Sends requests through an HttpClient with the SDK's optional retries and timeout. Never changes the HttpClient.</summary>
internal sealed class HttpTransport
{
    /// <summary>A Retry-After longer than this is not waited for: the error is thrown at once.</summary>
    private static readonly TimeSpan MaxRetryAfter = TimeSpan.FromSeconds(60);

    private static readonly ProductInfoHeaderValue UserAgent =
        new("tasktohuman-dotnet", typeof(HttpTransport).Assembly.GetName().Version!.ToString(3));

    private readonly HttpClient _http;
    private readonly TimeSpan _timeout;
    private readonly int _maxRetries;
    private readonly TimeProvider _time;

    public HttpTransport(HttpClient http, TimeSpan timeout, int maxRetries, TimeProvider time)
    {
        ArgumentNullException.ThrowIfNull(http);
        ArgumentNullException.ThrowIfNull(time);
        ArgumentOutOfRangeException.ThrowIfNegative(maxRetries);
        // The upper bound is the longest delay a timer takes.
        if (timeout != Timeout.InfiniteTimeSpan && (timeout <= TimeSpan.Zero || timeout.TotalMilliseconds > int.MaxValue))
        {
            throw new ArgumentOutOfRangeException(nameof(timeout), "The timeout must be positive, or Timeout.InfiniteTimeSpan for none.");
        }

        (_http, _timeout, _maxRetries, _time) = (http, timeout, maxRetries, time);
    }

    /// <summary>The HttpClient the SDK makes when the caller gives none: no redirects, no timeout of its own.</summary>
    public static HttpClient CreateHttpClient() =>
        new(new SocketsHttpHandler { AllowAutoRedirect = false, PooledConnectionLifetime = TimeSpan.FromMinutes(5) }) { Timeout = Timeout.InfiniteTimeSpan };

    /// <summary>
    /// Sends the request, again when allowed, and returns the last answer whatever its status. Throws
    /// <see cref="ApiConnectionException"/> when there was none. <paramref name="createRequest"/> runs for every attempt.
    /// </summary>
    public async Task<Answer> SendAsync(Func<HttpRequestMessage> createRequest, RetryMode retry, CancellationToken cancellationToken, RetryLimits? limits = null)
    {
        var attemptTimeout = limits is not null && _timeout > limits.AttemptTimeout ? limits.AttemptTimeout : _timeout;
        var started = _time.GetTimestamp();
        for (var attempt = 0; ; attempt++)
        {
            cancellationToken.ThrowIfCancellationRequested();
            var canRetry = attempt < _maxRetries;
            var backoff = TimeSpan.FromSeconds(0.5 * Math.Pow(2, Math.Min(attempt, 10))); // 0.5 s, then 1 s, then 2 s, …
            using var request = createRequest();
            using var timeout = new CancellationTokenSource(attemptTimeout, _time);
            using var either = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken, timeout.Token);

            Answer answer;
            try
            {
                answer = await SendOnceAsync(request, either.Token).ConfigureAwait(false);
            }
            catch (Exception error) when (error is not ApiConnectionException)
            {
                cancellationToken.ThrowIfCancellationRequested();

                // HttpClient's own failures: network, a broken answer, or a timeout (ours or the HttpClient's). Anything
                // else comes from the caller's pipeline, such as an open circuit: retrying would work against it.
                var transient = error is HttpRequestException or IOException or OperationCanceledException;
                if (transient && canRetry && retry == RetryMode.Safe && await WaitAsync(backoff).ConfigureAwait(false))
                {
                    continue;
                }

                throw timeout.IsCancellationRequested
                    ? new ApiConnectionException($"The API did not answer within {attemptTimeout.TotalSeconds} s.", error)
                    : new ApiConnectionException("The request to the API failed before an answer arrived.", error);
            }

            var retryable = answer.Status == 429 || (retry == RetryMode.Safe && answer.Status is 500 or 502 or 503 or 504);
            if (!canRetry || !retryable || answer.RetryAfter > MaxRetryAfter || !await WaitAsync(answer.RetryAfter ?? backoff).ConfigureAwait(false))
            {
                return answer;
            }
        }

        // Waits before the next attempt. False when that attempt would start too late: at once when the wait is too long,
        // or afterwards when it took longer than asked.
        async Task<bool> WaitAsync(TimeSpan delay)
        {
            if (_time.GetElapsedTime(started) + delay > limits?.LastStart)
            {
                return false;
            }

            await Task.Delay(delay, _time, cancellationToken).ConfigureAwait(false);
            return !(_time.GetElapsedTime(started) > limits?.LastStart);
        }
    }

    private async Task<Answer> SendOnceAsync(HttpRequestMessage request, CancellationToken cancellationToken)
    {
        // A request made by hand ignores these two settings of the HttpClient unless it copies them.
        request.Version = _http.DefaultRequestVersion;
        request.VersionPolicy = _http.DefaultVersionPolicy;
        request.Headers.UserAgent.Add(UserAgent);

        using var response = await _http.SendAsync(request, cancellationToken).ConfigureAwait(false);
        var status = (int)response.StatusCode;
        if (status is >= 300 and < 400)
        {
            throw new ApiConnectionException($"The API answered with a redirect ({status}); the SDK does not follow redirects. Check the base URL.");
        }

        return new Answer(
            status,
            await response.Content.ReadAsByteArrayAsync(cancellationToken).ConfigureAwait(false),
            response.Headers.RetryAfter?.Delta,
            status == 401 && response.Headers.WwwAuthenticate.Any(h => h.Parameter?.Contains("\"invalid_token\"", StringComparison.Ordinal) == true),
            response.Content.Headers.ContentDisposition);
    }
}

/// <summary>Checks shared by the two clients.</summary>
internal static class Check
{
    /// <summary>The URL without a trailing slash. Https only, plain http for localhost; no credentials, query or fragment.</summary>
    public static string BaseUrl(Uri url, string name)
    {
        ArgumentNullException.ThrowIfNull(url, name);
        if (!url.IsAbsoluteUri || !IsSecure(url))
        {
            throw new ArgumentException($"{name} must be an https URL (plain http only for localhost).", name);
        }

        if (url.UserInfo != "" || url.Query != "" || url.Fragment != "")
        {
            throw new ArgumentException($"{name} must not contain credentials, a query or a fragment.", name);
        }

        return url.GetLeftPart(UriPartial.Path).TrimEnd('/');
    }

    public static bool IsSecure(Uri url) =>
        url.Scheme == Uri.UriSchemeHttps ||
        (url.Scheme == Uri.UriSchemeHttp && (url.Host is "localhost" or "127.0.0.1" or "[::1]" || url.Host.EndsWith(".localhost", StringComparison.Ordinal)));

    /// <summary>True for a value that can be a bearer credential: visible ASCII only.</summary>
    public static bool IsVisibleAscii(string value) => value.Length > 0 && value.All(c => c is >= '!' and <= '~');
}
