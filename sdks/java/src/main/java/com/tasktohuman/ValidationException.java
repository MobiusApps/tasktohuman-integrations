package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;

/** 400, or 413 {@code attachment_too_large}: fix the request and send it again. See {@link #errors()}. */
public final class ValidationException extends ApiException {
    private static final long serialVersionUID = 1L;

    ValidationException(Problem problem, JsonNode document, Duration retryAfter) {
        super(problem, document, retryAfter);
    }
}
