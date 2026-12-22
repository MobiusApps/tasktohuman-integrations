namespace TaskToHuman;

/// <summary>
/// The settings of a <see cref="TaskToHumanClient"/>. Give exactly one of <see cref="ApiKey"/>, <see cref="AccessToken"/>
/// and <see cref="AccessTokenSource"/>. The client reads them once, when it is created.
/// </summary>
public sealed class TaskToHumanOptions
{
    /// <summary>A workspace API key: <c>tth_live_…</c> or <c>tth_test_…</c>. Keep it on the server; never ship it in an app.</summary>
    public string? ApiKey { get; set; }
    /// <summary>A fixed OAuth access token, when you renew it yourself.</summary>
    public string? AccessToken { get; set; }
    /// <summary>Gives the access token for every request: an <see cref="OAuthSession"/>, or your own.</summary>
    public IAccessTokenSource? AccessTokenSource { get; set; }
    /// <summary>Default https://api.tasktohuman.com. Plain http is accepted only for localhost.</summary>
    public Uri BaseUrl { get; set; } = new("https://api.tasktohuman.com");
    /// <summary>The SDK's time limit for each attempt, not for the whole call. Default 30 seconds; <see cref="System.Threading.Timeout.InfiniteTimeSpan"/> turns it off.</summary>
    public TimeSpan Timeout { get; set; } = TimeSpan.FromSeconds(30);
    /// <summary>The SDK's retries after the first attempt. Default 2; 0 turns them off.</summary>
    public int MaxRetries { get; set; } = 2;
    /// <summary>The clock for timeouts and waits. Default: the system's.</summary>
    public TimeProvider TimeProvider { get; set; } = TimeProvider.System;
}

/// <summary>Gives the current OAuth access token. <see cref="OAuthSession"/> is one; write your own to keep tokens elsewhere.</summary>
public interface IAccessTokenSource
{
    /// <summary>Returns the access token to use now. Called before every API call, from any thread.</summary>
    /// <param name="refusedToken">
    /// Null, or after a 401 <c>invalid_token</c> the token that the API just refused: return another one, renewing it
    /// unless that already happened meanwhile.
    /// </param>
    /// <param name="cancellationToken">Cancels the call.</param>
    ValueTask<string> GetAccessTokenAsync(string? refusedToken, CancellationToken cancellationToken);
}
