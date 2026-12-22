package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;

/**
 * 410 {@code attachment_removed}: the file was removed to fit the organization's storage allowance. The task and its
 * decision are kept. Not retried: the file cannot come back.
 */
public final class AttachmentRemovedException extends ApiException {
    private static final long serialVersionUID = 1L;

    AttachmentRemovedException(Problem problem, JsonNode document, Duration retryAfter) {
        super(
                summary(problem) + " Not retried: the file cannot be downloaded any more.",
                problem,
                document,
                retryAfter);
    }
}
