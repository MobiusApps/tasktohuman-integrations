package com.tasktohuman;

/**
 * Gives the client its access token. The client asks before every request, from any thread. {@link OAuthSession} is
 * one that renews by itself; a lambda that returns your current token is enough too.
 */
@FunctionalInterface
public interface AccessTokenSource {
    /**
     * The current access token.
     *
     * @return the token
     */
    String accessToken();

    /**
     * Called once when the API refused a token as expired or revoked (401 {@code invalid_token}); the request is then
     * sent once more with the token returned here. By default it asks {@link #accessToken()} again.
     *
     * @param refusedToken the token the API refused
     * @return a token to try instead
     */
    default String refreshAccessToken(String refusedToken) {
        return accessToken();
    }
}
