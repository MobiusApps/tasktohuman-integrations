using System.Text.Json.Serialization;

namespace TaskToHuman;

/// <summary>
/// The tokens of a connection. A secret: store it encrypted and never log it. Serialise it with any JSON serializer;
/// the names are fixed, whatever your naming policy.
/// </summary>
public sealed class TokenSet
{
    /// <summary>The access token (<c>tth_oat_…</c>), valid for about 15 minutes.</summary>
    [JsonPropertyName("accessToken")]
    public required string AccessToken { get; set; }
    /// <summary>The refresh token. It changes on every refresh: store the new one every time.</summary>
    [JsonPropertyName("refreshToken")]
    public required string RefreshToken { get; set; }
    /// <summary>When the access token expires.</summary>
    [JsonPropertyName("expiresAt")]
    public required DateTimeOffset ExpiresAt { get; set; }
    /// <summary>The scope that was granted.</summary>
    [JsonPropertyName("scope")]
    public string? Scope { get; set; }
}

/// <summary>A sign-in to start: send the browser to <see cref="Url"/> and keep the other two, with the person's session, for the callback.</summary>
public sealed class AuthorizationRequest
{
    /// <summary>Where to send the person's browser.</summary>
    public required Uri Url { get; set; }
    /// <summary>The value the callback must bring back.</summary>
    public required string State { get; set; }
    /// <summary>The PKCE verifier for <see cref="OAuthClient.ExchangeCodeAsync"/>. A secret: keep it on the server, never in the URL.</summary>
    public required string CodeVerifier { get; set; }
}

/// <summary>A registered OAuth client.</summary>
public sealed class OAuthRegistration
{
    /// <summary>The client id (<c>tth_oac_…</c>), not a secret: keep it and use it for every sign-in.</summary>
    public string ClientId { get; set; } = "";
    /// <summary>The name people see on the consent page.</summary>
    public string ClientName { get; set; } = "";
    /// <summary>The redirect URIs it may use.</summary>
    public IReadOnlyList<string> RedirectUris { get; set; } = [];
}

internal sealed record OAuthRegistrationBody(string ClientName, IReadOnlyList<string> RedirectUris);

internal sealed record OAuthMetadata(string? Issuer, string? AuthorizationEndpoint, string? TokenEndpoint, string? RegistrationEndpoint, string? RevocationEndpoint);

/// <summary>The checked endpoints of the metadata.</summary>
internal sealed record OAuthEndpoints(Uri Authorization, Uri Token, Uri? Registration, Uri? Revocation);

internal sealed record OAuthTokenAnswer(string? AccessToken, string? RefreshToken, double? ExpiresIn, string? Scope);

/// <summary>OAuth's own errors have <c>error</c>; the API's coded errors, such as <c>oauth_disabled</c>, have <c>code</c>.</summary>
internal sealed record OAuthErrorAnswer(string? Error, string? Code);
