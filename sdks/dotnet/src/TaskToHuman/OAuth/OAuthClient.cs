using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization.Metadata;

namespace TaskToHuman;

/// <summary>
/// Signs a person in with OAuth (authorization code with PKCE, a public client: no client secret) and gets the tokens to
/// call the API for them. Thread-safe.
/// </summary>
public sealed class OAuthClient : IDisposable
{
    private const string Scope = "tasks";
    private const int MaxStateLength = 1024; // the server's limit

    /// <summary>
    /// The server accepts a replaced refresh token for 60 seconds; used later, it ends the connection. After a lost answer
    /// the token may be a replaced one, so a last attempt must arrive well within that time.
    /// </summary>
    private static readonly RetryLimits RefreshLimits = new(AttemptTimeout: TimeSpan.FromSeconds(15), LastStart: TimeSpan.FromSeconds(45));

    private readonly HttpTransport _transport;
    private readonly HttpClient? _ownedHttp;
    private readonly string _clientId;
    private readonly string _redirectUri;
    private readonly string _issuer;
    private readonly string _resource;
    private OAuthEndpoints? _endpoints;

    /// <summary>Creates a client with an HttpClient of its own; dispose the client to close it.</summary>
    public OAuthClient(OAuthClientOptions options) : this(HttpTransport.CreateHttpClient(), options, ownsHttp: true) { }

    /// <summary>
    /// Creates a client that sends through your HttpClient. The SDK never changes it and never disposes it. Its primary
    /// handler must have <c>AllowAutoRedirect = false</c>: a followed 307 or 308 would send the code or the refresh token on
    /// to another address.
    /// </summary>
    public OAuthClient(HttpClient httpClient, OAuthClientOptions options) : this(httpClient, options, ownsHttp: false) { }

    private OAuthClient(HttpClient httpClient, OAuthClientOptions options, bool ownsHttp)
    {
        ArgumentNullException.ThrowIfNull(httpClient);
        ArgumentNullException.ThrowIfNull(options);
        ArgumentException.ThrowIfNullOrWhiteSpace(options.ClientId);
        ArgumentException.ThrowIfNullOrWhiteSpace(options.RedirectUri);
        _clientId = options.ClientId;
        _redirectUri = options.RedirectUri;
        _issuer = Check.BaseUrl(options.Issuer, nameof(options.Issuer));
        _resource = options.Resource ?? $"{_issuer}/v1";
        TimeProvider = options.TimeProvider;
        _ownedHttp = ownsHttp ? httpClient : null;
        _transport = new HttpTransport(httpClient, options.Timeout, options.MaxRetries, options.TimeProvider);
    }

    internal TimeProvider TimeProvider { get; }

    /// <summary>
    /// Registers your app once (dynamic client registration) and returns its client id to keep. A registration that is not
    /// used for 30 days is deleted unless one of its connections is still alive.
    /// </summary>
    /// <param name="name">The name people see on the consent page.</param>
    /// <param name="redirectUris">Where the browser may come back to: https, or http on a loopback host.</param>
    /// <param name="issuer">Default https://api.tasktohuman.com.</param>
    /// <param name="httpClient">Your HttpClient, with <c>AllowAutoRedirect = false</c>; default: one for this call.</param>
    /// <param name="cancellationToken">Cancels the call.</param>
    public static async Task<OAuthRegistration> RegisterClientAsync(
        string name, IEnumerable<string> redirectUris, Uri? issuer = null, HttpClient? httpClient = null, CancellationToken cancellationToken = default)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(name);
        string[] uris = [.. redirectUris];
        ArgumentOutOfRangeException.ThrowIfZero(uris.Length, nameof(redirectUris));
        var defaults = new OAuthClientOptions { ClientId = name, RedirectUri = uris[0] };
        var issuerUrl = Check.BaseUrl(issuer ?? defaults.Issuer, nameof(issuer));

        using var ownedHttp = httpClient is null ? HttpTransport.CreateHttpClient() : null;
        var transport = new HttpTransport(httpClient ?? ownedHttp!, defaults.Timeout, defaults.MaxRetries, defaults.TimeProvider);
        var endpoints = await GetEndpointsAsync(transport, issuerUrl, cancellationToken).ConfigureAwait(false);
        var body = JsonSerializer.SerializeToUtf8Bytes(new OAuthRegistrationBody(name, uris), ApiJson.Default.OAuthRegistrationBody);
        var registration = await SendAsync(
            transport, HttpMethod.Post, endpoints.Registration ?? throw InvalidResponse(),
            () => new ByteArrayContent(body) { Headers = { ContentType = new MediaTypeHeaderValue("application/json") } },
            RetryMode.RateLimitOnly, ApiJson.Default.OAuthRegistration, cancellationToken).ConfigureAwait(false);
        return string.IsNullOrEmpty(registration.ClientId) ? throw InvalidResponse() : registration;
    }

    /// <summary>Starts a sign-in: makes the PKCE pair and the URL to send the person's browser to.</summary>
    /// <param name="state">Your own unguessable value to bring back, 1 to 1024 printable ASCII characters; default: a random one.</param>
    /// <param name="cancellationToken">Cancels the call (the first one reads the server's metadata).</param>
    public async Task<AuthorizationRequest> CreateAuthorizationAsync(string? state = null, CancellationToken cancellationToken = default)
    {
        if (state is not null && (state.Length is 0 or > MaxStateLength || !state.All(c => c is >= ' ' and <= '~')))
        {
            throw new ArgumentException("A state is 1 to 1024 printable ASCII characters.", nameof(state));
        }

        state ??= RandomText();
        var codeVerifier = RandomText();
        var endpoints = await GetEndpointsAsync(cancellationToken).ConfigureAwait(false);
        var endpoint = endpoints.Authorization.AbsoluteUri;
        var query = string.Join('&', new (string Name, string Value)[]
        {
            ("response_type", "code"),
            ("client_id", _clientId),
            ("redirect_uri", _redirectUri),
            ("state", state),
            ("scope", Scope),
            ("resource", _resource),
            ("code_challenge", Base64Url(SHA256.HashData(Encoding.ASCII.GetBytes(codeVerifier)))),
            ("code_challenge_method", "S256"),
        }.Select(p => $"{p.Name}={Uri.EscapeDataString(p.Value)}"));
        return new AuthorizationRequest
        {
            Url = new Uri(endpoint + (endpoint.Contains('?') ? '&' : '?') + query),
            State = state,
            CodeVerifier = codeVerifier,
        };
    }

    /// <summary>Checks the redirect that came back and returns its code.</summary>
    /// <param name="urlOrQuery">The whole URL the browser came back to, or its query string.</param>
    /// <param name="expectedState">The state you kept for this person's session.</param>
    /// <exception cref="OAuthException"><c>access_denied</c> when the person cancelled; <c>state_mismatch</c>, <c>issuer_mismatch</c> or <c>invalid_callback</c> when the redirect is not the answer to this sign-in.</exception>
    public string ParseCallback(string urlOrQuery, string expectedState)
    {
        ArgumentNullException.ThrowIfNull(urlOrQuery);
        ArgumentException.ThrowIfNullOrEmpty(expectedState);
        var values = ParseQuery(urlOrQuery);
        if (values.GetValueOrDefault("state") != expectedState)
        {
            throw new OAuthException("state_mismatch", "The callback's state is not the one of this sign-in.");
        }

        if (values.GetValueOrDefault("iss") != _issuer)
        {
            throw new OAuthException("issuer_mismatch", "The callback does not come from the expected issuer.");
        }

        if (values.TryGetValue("error", out var error))
        {
            error = SafeCode(error) ?? "invalid_callback";
            throw new OAuthException(error, error == "access_denied" ? "The person did not allow the connection (access_denied)." : $"The sign-in was refused ({error}).");
        }

        return values.GetValueOrDefault("code") is { Length: > 0 } code
            ? code
            : throw new OAuthException("invalid_callback", "The callback has no code.");
    }

    /// <summary>Exchanges the callback's code for tokens. A code lasts 2 minutes and works once, so a lost answer is not retried: start the sign-in again.</summary>
    /// <param name="code">The code from <see cref="ParseCallback"/>.</param>
    /// <param name="codeVerifier">The verifier you kept from <see cref="CreateAuthorizationAsync"/>.</param>
    /// <param name="cancellationToken">Cancels the call.</param>
    public Task<TokenSet> ExchangeCodeAsync(string code, string codeVerifier, CancellationToken cancellationToken = default)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(code);
        ArgumentException.ThrowIfNullOrWhiteSpace(codeVerifier);
        return RequestTokensAsync(
            new()
            {
                ["grant_type"] = "authorization_code",
                ["code"] = code,
                ["code_verifier"] = codeVerifier,
                ["client_id"] = _clientId,
                ["redirect_uri"] = _redirectUri,
                ["resource"] = _resource,
            },
            RetryMode.RateLimitOnly, null, null, cancellationToken);
    }

    /// <summary>
    /// Renews the tokens. The refresh token is replaced on every use: store the new set at once. <see cref="OAuthSession"/>
    /// does this for you. Each attempt takes at most 15 seconds and none starts more than 45 seconds after the first: a
    /// replaced refresh token that arrives after 60 seconds ends the connection.
    /// </summary>
    /// <exception cref="SignInRequiredException">The connection is over.</exception>
    public async Task<TokenSet> RefreshAsync(string refreshToken, CancellationToken cancellationToken = default)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(refreshToken);
        try
        {
            return await RequestTokensAsync(
                new() { ["grant_type"] = "refresh_token", ["refresh_token"] = refreshToken, ["client_id"] = _clientId },
                RetryMode.Safe, RefreshLimits, refreshToken, cancellationToken).ConfigureAwait(false);
        }
        catch (OAuthException error) when (error.Code == "invalid_grant")
        {
            throw new SignInRequiredException(error.Status);
        }
    }

    /// <summary>Ends the connection of an access or refresh token. An unknown token is no error.</summary>
    public async Task RevokeAsync(string token, CancellationToken cancellationToken = default)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(token);
        var endpoints = await GetEndpointsAsync(cancellationToken).ConfigureAwait(false);
        await SendAsync(
            _transport, HttpMethod.Post, endpoints.Revocation ?? throw InvalidResponse(),
            () => new FormUrlEncodedContent(new Dictionary<string, string> { ["token"] = token, ["client_id"] = _clientId }),
            RetryMode.Safe, cancellationToken).ConfigureAwait(false);
    }

    /// <summary>Closes the HttpClient the SDK made. An HttpClient you gave is left alone.</summary>
    public void Dispose() => _ownedHttp?.Dispose();

    private async Task<TokenSet> RequestTokensAsync(Dictionary<string, string> form, RetryMode retry, RetryLimits? limits, string? currentRefreshToken, CancellationToken cancellationToken)
    {
        var endpoints = await GetEndpointsAsync(cancellationToken).ConfigureAwait(false);
        var answer = await SendAsync(
            _transport, HttpMethod.Post, endpoints.Token, () => new FormUrlEncodedContent(form),
            retry, ApiJson.Default.OAuthTokenAnswer, cancellationToken, limits).ConfigureAwait(false);

        // A server that does not replace the refresh token may leave it out.
        var refreshToken = string.IsNullOrEmpty(answer.RefreshToken) ? currentRefreshToken : answer.RefreshToken;
        if (string.IsNullOrEmpty(answer.AccessToken) || refreshToken is null || answer.ExpiresIn is not (> 0 and < int.MaxValue))
        {
            throw InvalidResponse();
        }

        return new TokenSet
        {
            AccessToken = answer.AccessToken,
            RefreshToken = refreshToken,
            ExpiresAt = TimeProvider.GetUtcNow().AddSeconds(answer.ExpiresIn.Value),
            Scope = answer.Scope,
        };
    }

    /// <summary>The server's endpoints, read once. Two first calls at the same time may both read them, which does no harm.</summary>
    private async Task<OAuthEndpoints> GetEndpointsAsync(CancellationToken cancellationToken) =>
        _endpoints ??= await GetEndpointsAsync(_transport, _issuer, cancellationToken).ConfigureAwait(false);

    private static async Task<OAuthEndpoints> GetEndpointsAsync(HttpTransport transport, string issuer, CancellationToken cancellationToken)
    {
        var metadata = await SendAsync(
            transport, HttpMethod.Get, new Uri($"{issuer}/.well-known/oauth-authorization-server"), null,
            RetryMode.Safe, ApiJson.Default.OAuthMetadata, cancellationToken).ConfigureAwait(false);
        if (metadata.Issuer != issuer)
        {
            throw new OAuthException("issuer_mismatch", "The authorization server's metadata is for another issuer.");
        }

        // The endpoints that get codes and tokens must be the issuer's own. The page the browser goes to is on another host.
        var origin = new Uri(issuer).GetLeftPart(UriPartial.Authority);
        return new OAuthEndpoints(
            Endpoint(metadata.AuthorizationEndpoint, null),
            Endpoint(metadata.TokenEndpoint, origin),
            metadata.RegistrationEndpoint is null ? null : Endpoint(metadata.RegistrationEndpoint, origin),
            metadata.RevocationEndpoint is null ? null : Endpoint(metadata.RevocationEndpoint, origin));
    }

    private static async Task<T> SendAsync<T>(
        HttpTransport transport, HttpMethod method, Uri url, Func<HttpContent>? content, RetryMode retry, JsonTypeInfo<T> typeInfo, CancellationToken cancellationToken, RetryLimits? limits = null)
        where T : class
    {
        var answer = await SendAsync(transport, method, url, content, retry, cancellationToken, limits).ConfigureAwait(false);
        return JsonHelp.TryParse(answer.Body, typeInfo) ?? throw InvalidResponse(answer.Status);
    }

    private static async Task<Answer> SendAsync(
        HttpTransport transport, HttpMethod method, Uri url, Func<HttpContent>? content, RetryMode retry, CancellationToken cancellationToken, RetryLimits? limits = null)
    {
        var answer = await transport.SendAsync(
            () => new HttpRequestMessage(method, url) { Content = content?.Invoke(), Headers = { Accept = { new("application/json") } } },
            retry, cancellationToken, limits).ConfigureAwait(false);
        if (answer.IsSuccess)
        {
            return answer;
        }

        var body = JsonHelp.TryParse(answer.Body, ApiJson.Default.OAuthErrorAnswer);
        var error = SafeCode(body?.Error) ?? SafeCode(body?.Code) ?? answer.Status switch
        {
            >= 500 => "server_error",
            429 => "temporarily_unavailable",
            _ => $"http_{answer.Status}",
        };
        throw new OAuthException(error, $"The authorization server refused the request ({answer.Status} {error}).", answer.Status, answer.RetryAfter);
    }

    /// <summary>An endpoint of the metadata: https (http only for localhost) and, when given, of this origin.</summary>
    private static Uri Endpoint(string? url, string? origin) =>
        Uri.TryCreate(url, UriKind.Absolute, out var endpoint) && Check.IsSecure(endpoint) && (origin is null || endpoint.GetLeftPart(UriPartial.Authority) == origin)
            ? endpoint
            : throw InvalidResponse();

    private static OAuthException InvalidResponse(int? status = null) =>
        new("invalid_response", "The authorization server's answer is not what OAuth requires.", status);

    /// <summary>An error code that can go into an exception's text: OAuth's codes are lower-case words. Null for anything else.</summary>
    private static string? SafeCode(string? code) =>
        code is { Length: >= 1 and <= 64 } && code.All(c => char.IsAsciiLetterLower(c) || c == '_') ? code : null;

    private static Dictionary<string, string> ParseQuery(string urlOrQuery)
    {
        var query = urlOrQuery.Split('#')[0];
        query = query[(query.IndexOf('?') + 1)..];
        var values = new Dictionary<string, string>();
        foreach (var pair in query.Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            var parts = pair.Split('=', 2);
            if (!values.TryAdd(Decode(parts[0]), parts.Length == 2 ? Decode(parts[1]) : ""))
            {
                throw new OAuthException("invalid_callback", "The callback has the same parameter twice.");
            }
        }

        return values;

        static string Decode(string text) => Uri.UnescapeDataString(text.Replace('+', ' '));
    }

    /// <summary>43 characters from 32 random bytes: a state or a PKCE verifier.</summary>
    private static string RandomText() => Base64Url(RandomNumberGenerator.GetBytes(32));

    private static string Base64Url(byte[] bytes) => Convert.ToBase64String(bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_');
}
