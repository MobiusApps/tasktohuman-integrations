package com.tasktohuman;

import com.fasterxml.jackson.core.JsonProcessingException;
import java.time.Instant;
import java.util.Objects;

/**
 * The tokens of one connection. They are secrets: store them encrypted and never log them. {@code toString} shows only
 * when the access token expires.
 *
 * @param accessToken what the API takes, for about 15 minutes
 * @param refreshToken gets the next tokens; it is replaced on every use
 * @param expiresAt when the access token stops working
 * @param scope what the tokens allow; may be null
 */
public record TokenSet(String accessToken, String refreshToken, Instant expiresAt, String scope) {
    /** Checks that the tokens and the time are there. */
    public TokenSet {
        Objects.requireNonNull(accessToken, "accessToken");
        Objects.requireNonNull(refreshToken, "refreshToken");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }

    /**
     * Writes the tokens as JSON, for your storage. The result is a secret.
     *
     * @return a JSON object with accessToken, refreshToken, expiresAt (ISO 8601) and scope
     */
    public String toJson() {
        try {
            return Json.STORED.writeValueAsString(this);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("The tokens cannot be written as JSON.");
        }
    }

    /**
     * Reads what {@link #toJson()} wrote.
     *
     * @param json the JSON
     * @return the tokens
     * @throws IllegalArgumentException when it is not a stored token set
     */
    public static TokenSet fromJson(String json) {
        try {
            return Objects.requireNonNull(Json.STORED.readValue(json, TokenSet.class));
        } catch (JsonProcessingException | RuntimeException e) {
            // Without the cause: Jackson's messages quote the text.
            throw new IllegalArgumentException("This is not a stored token set.");
        }
    }

    @Override
    public String toString() {
        return "TokenSet[expiresAt=" + expiresAt + "]";
    }
}
