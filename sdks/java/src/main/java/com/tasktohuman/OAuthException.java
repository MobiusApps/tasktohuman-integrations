package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.regex.Pattern;

/** The sign-in, a token request or a refresh was refused. */
public class OAuthException extends TaskToHumanException {
    private static final long serialVersionUID = 1L;

    /** Only a plain code is repeated: any other text could hold something secret. */
    private static final Pattern CODE = Pattern.compile("[a-z_]{1,64}");

    private final String code;
    private final int status;
    private final Duration retryAfter;

    /**
     * Creates the exception. Public so that your tests can.
     *
     * @param message what happened
     * @param code the error code
     * @param status the HTTP status, or 0
     * @param retryAfter how long the server asks to wait, or null
     */
    public OAuthException(String message, String code, int status, Duration retryAfter) {
        super(message);
        this.code = code;
        this.status = status;
        this.retryAfter = retryAfter;
    }

    /**
     * The server's error code, such as {@code access_denied}, {@code invalid_grant}, {@code invalid_client} or
     * {@code temporarily_unavailable}. The SDK's own checks use {@code state_mismatch}, {@code issuer_mismatch},
     * {@code invalid_callback} and {@code invalid_response}.
     *
     * @return the code
     */
    public final String code() {
        return code;
    }

    /**
     * The HTTP status.
     *
     * @return the status; 0 when the error came with the callback, not with an HTTP answer
     */
    public final int status() {
        return status;
    }

    /**
     * How long the server asks to wait (the Retry-After header).
     *
     * @return the time, or null when it did not say
     */
    public final Duration retryAfter() {
        return retryAfter;
    }

    /** An error found in the callback. */
    static OAuthException callback(String message, String code) {
        return new OAuthException(message, code, 0, null);
    }

    static String safeCode(String code, String otherwise) {
        return code != null && CODE.matcher(code).matches() ? code : otherwise;
    }

    /** Builds the exception for a sign-in endpoint's answer that is not a 2xx. */
    static OAuthException from(TransportResponse response, Duration retryAfter) {
        JsonNode body = Json.readTree(response.body());
        String error = body == null ? null : body.path("error").textValue();
        if (error == null && body != null) {
            error = body.path("code").textValue(); // The API's own error document, such as oauth_disabled.
        }
        String code = safeCode(error, "http_" + response.status());
        return new OAuthException(
                "The sign-in server refused the request (" + response.status() + " " + code + ").",
                code,
                response.status(),
                retryAfter);
    }
}
