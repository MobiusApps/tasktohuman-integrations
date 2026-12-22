package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;

/**
 * 402: a monthly allowance or a cap is reached, or (as {@link NotEnoughCreditsException}) the organization is out of
 * credits.
 */
public class LimitReachedException extends ApiException {
    private static final long serialVersionUID = 1L;

    LimitReachedException(Problem problem, JsonNode document, Duration retryAfter) {
        super(problem, document, retryAfter);
    }

    LimitReachedException(String message, Problem problem, JsonNode document, Duration retryAfter) {
        super(message, problem, document, retryAfter);
    }
}
