namespace TaskToHuman;

/// <summary>The settings of an <see cref="OAuthClient"/>.</summary>
public sealed class OAuthClientOptions
{
    /// <summary>The client id from <see cref="OAuthClient.RegisterClientAsync"/>, or the https URL of your client ID metadata document.</summary>
    public required string ClientId { get; set; }
    /// <summary>Where the browser comes back to, exactly as registered: https, or http on a loopback host.</summary>
    public required string RedirectUri { get; set; }
    /// <summary>Default https://api.tasktohuman.com.</summary>
    public Uri Issuer { get; set; } = new("https://api.tasktohuman.com");
    /// <summary>What the tokens are for. Default: the issuer's <c>/v1</c>.</summary>
    public string? Resource { get; set; }
    /// <summary>The SDK's time limit for each attempt. Default 30 seconds; <see cref="System.Threading.Timeout.InfiniteTimeSpan"/> turns it off.</summary>
    /// <remarks>
    /// A refresh has at most 15 seconds for each attempt, unless you turn the limit off. Then an attempt can hang for more
    /// than the 60 seconds in which the server accepts a replaced refresh token: if its answer is lost, the next refresh
    /// ends the connection and the person must sign in again.
    /// </remarks>
    public TimeSpan Timeout { get; set; } = TimeSpan.FromSeconds(30);
    /// <summary>The SDK's retries after the first attempt. Default 2; 0 turns them off.</summary>
    public int MaxRetries { get; set; } = 2;
    /// <summary>The clock for token expiry, timeouts and waits. Default: the system's.</summary>
    public TimeProvider TimeProvider { get; set; } = TimeProvider.System;
}
