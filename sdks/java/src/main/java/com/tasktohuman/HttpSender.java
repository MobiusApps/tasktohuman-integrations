package com.tasktohuman;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Sends one call through the transport, with the credentials and the retry rules. */
final class HttpSender {
    /** Which failures a call may retry. */
    enum Retry {
        /**
         * 429, 500, 502, 503, 504, network errors and timeouts. For reads, createTask (always sent with an
         * Idempotency-Key) and uploads (a lost answer can leave an unused copy, which the API deletes).
         */
        SAFE,
        /**
         * Only a 429, which the server refused before doing anything. For calls a repeat would harm: cancelTask (a lost
         * success would come back as a 409), the exchange of a sign-in code (it works once) and the registration of a
         * client (a repeat would register a second one).
         */
        RATE_LIMIT_ONLY,
        /**
         * Like SAFE, but inside the 60 seconds in which the server still takes a replaced refresh token: after a lost
         * answer, a later attempt would count as reuse and end the connection.
         */
        REFRESH
    }

    /** One call. The body may be null. */
    record Call(String method, URI uri, Map<String, String> headers, RequestBody body, Retry retry) {
        @Override
        public String toString() {
            return "Call[" + method + "]";
        }
    }

    /** Builds the exception for an answer that is not a 2xx. */
    interface ErrorFactory {
        TaskToHumanException create(TransportResponse response, Duration retryAfter);
    }

    private static final Set<Integer> RETRYABLE = Set.of(429, 500, 502, 503, 504);
    /** A longer Retry-After is not waited for: the exception is thrown at once, with retryAfter set. */
    private static final Duration MAX_RETRY_AFTER = Duration.ofSeconds(60);

    private static final Duration REFRESH_TIMEOUT = Duration.ofSeconds(15);
    /** No attempt of a refresh starts later than this after the first one. */
    private static final Duration REFRESH_WINDOW = Duration.ofSeconds(45);

    private static final Pattern SECONDS = Pattern.compile("\\d{1,6}");
    private static final Pattern INVALID_TOKEN = Pattern.compile("error\\s*=\\s*\"?invalid_token\\b");

    private final HttpOptions options;
    private final AccessTokenSource credentials;
    private final boolean renewable;
    private final ErrorFactory errors;

    /**
     * @param credentials gives the bearer token, or null to send none
     * @param renewable whether a 401 invalid_token makes the sender ask the credentials for a new token, once
     */
    HttpSender(HttpOptions options, AccessTokenSource credentials, boolean renewable, ErrorFactory errors) {
        this.options = options;
        this.credentials = credentials;
        this.renewable = renewable;
        this.errors = errors;
    }

    /** Sends the call and returns its 2xx answer; anything else is thrown. */
    TransportResponse send(Call call) {
        String renewed = null;
        Instant start = options.clock.instant();
        int attempt = 0;
        while (true) {
            String token = renewed != null ? renewed : credentials == null ? null : credentials.accessToken();
            TransportRequest request = request(call, token);

            TaskToHumanException failure;
            boolean retryable;
            Duration wait = backoff(attempt);
            try {
                TransportResponse response = options.transport.send(request);
                int status = response.status();
                if (status >= 200 && status < 300) {
                    return response;
                }
                if (status >= 300 && status < 400) {
                    throw new ApiConnectionException(
                            "The API answered with a redirect (" + status
                                    + "); the SDK does not follow redirects. Check the base URL.",
                            null);
                }
                if (status == 401 && renewable && renewed == null && refusedToken(response)) {
                    renewed = credentials.refreshAccessToken(token);
                    continue;
                }
                Duration retryAfter = retryAfter(response.header("Retry-After"));
                failure = errors.create(response, retryAfter);
                retryable = status == 429 || (call.retry() != Retry.RATE_LIMIT_ONLY && RETRYABLE.contains(status));
                if (retryAfter != null) {
                    retryable &= retryAfter.compareTo(MAX_RETRY_AFTER) <= 0;
                    wait = retryAfter;
                }
            } catch (InterruptedException e) {
                throw interrupted(e);
            } catch (IOException e) {
                failure = connectionFailure(e, request.timeout());
                retryable = call.retry() != Retry.RATE_LIMIT_ONLY;
            }

            if (!retryable || attempt >= options.maxRetries || tooLate(call, start, wait)) {
                throw failure;
            }
            pause(wait);
            if (tooLate(call, start, Duration.ZERO)) {
                throw failure; // The wait took longer than asked, for example on a computer that slept.
            }
            attempt++;
        }
    }

    private boolean tooLate(Call call, Instant start, Duration wait) {
        return call.retry() == Retry.REFRESH
                && options.clock.instant().plus(wait).isAfter(start.plus(REFRESH_WINDOW));
    }

    private Duration timeout(Call call) {
        boolean shorter = call.retry() == Retry.REFRESH && options.timeout.compareTo(REFRESH_TIMEOUT) > 0;
        return shorter ? REFRESH_TIMEOUT : options.timeout;
    }

    private TransportRequest request(Call call, String token) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (credentials != null) {
            headers.put("Authorization", "Bearer " + checkedToken(token));
        }
        headers.put("Accept", "application/json");
        headers.put("User-Agent", "tasktohuman-java/" + Version.VERSION);
        headers.putAll(call.headers());
        return new TransportRequest(call.method(), call.uri(), headers, call.body(), timeout(call));
    }

    /** A token with a stray newline would otherwise reach the text of an HTTP client's exception. */
    private static String checkedToken(String token) {
        if (!isToken(token)) {
            throw new TaskToHumanException(
                    "The access token source returned no usable token (printable ASCII, no spaces).");
        }
        return token;
    }

    static boolean isToken(String token) {
        return token != null && !token.isEmpty() && token.chars().allMatch(c -> c > 0x20 && c < 0x7f);
    }

    /** Waits, or throws when the thread is interrupted. */
    void pause(Duration duration) {
        try {
            options.sleeper.sleep(duration);
        } catch (InterruptedException e) {
            throw interrupted(e);
        }
    }

    static ApiConnectionException interrupted(InterruptedException cause) {
        Thread.currentThread().interrupt();
        return new ApiConnectionException("The thread was interrupted while calling the API.", cause);
    }

    private ApiConnectionException connectionFailure(IOException cause, Duration limit) {
        boolean timeout = (cause instanceof HttpTimeoutException && !(cause instanceof HttpConnectTimeoutException))
                || cause instanceof SocketTimeoutException;
        return new ApiConnectionException(
                timeout
                        ? "The API did not answer within " + limit.toMillis() + " ms."
                        : "The request to the API failed before an answer arrived.",
                cause);
    }

    private static boolean refusedToken(TransportResponse response) {
        List<String> values = response.headers().getOrDefault("WWW-Authenticate", List.of());
        return values.stream().anyMatch(value -> INVALID_TOKEN.matcher(value).find());
    }

    /** 0.5 s, then 1 s, then 2 s, up to a minute. */
    private static Duration backoff(int attempt) {
        return Duration.ofMillis(Math.min(500L << Math.min(attempt, 10), 60_000));
    }

    /** Whole seconds; anything else (absent, an HTTP date, garbage) gives null and the normal backoff. */
    private static Duration retryAfter(String value) {
        if (value == null || !SECONDS.matcher(value.trim()).matches()) {
            return null;
        }
        return Duration.ofSeconds(Long.parseLong(value.trim()));
    }
}
