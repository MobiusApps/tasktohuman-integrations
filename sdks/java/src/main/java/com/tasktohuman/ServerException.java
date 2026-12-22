package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;

/** 5xx: something failed on the API's side. */
public final class ServerException extends ApiException {
    private static final long serialVersionUID = 1L;

    ServerException(Problem problem, JsonNode document, Duration retryAfter) {
        super(problem, document, retryAfter);
    }
}
