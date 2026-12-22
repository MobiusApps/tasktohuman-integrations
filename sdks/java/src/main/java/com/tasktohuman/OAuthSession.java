package com.tasktohuman;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * One person's connection: gives the client its access token and renews it by itself. Use one session per connection and
 * share it between threads; it never sends two refreshes at once.
 *
 * <p><b>Store the tokens after every refresh.</b> The server replaces the refresh token each time, so the session hands
 * the new set to {@code onTokens} before it gives out the new access token. Losing it means the person must sign in
 * again. Two processes that use the same connection must share the stored tokens: the server accepts a replaced refresh
 * token for only 60 more seconds, and ends the connection when it is used later.
 */
public final class OAuthSession implements AccessTokenSource {
    /** A token with no more than this left is renewed before use. */
    private static final Duration MARGIN = Duration.ofSeconds(60);

    private final OAuthClient client;
    private final Consumer<TokenSet> onTokens;

    private final ReentrantLock lock = new ReentrantLock();
    // Guarded by the lock.
    private TokenSet tokens;
    private boolean unsaved; // onTokens has not accepted the current tokens yet.
    private int endedStatus; // The status of the invalid_grant that ended the connection; 0 while it lives.
    private CompletableFuture<TokenSet> refreshing;

    /**
     * A session whose new tokens are not stored: it lasts as long as this object.
     *
     * @param client the OAuth client the tokens came from
     * @param tokens the tokens
     */
    public OAuthSession(OAuthClient client, TokenSet tokens) {
        this(client, tokens, newTokens -> {});
    }

    /**
     * A session.
     *
     * @param client the OAuth client the tokens came from
     * @param tokens the newest stored tokens
     * @param onTokens stores the new tokens after each refresh. It runs on a thread of the SDK, not on the caller's, so
     *     the caller's transaction and thread-locals are not there. When it throws, the exception reaches the caller and
     *     the next call tries to store the same tokens again. It must not call this session's {@link #accessToken()}
     */
    public OAuthSession(OAuthClient client, TokenSet tokens, Consumer<TokenSet> onTokens) {
        this.client = Objects.requireNonNull(client, "client");
        this.tokens = Objects.requireNonNull(tokens, "tokens");
        this.onTokens = Objects.requireNonNull(onTokens, "onTokens");
    }

    /**
     * The access token, renewed first when it has a minute or less left. Interrupting the thread ends the wait, not the
     * refresh: the new tokens are still stored.
     *
     * @return a token that works
     * @throws SignInRequiredException when the connection is over; every later call throws it too
     */
    @Override
    public String accessToken() {
        return current(null);
    }

    @Override
    public String refreshAccessToken(String refusedToken) {
        return current(refusedToken);
    }

    /**
     * The newest tokens, without renewing them. They are secrets.
     *
     * @return the tokens
     */
    public TokenSet tokens() {
        lock.lock();
        try {
            return tokens;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Refreshes on a thread of its own, once for every caller that asks meanwhile. An interrupted caller stops waiting
     * but not the refresh: the server may already have replaced the refresh token, and its answer must be stored. The
     * lock is never held during a request.
     */
    private String current(String refusedToken) {
        CompletableFuture<TokenSet> result;
        lock.lock();
        try {
            if (endedStatus != 0) {
                throw new SignInRequiredException(endedStatus);
            }
            if (refreshing == null) {
                if (!unsaved && !mustRefresh(tokens, refusedToken)) {
                    return tokens.accessToken();
                }
                CompletableFuture<TokenSet> started = new CompletableFuture<>();
                Thread thread = new Thread(() -> refresh(started, refusedToken), "tasktohuman-refresh");
                thread.setDaemon(true);
                thread.start();
                refreshing = started;
            }
            result = refreshing;
        } finally {
            lock.unlock();
        }
        try {
            return result.get().accessToken();
        } catch (InterruptedException e) {
            throw HttpSender.interrupted(e);
        } catch (ExecutionException e) {
            throw forThisCaller(e.getCause());
        }
    }

    private void refresh(CompletableFuture<TokenSet> result, String refusedToken) {
        try {
            if (isUnsaved()) {
                store(tokens());
            }
            TokenSet newest = tokens();
            if (mustRefresh(newest, refusedToken)) {
                newest = client.refresh(newest.refreshToken());
                replace(newest);
                store(newest);
            }
            finish(0);
            result.complete(newest);
        } catch (Throwable e) {
            finish(e instanceof SignInRequiredException ended ? ended.status() : 0);
            result.completeExceptionally(e);
        }
    }

    private boolean mustRefresh(TokenSet set, String refusedToken) {
        return set.accessToken().equals(refusedToken)
                || !client.options().clock.instant().plus(MARGIN).isBefore(set.expiresAt());
    }

    private boolean isUnsaved() {
        lock.lock();
        try {
            return unsaved;
        } finally {
            lock.unlock();
        }
    }

    private void replace(TokenSet newest) {
        lock.lock();
        try {
            tokens = newest;
            unsaved = true;
        } finally {
            lock.unlock();
        }
    }

    private void store(TokenSet newest) {
        onTokens.accept(newest);
        lock.lock();
        try {
            unsaved = false;
        } finally {
            lock.unlock();
        }
    }

    private void finish(int ended) {
        lock.lock();
        try {
            endedStatus = ended;
            refreshing = null;
        } finally {
            lock.unlock();
        }
    }

    /** Each caller gets its own SDK exception: createTask writes its idempotency key on it. */
    private static RuntimeException forThisCaller(Throwable failure) {
        if (failure instanceof SignInRequiredException ended) {
            return new SignInRequiredException(ended.status());
        }
        if (failure instanceof OAuthException refused) {
            return new OAuthException(refused.getMessage(), refused.code(), refused.status(), refused.retryAfter());
        }
        if (failure instanceof ApiConnectionException lost) {
            return new ApiConnectionException(lost.getMessage(), lost);
        }
        if (failure instanceof TaskToHumanException other) {
            return new TaskToHumanException(other.getMessage(), other);
        }
        if (failure instanceof RuntimeException own) {
            return own; // From onTokens or the transport, as it is.
        }
        throw (Error) failure;
    }
}
