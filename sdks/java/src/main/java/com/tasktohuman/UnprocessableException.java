package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;

/** 422: {@code no_owner_available}. */
public final class UnprocessableException extends ApiException {
    private static final long serialVersionUID = 1L;

    UnprocessableException(Problem problem, JsonNode document, Duration retryAfter) {
        super(problem, document, retryAfter);
    }
}
