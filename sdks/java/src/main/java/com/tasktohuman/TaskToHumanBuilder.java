package com.tasktohuman;

import java.util.Objects;

/** Builds a {@link TaskToHuman} client. Give exactly one kind of credentials. */
public final class TaskToHumanBuilder {
    /** Where the API lives. */
    static final String DEFAULT_BASE_URL = "https://api.tasktohuman.com";

    private String baseUrl = DEFAULT_BASE_URL;
    private AccessTokenSource credentials;
    private boolean renewable;
    private HttpOptions http;

    TaskToHumanBuilder() {}

    /**
     * Signs in with a workspace API key. Keep it on the server.
     *
     * @param apiKey {@code tth_live_…} or {@code tth_test_…}
     * @return this builder
     */
    public TaskToHumanBuilder apiKey(String apiKey) {
        return fixed("apiKey", apiKey);
    }

    /**
     * Signs in with an OAuth access token that you renew yourself.
     *
     * @param accessToken the token
     * @return this builder
     */
    public TaskToHumanBuilder accessToken(String accessToken) {
        return fixed("accessToken", accessToken);
    }

    /**
     * Signs in with whatever token the source gives, asked before every request. When the API refuses a token as
     * expired, the source is asked for a new one and the request is sent once more.
     *
     * @param source an {@link OAuthSession}, or your own
     * @return this builder
     */
    public TaskToHumanBuilder accessTokenSource(AccessTokenSource source) {
        return credentials(Objects.requireNonNull(source, "source"), true);
    }

    /**
     * Another API address, for tests.
     *
     * @param baseUrl default {@code https://api.tasktohuman.com}; plain http only for localhost
     * @return this builder
     */
    public TaskToHumanBuilder baseUrl(String baseUrl) {
        this.baseUrl = Urls.base("TaskToHuman: baseUrl", baseUrl);
        return this;
    }

    /**
     * Your own connection, timeout, retries or clock.
     *
     * @param http the options; default {@link HttpOptions#defaults()}
     * @return this builder
     */
    public TaskToHumanBuilder http(HttpOptions http) {
        this.http = Objects.requireNonNull(http, "http");
        return this;
    }

    /**
     * Builds the client. Nothing is sent yet.
     *
     * @return the client
     */
    public TaskToHuman build() {
        if (credentials == null) {
            throw new IllegalArgumentException("TaskToHuman: give an apiKey, an accessToken or an accessTokenSource.");
        }
        return new DefaultTaskToHuman(
                baseUrl, credentials, renewable, http == null ? HttpOptions.defaults() : http);
    }

    private TaskToHumanBuilder fixed(String what, String value) {
        String token = value == null ? "" : value.trim();
        if (!HttpSender.isToken(token)) {
            // Never repeats the value.
            throw new IllegalArgumentException("TaskToHuman: " + what + " must be printable ASCII without spaces.");
        }
        return credentials(() -> token, false);
    }

    private TaskToHumanBuilder credentials(AccessTokenSource source, boolean canRenew) {
        if (credentials != null) {
            throw new IllegalArgumentException(
                    "TaskToHuman: give only one of apiKey, accessToken and accessTokenSource.");
        }
        credentials = source;
        renewable = canRenew;
        return this;
    }
}
