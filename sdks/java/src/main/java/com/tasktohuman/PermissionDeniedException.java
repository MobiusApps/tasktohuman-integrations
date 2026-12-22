package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;

/**
 * 403: the plan or the organization's status does not allow this. Never retried. Among the codes:
 * {@code feature_not_in_plan} (with {@code problem().feature()}), {@code attachment_storage_full},
 * {@code api_key_paused} and {@code address_blocked}.
 */
public final class PermissionDeniedException extends ApiException {
    private static final long serialVersionUID = 1L;

    PermissionDeniedException(Problem problem, JsonNode document, Duration retryAfter) {
        super(problem, document, retryAfter);
    }
}
