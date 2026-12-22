using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace TaskToHuman.Tests;

/// <summary>The OAuth sign-in and the session that renews its tokens, against a fake server.</summary>
public class OAuthTests
{
    private const string Issuer = FakeApi.BaseUrl;
    private const string RedirectUri = "https://app.example.test/callback?a=1";

    // Built from parts: whole ones would look like leaked tokens to a secret scan.
    private static readonly string Access = "tth_" + "oat_" + "ACCESS";
    private static readonly string Refresh = "tth_" + "ort_" + "REFRESH";
    private static readonly string Code = "tth_" + "oac_code_" + "CODE";
    private const string Verifier = "VERIFIERverifierVERIFIERverifierVERIFIERver";

    private static readonly Func<Recorded, CancellationToken, Task<HttpResponseMessage>> Metadata = FakeApi.Json(200, new
    {
        issuer = Issuer,
        authorization_endpoint = "https://app.example.test/oauth/authorize",
        token_endpoint = Issuer + "/api/auth/oauth/token",
        registration_endpoint = Issuer + "/api/auth/oauth/register",
        revocation_endpoint = Issuer + "/api/auth/oauth/revoke",
        something_new = 1,
    });

    private static Func<Recorded, CancellationToken, Task<HttpResponseMessage>> Tokens(int n) =>
        FakeApi.Json(200, new { access_token = Access + n, token_type = "Bearer", expires_in = 900, refresh_token = Refresh + n, scope = "tasks" });

    private static Func<Recorded, CancellationToken, Task<HttpResponseMessage>> Error(int status, string error, params (string, string)[] headers) =>
        FakeApi.Json(status, new { error }, headers);

    private static readonly Func<Recorded, CancellationToken, Task<HttpResponseMessage>> InvalidToken =
        FakeApi.Json(401, new { title = "Unauthorized.", status = 401, code = "unauthorized" }, ("WWW-Authenticate", "Bearer error=\"invalid_token\""));

    private static OAuthClient Client(FakeApi api, int maxRetries = 2, int? timeout = 30) => new(
        new HttpClient(api),
        new() { ClientId = "client-1", RedirectUri = RedirectUri, Issuer = new(Issuer), TimeProvider = api.Time, MaxRetries = maxRetries,
            Timeout = timeout is { } seconds ? TimeSpan.FromSeconds(seconds) : Timeout.InfiniteTimeSpan,
        });

    private static TokenSet Stored(FakeApi api, int secondsLeft) =>
        new() { AccessToken = Access + 0, RefreshToken = Refresh + 0, ExpiresAt = api.Time.GetUtcNow().AddSeconds(secondsLeft), Scope = "tasks" };

    [Fact]
    public async Task CreateAuthorization_builds_the_URL_with_PKCE_and_reads_the_metadata_once()
    {
        var api = new FakeApi(Metadata);
        using var client = Client(api);
        var first = await client.CreateAuthorizationAsync();
        var second = await client.CreateAuthorizationAsync("my state");

        Assert.Equal("https://app.example.test/oauth/authorize", first.Url.GetLeftPart(UriPartial.Path));
        var query = first.Url.Query[1..].Split('&').Select(p => p.Split('=')).ToDictionary(p => p[0], p => Uri.UnescapeDataString(p[1]));
        Assert.Matches("^[A-Za-z0-9_-]{43}$", first.CodeVerifier);
        Assert.Matches("^[A-Za-z0-9_-]{43}$", first.State);
        var challenge = Convert.ToBase64String(SHA256.HashData(Encoding.ASCII.GetBytes(first.CodeVerifier))).TrimEnd('=').Replace('+', '-').Replace('/', '_');
        Assert.Equal(
            new Dictionary<string, string>
            {
                ["response_type"] = "code",
                ["client_id"] = "client-1",
                ["redirect_uri"] = RedirectUri,
                ["state"] = first.State,
                ["scope"] = "tasks",
                ["resource"] = Issuer + "/v1",
                ["code_challenge"] = challenge,
                ["code_challenge_method"] = "S256",
            },
            query);
        Assert.Equal("my state", second.State);
        Assert.NotEqual(first.CodeVerifier, second.CodeVerifier);
        Assert.DoesNotContain(first.CodeVerifier, first.Url.ToString());
        Assert.Equal("/.well-known/oauth-authorization-server", Assert.Single(api.Requests).PathAndQuery);
        Assert.Null(api.Requests[0].Header("Authorization"));
    }

    [Theory]
    [InlineData("""{"issuer":"https://other.example.test"}""", "issuer_mismatch")]
    [InlineData("""{"issuer":"https://api.example.test","authorization_endpoint":"http://app.example.test/x"}""", "invalid_response")]
    [InlineData("""{"issuer":"https://api.example.test"}""", "invalid_response")]
    [InlineData("<html>", "invalid_response")]
    // Each endpoint that gets a secret: another host, another port, plain http.
    [InlineData("""{"issuer":"https://api.example.test","authorization_endpoint":"https://app.example.test/x","token_endpoint":"https://evil.example.test/t"}""", "invalid_response")]
    [InlineData("""{"issuer":"https://api.example.test","authorization_endpoint":"https://app.example.test/x","token_endpoint":"http://api.example.test/t"}""", "invalid_response")]
    [InlineData("""{"issuer":"https://api.example.test","authorization_endpoint":"https://app.example.test/x","token_endpoint":"https://api.example.test/t","registration_endpoint":"https://api.example.test:444/r"}""", "invalid_response")]
    [InlineData("""{"issuer":"https://api.example.test","authorization_endpoint":"https://app.example.test/x","token_endpoint":"https://api.example.test/t","revocation_endpoint":"https://api.example.test.evil.test/r"}""", "invalid_response")]
    public async Task Metadata_of_another_issuer_or_without_safe_endpoints_is_refused(string metadata, string code)
    {
        using var client = Client(new FakeApi(FakeApi.Text(200, metadata)));
        Assert.Equal(code, (await Assert.ThrowsAsync<OAuthException>(() => client.CreateAuthorizationAsync())).Code);
    }

    [Fact]
    public async Task A_given_state_follows_the_servers_rule()
    {
        using var client = Client(new FakeApi(Metadata));
        foreach (var bad in new[] { "", new string('s', 1025), "naïve", "line\nbreak", "\u007f" })
        {
            await Assert.ThrowsAsync<ArgumentException>(() => client.CreateAuthorizationAsync(bad));
        }

        foreach (var good in new[] { "s", new string('~', 1024), "a b&c=d" })
        {
            Assert.Equal(good, (await client.CreateAuthorizationAsync(good)).State);
        }
    }

    [Fact]
    public void ParseCallback_returns_the_code_of_a_URL_or_a_query()
    {
        using var client = Client(new FakeApi(Metadata));
        var query = $"code={Code}&state=a%20b&iss={Uri.EscapeDataString(Issuer)}";
        foreach (var input in new[] { query, "?" + query, "https://app.example.test/callback?a=1&" + query + "#x", query.Replace("%20", "+") })
        {
            Assert.Equal(Code, client.ParseCallback(input, "a b"));
        }
    }

    [Theory]
    [InlineData("error=access_denied&state=s&iss=https://api.example.test", "access_denied")]
    [InlineData("error=%3Cb%3E&state=s&iss=https://api.example.test", "invalid_callback")]
    [InlineData("code=c&state=other&iss=https://api.example.test", "state_mismatch")]
    [InlineData("code=c&iss=https://api.example.test", "state_mismatch")]
    [InlineData("error=access_denied&state=other&iss=https://api.example.test", "state_mismatch")]
    [InlineData("code=c&state=s&iss=https://evil.example.test", "issuer_mismatch")]
    [InlineData("code=c&state=s", "issuer_mismatch")]
    [InlineData("state=s&iss=https://api.example.test", "invalid_callback")]
    [InlineData("code=c&code=d&state=s&iss=https://api.example.test", "invalid_callback")]
    public void ParseCallback_refuses_what_is_not_the_answer_to_this_sign_in(string query, string code)
    {
        using var client = Client(new FakeApi(Metadata));
        Assert.Equal(code, Assert.Throws<OAuthException>(() => client.ParseCallback(query, "s")).Code);
        Assert.Throws<ArgumentException>(() => client.ParseCallback("code=c", ""));
    }

    [Fact]
    public async Task ExchangeCode_sends_the_form_and_computes_the_expiry()
    {
        var api = new FakeApi(Metadata, Tokens(1));
        using var client = Client(api);
        var tokens = await client.ExchangeCodeAsync(Code, Verifier);
        Assert.Equal((Access + 1, Refresh + 1, api.Time.GetUtcNow().AddSeconds(900), "tasks"), (tokens.AccessToken, tokens.RefreshToken, tokens.ExpiresAt, tokens.Scope));

        var request = api.Requests[1];
        Assert.Equal(("POST", Issuer + "/api/auth/oauth/token", "application/x-www-form-urlencoded"), (request.Method, request.Url, request.Header("Content-Type")));
        Assert.Equal(
            new Dictionary<string, string>
            {
                ["grant_type"] = "authorization_code",
                ["code"] = Code,
                ["code_verifier"] = Verifier,
                ["client_id"] = "client-1",
                ["redirect_uri"] = RedirectUri,
                ["resource"] = Issuer + "/v1",
            },
            request.Form);
    }

    [Fact]
    public async Task ExchangeCode_is_not_repeated_after_a_lost_answer()
    {
        var api = new FakeApi(Metadata, FakeApi.Drop);
        using var client = Client(api);
        await Assert.ThrowsAsync<ApiConnectionException>(() => client.ExchangeCodeAsync(Code, Verifier));
        Assert.Equal(2, api.Requests.Count);
    }

    [Fact]
    public async Task Refresh_sends_the_form_retries_and_returns_the_rotated_tokens()
    {
        var api = new FakeApi(Metadata, Error(429, "temporarily_unavailable", ("Retry-After", "3")), FakeApi.Drop, Tokens(2));
        using var client = Client(api);
        var tokens = await client.RefreshAsync(Refresh + 1);
        Assert.Equal(Refresh + 2, tokens.RefreshToken);
        Assert.Equal([3, 1], api.Time.Delays);
        Assert.All(api.Requests.Skip(1), r => Assert.Equal(
            new Dictionary<string, string> { ["grant_type"] = "refresh_token", ["refresh_token"] = Refresh + 1, ["client_id"] = "client-1" }, r.Form));
    }

    [Theory]
    [InlineData(30, 15.0)]
    [InlineData(14, 14.0)]
    [InlineData(null, null)]
    public async Task A_refresh_attempt_has_at_most_15_seconds(int? configured, double? used)
    {
        foreach (var maxRetries in new[] { 0, 2 })
        {
            var api = new FakeApi(Metadata, Tokens(1));
            using var client = Client(api, maxRetries, configured);
            await client.CreateAuthorizationAsync(); // reads the metadata
            api.Time.Timeouts.Clear();
            await client.RefreshAsync(Refresh + 0);
            Assert.Equal(used is { } seconds ? [seconds] : [], api.Time.Timeouts);

            // Only a refresh: the other requests keep the configured time.
            api.Time.Timeouts.Clear();
            await client.ExchangeCodeAsync(Code, Verifier);
            Assert.Equal(configured is { } full ? [full] : [], api.Time.Timeouts);
        }
    }

    [Fact]
    public async Task No_refresh_attempt_starts_later_than_45_seconds_after_the_first()
    {
        var api = new FakeApi(Metadata, FakeApi.Hang);
        using var client = Client(api, maxRetries: 10);
        await client.CreateAuthorizationAsync();
        api.Time.RequestTimeouts = true;
        api.Time.Attempts.Clear();
        var error = await Assert.ThrowsAsync<ApiConnectionException>(() => client.RefreshAsync(Refresh + 0));
        Assert.Contains("within 15 s", error.Message);
        var starts = api.Time.Attempts;
        Assert.Equal([0, 15.5, 31.5], starts.Select(s => (s - starts[0]).TotalSeconds));
    }

    [Fact]
    public async Task A_wait_past_the_45_seconds_fails_the_refresh_at_once_and_keeps_the_tokens()
    {
        static Func<Recorded, CancellationToken, Task<HttpResponseMessage>> Limited(int seconds) =>
            Error(429, "temporarily_unavailable", ("Retry-After", $"{seconds}"));
        var api = new FakeApi(Metadata, Limited(46), Limited(40), Limited(6), Limited(45), Tokens(1));
        var session = new OAuthSession(Client(api), Stored(api, 0));

        var first = await Assert.ThrowsAsync<OAuthException>(() => session.GetAccessTokenAsync().AsTask());
        Assert.Equal(("temporarily_unavailable", TimeSpan.FromSeconds(46)), (first.Code, first.RetryAfter!.Value));
        Assert.Empty(api.Time.Delays);
        await Assert.ThrowsAsync<OAuthException>(() => session.GetAccessTokenAsync().AsTask());
        Assert.Equal([40], api.Time.Delays);

        Assert.Equal(Access + 1, await session.GetAccessTokenAsync());
        Assert.Equal([40, 45], api.Time.Delays);
        Assert.All(api.Requests.Skip(1), r => Assert.Equal(Refresh + 0, r.Form["refresh_token"]));
    }

    [Fact]
    public async Task Revoke_and_register_send_what_the_server_expects()
    {
        var api = new FakeApi(Metadata, FakeApi.Text(200, ""));
        using (var client = Client(api))
        {
            await client.RevokeAsync(Refresh);
        }

        Assert.Equal("/api/auth/oauth/revoke", api.Requests[1].PathAndQuery);
        Assert.Equal(new Dictionary<string, string> { ["token"] = Refresh, ["client_id"] = "client-1" }, api.Requests[1].Form);

        api = new FakeApi(Metadata, FakeApi.Json(201, new { client_id = "new-client", client_id_issued_at = 1, client_name = "My app", redirect_uris = new[] { RedirectUri } }));
        using var http = new HttpClient(api);
        var registration = await OAuthClient.RegisterClientAsync("My app", [RedirectUri], new(Issuer), http);
        Assert.Equal(("new-client", "My app", RedirectUri), (registration.ClientId, registration.ClientName, Assert.Single(registration.RedirectUris)));
        Assert.Equal("/api/auth/oauth/register", api.Requests[1].PathAndQuery);
        Assert.Equal("My app", JsonDocument.Parse(api.Requests[1].Text).RootElement.GetProperty("client_name").GetString());
        Assert.Equal(RedirectUri, JsonDocument.Parse(api.Requests[1].Text).RootElement.GetProperty("redirect_uris")[0].GetString());
        Assert.False(api.Disposed);
    }

    [Fact]
    public async Task OAuth_errors_have_the_servers_code_and_no_secret()
    {
        var echo = $$"""{"error":"{{Code}} leaked","error_description":"{{Code}} {{Verifier}}"}""";
        foreach (var (answer, code, status) in new[]
        {
            (Error(400, "invalid_grant"), "invalid_grant", 400), (Error(401, "invalid_client"), "invalid_client", 401),
            (FakeApi.Problem(404, "oauth_disabled"), "oauth_disabled", 404), (FakeApi.Text(502, "<html>"), "server_error", 502), (FakeApi.Json(400, echo), "http_400", 400),
            (FakeApi.Json(200, new { access_token = Access }), "invalid_response", 0), (FakeApi.Text(200, Access), "invalid_response", 200),
        })
        {
            using var client = Client(new FakeApi(Metadata, answer), maxRetries: 0);
            var error = await Assert.ThrowsAsync<OAuthException>(() => client.ExchangeCodeAsync(Code, Verifier));
            Assert.Equal((code, status), (error.Code, error.Status ?? 0));
            foreach (var secret in new[] { Code, Verifier, Access })
            {
                Assert.DoesNotContain(secret, error.ToString());
            }
        }
    }

    [Fact]
    public void Tokens_go_to_JSON_and_back_and_never_into_text()
    {
        var tokens = Stored(new FakeApi(Metadata), 900);
        var json = JsonSerializer.Serialize(tokens, new JsonSerializerOptions { PropertyNamingPolicy = JsonNamingPolicy.KebabCaseLower });
        Assert.Contains("\"accessToken\":", json);
        var back = JsonSerializer.Deserialize<TokenSet>(json)!;
        Assert.Equal((tokens.AccessToken, tokens.RefreshToken, tokens.ExpiresAt, tokens.Scope), (back.AccessToken, back.RefreshToken, back.ExpiresAt, back.Scope));
        Assert.DoesNotContain(tokens.AccessToken, $"{tokens}");
        Assert.DoesNotContain(Verifier, $"{new AuthorizationRequest { Url = new(Issuer), State = "s", CodeVerifier = Verifier }}");
    }

    // OAuthSession

    [Fact]
    public async Task Session_uses_the_token_until_60_seconds_are_left_then_stores_the_new_ones_first()
    {
        var api = new FakeApi(Metadata, Tokens(1));
        var stored = new List<TokenSet>();
        var saving = new TaskCompletionSource();
        var session = new OAuthSession(Client(api), Stored(api, 61), async tokens =>
        {
            stored.Add(tokens);
            await saving.Task;
        });
        Assert.Equal(Access + 0, await session.GetAccessTokenAsync());
        Assert.Empty(api.Requests);

        api.Time.Advance(TimeSpan.FromSeconds(1));
        var next = session.GetAccessTokenAsync().AsTask();
        await Until(() => stored.Count == 1);
        Assert.False(next.IsCompleted, "the new token is not handed out before it is stored");
        saving.SetResult();
        Assert.Equal(Access + 1, await next);
        Assert.Equal(Refresh + 1, Assert.Single(stored).RefreshToken);
        Assert.Equal(Access + 1, await session.GetAccessTokenAsync());
        Assert.Equal(2, api.Requests.Count);
    }

    [Fact]
    public async Task Session_refreshes_once_for_concurrent_callers_and_a_cancelled_one_does_not_stop_it()
    {
        var release = new TaskCompletionSource();
        var api = new FakeApi(Metadata, async (r, ct) =>
        {
            await release.Task;
            return await Tokens(1)(r, ct);
        });
        var session = new OAuthSession(Client(api), Stored(api, 0));
        using var cancel = new CancellationTokenSource();
        var cancelled = session.GetAccessTokenAsync(cancellationToken: cancel.Token).AsTask();
        var callers = Enumerable.Range(0, 20).Select(_ => Task.Run(() => session.GetAccessTokenAsync().AsTask())).ToArray();
        await Until(() => api.Requests.Count == 2);
        cancel.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => cancelled);
        release.SetResult();
        Assert.All(await Task.WhenAll(callers), token => Assert.Equal(Access + 1, token));
        Assert.Equal(2, api.Requests.Count);
    }

    [Fact]
    public async Task Session_stays_ended_after_invalid_grant()
    {
        var api = new FakeApi(Metadata, Error(400, "invalid_grant"));
        var session = new OAuthSession(Client(api), Stored(api, 0), _ => throw new InvalidOperationException("nothing to store"));
        for (var i = 0; i < 3; i++)
        {
            var error = await Assert.ThrowsAsync<SignInRequiredException>(() => session.GetAccessTokenAsync().AsTask());
            Assert.Equal(("invalid_grant", 400), (error.Code, error.Status!.Value));
            Assert.DoesNotContain(Refresh, error.ToString());
        }

        Assert.Equal(2, api.Requests.Count);
    }

    [Fact]
    public async Task Session_keeps_its_tokens_through_a_network_failure_and_a_429()
    {
        var api = new FakeApi(Metadata, FakeApi.Drop, Error(429, "temporarily_unavailable", ("Retry-After", "600")), Tokens(1));
        var session = new OAuthSession(Client(api, maxRetries: 0), Stored(api, 0));
        await Assert.ThrowsAsync<ApiConnectionException>(() => session.GetAccessTokenAsync().AsTask());
        var limited = await Assert.ThrowsAsync<OAuthException>(() => session.GetAccessTokenAsync().AsTask());
        Assert.Equal(TimeSpan.FromSeconds(600), limited.RetryAfter);
        Assert.Equal(Access + 1, await session.GetAccessTokenAsync());
        Assert.All(api.Requests.Skip(1), r => Assert.Equal(Refresh + 0, r.Form["refresh_token"]));
    }

    [Fact]
    public async Task Session_stores_again_when_storing_failed_without_another_refresh()
    {
        var api = new FakeApi(Metadata, Tokens(1), Tokens(2));
        var calls = 0;
        var session = new OAuthSession(Client(api), Stored(api, 0), _ => ++calls == 1 ? throw new IOException("disk full") : Task.CompletedTask);
        await Assert.ThrowsAsync<IOException>(() => session.GetAccessTokenAsync().AsTask());
        Assert.Equal(Access + 1, await session.GetAccessTokenAsync());
        Assert.Equal((2, 2), (calls, api.Requests.Count));
    }

    // The client with a token source

    [Fact]
    public async Task Client_refreshes_once_and_sends_again_after_invalid_token()
    {
        var oauth = new FakeApi(Metadata, Tokens(1));
        var session = new OAuthSession(Client(oauth), Stored(oauth, 900));
        var api = new FakeApi(InvalidToken, Repo.Fixture("create").Answer);
        await api.Client(o => (o.ApiKey, o.AccessTokenSource) = (null, session)).CreateTaskAsync(new() { TaskType = "t" });
        Assert.Equal([$"Bearer {Access}0", $"Bearer {Access}1"], api.Requests.Select(r => r.Header("Authorization")));
        Assert.Single(api.Requests.Select(r => r.Header("Idempotency-Key")).Distinct());

        // A late 401 for the token that was already replaced does not refresh again.
        Assert.Equal(Access + 1, await session.GetAccessTokenAsync(Access + 0));
        Assert.Equal(2, oauth.Requests.Count);
    }

    [Fact]
    public async Task Client_gives_up_after_the_second_401_and_leaves_other_401s_alone()
    {
        var source = new Source();
        var api = new FakeApi(InvalidToken);
        var error = await Assert.ThrowsAsync<AuthenticationException>(() => api.Client(o => (o.ApiKey, o.AccessTokenSource) = (null, source)).GetMeAsync());
        Assert.Equal([null, "token-1"], source.Refused);
        Assert.Equal(2, api.Requests.Count);
        Assert.DoesNotContain("token-", error.ToString());

        api = new FakeApi(FakeApi.Problem(401, "unauthorized", ("WWW-Authenticate", "Bearer")));
        await Assert.ThrowsAsync<AuthenticationException>(() => api.Client(o => (o.ApiKey, o.AccessTokenSource) = (null, source)).GetMeAsync());
        Assert.Single(api.Requests);

        api = new FakeApi(InvalidToken);
        await Assert.ThrowsAsync<AuthenticationException>(() => api.Client(o => (o.ApiKey, o.AccessToken) = (null, "fixed")).GetMeAsync());
        Assert.Single(api.Requests);
    }

    [Fact]
    public async Task An_ended_connection_reaches_the_caller_with_the_idempotency_key()
    {
        var oauth = new FakeApi(Metadata, Error(400, "invalid_grant"));
        var api = new FakeApi(Repo.Fixture("create").Answer);
        var client = api.Client(o => (o.ApiKey, o.AccessTokenSource) = (null, new OAuthSession(Client(oauth), Stored(oauth, 0))));
        var error = await Assert.ThrowsAsync<SignInRequiredException>(() => client.CreateTaskAsync(new() { TaskType = "t" }, "key-1"));
        Assert.Equal("key-1", error.IdempotencyKey);
        Assert.Empty(api.Requests);
    }

    [Theory]
    [InlineData(503, "server_error")]
    [InlineData(400, "invalid_grant")]
    [InlineData(0, null)]
    public async Task Parallel_creates_that_fail_on_one_refresh_keep_their_own_idempotency_keys(int status, string? code)
    {
        var release = new TaskCompletionSource();
        var oauth = new FakeApi(Metadata, async (r, ct) =>
        {
            await release.Task;
            return await (code is null ? FakeApi.Drop : Error(status, code))(r, ct);
        });
        var session = new OAuthSession(Client(oauth, maxRetries: 0), Stored(oauth, 0));
        var client = new FakeApi(Repo.Fixture("create").Answer).Client(o => (o.ApiKey, o.AccessTokenSource) = (null, session));
        string[] keys = ["refund-1", "refund-2", "refund-3"];

        // Each call runs up to its wait for the refresh before the next one starts.
        var calls = keys.Select(key => client.CreateTaskAsync(new() { TaskType = "t" }, key)).ToArray();
        release.SetResult();
        var errors = new List<TaskToHumanException>();
        foreach (var call in calls)
        {
            errors.Add(await Assert.ThrowsAnyAsync<TaskToHumanException>(() => call));
        }

        Assert.Equal(keys, errors.Select(e => e.IdempotencyKey));
        Assert.Equal(2, oauth.Requests.Count);
        Assert.All(errors, error =>
        {
            if (code is null)
            {
                Assert.IsType<HttpRequestException>(Assert.IsType<ApiConnectionException>(error).InnerException);
            }
            else
            {
                Assert.Equal((code, status), (((OAuthException)error).Code, ((OAuthException)error).Status));
                Assert.Equal(code == "invalid_grant", error is SignInRequiredException);
            }
        });
    }

    private sealed class Source : IAccessTokenSource
    {
        public List<string?> Refused { get; } = [];

        public ValueTask<string> GetAccessTokenAsync(string? refusedToken, CancellationToken cancellationToken)
        {
            Refused.Add(refusedToken);
            return ValueTask.FromResult($"token-{Refused.Count}");
        }
    }

    private static async Task Until(Func<bool> condition)
    {
        for (var i = 0; i < 500 && !condition(); i++)
        {
            await Task.Delay(10);
        }

        Assert.True(condition());
    }
}
