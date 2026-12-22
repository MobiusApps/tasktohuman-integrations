package com.tasktohuman;

/**
 * A sign-in that has been started. Keep {@code state} and {@code codeVerifier} on the server, tied to this person's
 * browser session, until the callback comes. {@code toString} shows none of it.
 *
 * @param url where to send the person's browser
 * @param state give it to {@link OAuthClient#parseCallback}
 * @param codeVerifier give it to {@link OAuthClient#exchangeCode}; a secret
 */
public record Authorization(String url, String state, String codeVerifier) {
    @Override
    public String toString() {
        return "Authorization[]";
    }
}
