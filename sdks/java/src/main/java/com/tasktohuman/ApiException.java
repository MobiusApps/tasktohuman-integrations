package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** The API answered with an error. Branch on {@link #code()}, see https://docs.tasktohuman.com/errors. */
public class ApiException extends TaskToHumanException {
    private static final long serialVersionUID = 1L;

    private final transient Problem problem;
    private final transient JsonNode document;
    private final Duration retryAfter;

    ApiException(Problem problem, JsonNode document, Duration retryAfter) {
        this(summary(problem), problem, document, retryAfter);
    }

    ApiException(String message, Problem problem, JsonNode document, Duration retryAfter) {
        super(message);
        this.problem = problem;
        this.document = document;
        this.retryAfter = retryAfter;
    }

    static String summary(Problem problem) {
        return problem.title() + " (" + problem.status() + " " + problem.code() + ")";
    }

    /**
     * The HTTP status.
     *
     * @return the status
     */
    public final int status() {
        return problem.status();
    }

    /**
     * The stable error code.
     *
     * @return the code
     */
    public final String code() {
        return problem.code();
    }

    /**
     * A sentence for people.
     *
     * @return the title
     */
    public final String title() {
        return problem.title();
    }

    /**
     * Validation problems by field ({@code payload.<key>} for payload fields).
     *
     * @return the problems; empty when there are none
     */
    public final Map<String, List<FieldMessage>> errors() {
        return problem.errors();
    }

    /**
     * Names this request when you contact support.
     *
     * @return the trace id, or null
     */
    public final String traceId() {
        return problem.traceId();
    }

    /**
     * How long the API asks to wait (the Retry-After header).
     *
     * @return the time, or null when it did not say
     */
    public final Duration retryAfter() {
        return retryAfter;
    }

    /**
     * The error document's documented properties.
     *
     * @return the document
     */
    public final Problem problem() {
        return problem;
    }

    /**
     * The error document as it came, with properties {@link Problem} does not have.
     *
     * @return the JSON, or null when the answer had no error document (a proxy's error page, for example)
     */
    public final JsonNode document() {
        return document;
    }

    /** Builds the exception for an answer that is not a 2xx. */
    static ApiException from(TransportResponse response, Duration retryAfter) {
        int status = response.status();
        ObjectNode document = null;
        Problem problem = null;
        if (Json.readTree(response.body()) instanceof ObjectNode node && node.path("code").isTextual()) {
            document = node;
            ObjectNode known = node.deepCopy().put("status", status);
            if (!known.path("title").isTextual()) {
                known.put("title", "The API answered " + status + ".");
            }
            try {
                problem = Json.API.treeToValue(known, Problem.class);
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                problem = bare(known.path("title").textValue(), status, known.path("code").textValue());
            }
        }
        if (problem == null) {
            problem = bare("The API answered " + status + " without a problem document.", status, fallbackCode(status));
        }

        return create(problem, document, retryAfter);
    }

    /**
     * The exception the SDK throws for an error, of the class that fits the status and code. For your tests, when you
     * replace {@link TaskToHuman}.
     *
     * @param status the HTTP status
     * @param code the API's error code
     * @param title a sentence for people
     * @param retryAfter how long the API asks to wait, or null
     * @return the exception, such as a {@link RateLimitException} for 429
     */
    public static ApiException of(int status, String code, String title, Duration retryAfter) {
        return of(bare(title, status, code), retryAfter);
    }

    /**
     * Like {@link #of(int, String, String, Duration)}, with everything an error document can have.
     *
     * @param problem the error document
     * @param retryAfter how long the API asks to wait, or null
     * @return the exception
     */
    public static ApiException of(Problem problem, Duration retryAfter) {
        return create(problem, null, retryAfter);
    }

    private static ApiException create(Problem problem, JsonNode document, Duration retryAfter) {
        int status = problem.status();
        return switch (status) {
            case 400, 413 -> new ValidationException(problem, document, retryAfter);
            case 401 -> new AuthenticationException(problem, document, retryAfter);
            case 402 -> "not_enough_credits".equals(problem.code())
                    ? new NotEnoughCreditsException(problem, document, retryAfter)
                    : new LimitReachedException(problem, document, retryAfter);
            case 403 -> new PermissionDeniedException(problem, document, retryAfter);
            case 404 -> new NotFoundException(problem, document, retryAfter);
            case 409 -> new ConflictException(problem, document, retryAfter);
            case 410 -> "attachment_removed".equals(problem.code())
                    ? new AttachmentRemovedException(problem, document, retryAfter)
                    : new ApiException(problem, document, retryAfter);
            case 422 -> new UnprocessableException(problem, document, retryAfter);
            case 429 -> new RateLimitException(problem, document, retryAfter);
            default -> status >= 500
                    ? new ServerException(problem, document, retryAfter)
                    : new ApiException(problem, document, retryAfter);
        };
    }

    private static Problem bare(String title, int status, String code) {
        return new Problem(
                null, title, status, code, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    /** The documented codes, for an answer without a problem document (a proxy's HTML page, for example). */
    private static String fallbackCode(int status) {
        if (status >= 500) {
            return "server_error";
        }
        return switch (status) {
            case 401 -> "unauthorized";
            case 404 -> "not_found";
            case 429 -> "rate_limited";
            default -> "http_" + status;
        };
    }
}
