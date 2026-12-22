package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;

/** 429: too many requests; {@link #retryAfter()} says how long to wait. */
public final class RateLimitException extends ApiException {
    private static final long serialVersionUID = 1L;

    RateLimitException(Problem problem, JsonNode document, Duration retryAfter) {
        super(problem, document, retryAfter);
    }
}
