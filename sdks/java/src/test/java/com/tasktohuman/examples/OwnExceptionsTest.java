package com.tasktohuman.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.tasktohuman.ApiConnectionException;
import com.tasktohuman.ApiException;
import com.tasktohuman.NotFoundException;
import com.tasktohuman.OAuthException;
import com.tasktohuman.RateLimitException;
import com.tasktohuman.SignInRequiredException;
import com.tasktohuman.SignatureVerificationException;
import com.tasktohuman.TaskToHumanException;
import com.tasktohuman.WaitTimeoutException;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** Tests of an app that replaces {@code TaskToHuman} can make every exception it throws (this is another package). */
class OwnExceptionsTest {
    @Test
    void everyExceptionCanBeMade() {
        ApiException limited = ApiException.of(429, "rate_limited", "Slow down.", Duration.ofSeconds(5));
        assertInstanceOf(RateLimitException.class, limited);
        assertEquals(Duration.ofSeconds(5), limited.retryAfter());
        assertEquals("Slow down. (429 rate_limited)", limited.getMessage());
        limited.setIdempotencyKey("refund-1");
        assertEquals("refund-1", limited.idempotencyKey());
        assertInstanceOf(NotFoundException.class, ApiException.of(limited404().problem(), null));

        assertEquals("x", new TaskToHumanException("x").getMessage());
        assertEquals("x", new ApiConnectionException("x", null).getMessage());
        assertEquals("access_denied", new OAuthException("x", "access_denied", 0, null).code());
        assertEquals("invalid_grant", new SignInRequiredException(400).code());
        var reason = SignatureVerificationException.Reason.MISSING_HEADER;
        assertEquals(reason, new SignatureVerificationException(reason).reason());
        var task = new com.tasktohuman.Task(
                "a", "open", "t", "x", false, null, null, null, null, 0, null, null, null, null, null, null, null);
        assertEquals(task, new WaitTimeoutException(task, Duration.ofSeconds(1)).task());
    }

    private static ApiException limited404() {
        return ApiException.of(404, "not_found", "Not found.", null);
    }
}
