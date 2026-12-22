namespace TaskToHuman;

/// <summary>
/// The tokens of one connection, renewed by themselves: give it to a client as
/// <see cref="TaskToHumanOptions.AccessTokenSource"/>. Thread-safe. Keep one session per connection.
/// </summary>
/// <remarks>
/// Every refresh replaces the refresh token, so the new tokens must be stored every time: losing them means signing in
/// again. Two processes that use the same connection must share the stored tokens; the 60 seconds in which the server
/// still accepts a replaced refresh token cover a race, not independent copies.
/// </remarks>
public sealed class OAuthSession : IAccessTokenSource
{
    private static readonly TimeSpan RefreshBefore = TimeSpan.FromSeconds(60);

    private readonly OAuthClient _client;
    private readonly Func<TokenSet, Task>? _onTokens;
    private readonly object _lock = new();

    // All guarded by _lock.
    private TokenSet _tokens;
    private Task<string>? _refresh;
    private bool _unsaved;
    private SignInRequiredException? _ended;

    /// <summary>Creates a session from the tokens of a sign-in, or from your store.</summary>
    /// <param name="client">The client that got the tokens.</param>
    /// <param name="tokens">The current tokens.</param>
    /// <param name="onTokens">
    /// Stores the new tokens. Called after every refresh, before the new access token is used; when it throws, the call that
    /// needed the token fails and the next one calls it again. It must not use this session.
    /// </param>
    public OAuthSession(OAuthClient client, TokenSet tokens, Func<TokenSet, Task>? onTokens = null)
    {
        ArgumentNullException.ThrowIfNull(client);
        ArgumentNullException.ThrowIfNull(tokens);
        (_client, _tokens, _onTokens) = (client, tokens, onTokens);
    }

    /// <summary>The access token, renewed first when it has 60 seconds or less left, or when it is <paramref name="refusedToken"/>.</summary>
    /// <exception cref="SignInRequiredException">The connection is over; every later call throws it too, without a request.</exception>
    public async ValueTask<string> GetAccessTokenAsync(string? refusedToken = null, CancellationToken cancellationToken = default)
    {
        cancellationToken.ThrowIfCancellationRequested();
        Task<string> refresh;
        lock (_lock)
        {
            if (_ended is not null)
            {
                throw new SignInRequiredException(_ended.Status);
            }

            if (_refresh is null && !_unsaved && IsUsable(_tokens, refusedToken))
            {
                return _tokens.AccessToken;
            }

            // One refresh at a time, shared by every caller. It is not cancelled with a caller: the server may already have
            // replaced the refresh token, and the answer has the only copy of the new one.
            refresh = _refresh ??= Task.Run(() => RefreshAsync(refusedToken), CancellationToken.None);
        }

        try
        {
            return await refresh.WaitAsync(cancellationToken).ConfigureAwait(false);
        }
        catch (TaskToHumanException shared)
        {
            // Every waiter gets the same failure but its own exception: a client writes its call's idempotency key on it.
            throw Copy(shared);
        }
    }

    private static TaskToHumanException Copy(TaskToHumanException error) => error switch
    {
        SignInRequiredException e => new SignInRequiredException(e.Status),
        OAuthException e => new OAuthException(e.Code, e.Message, e.Status, e.RetryAfter),
        ApiConnectionException e => new ApiConnectionException(e.Message, e.InnerException),
        _ => new TaskToHumanException(error.Message, error), // thrown by onTokens
    };

    private bool IsUsable(TokenSet tokens, string? refusedToken) =>
        tokens.AccessToken != refusedToken && tokens.ExpiresAt - _client.TimeProvider.GetUtcNow() > RefreshBefore;

    private async Task<string> RefreshAsync(string? refusedToken)
    {
        try
        {
            TokenSet tokens;
            lock (_lock)
            {
                tokens = _tokens;
            }

            // Still usable here means that the last refresh worked and storing it did not: only store it again.
            if (!IsUsable(tokens, refusedToken))
            {
                tokens = await _client.RefreshAsync(tokens.RefreshToken).ConfigureAwait(false);
                lock (_lock)
                {
                    (_tokens, _unsaved) = (tokens, true);
                }
            }

            if (_onTokens is not null)
            {
                await _onTokens(tokens).ConfigureAwait(false);
            }

            lock (_lock)
            {
                _unsaved = false;
            }

            return tokens.AccessToken;
        }
        catch (SignInRequiredException error)
        {
            lock (_lock)
            {
                _ended = error;
            }

            throw;
        }
        finally
        {
            lock (_lock)
            {
                _refresh = null;
            }
        }
    }
}
