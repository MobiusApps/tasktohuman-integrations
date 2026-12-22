package com.tasktohuman;

/**
 * The connection is over (the refresh token was revoked, expired or used twice): the person must sign in again. Trying
 * again cannot help.
 */
public final class SignInRequiredException extends OAuthException {
    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception. Public so that your tests can.
     *
     * @param status the HTTP status, 400
     */
    public SignInRequiredException(int status) {
        super("The connection has ended: the person must sign in again (invalid_grant).", "invalid_grant", status, null);
    }
}
