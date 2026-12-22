package com.tasktohuman;

import com.tasktohuman.HttpSender.Call;
import com.tasktohuman.HttpSender.Retry;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Signs people in with OAuth (authorization code with PKCE, a public client without a secret), so that your app works in
 * their TaskToHuman workspace without an API key. One instance serves every person and any number of threads.
 */
public final class OAuthClient {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, String> FORM = Map.of("Content-Type", "application/x-www-form-urlencoded");

    /** What the server takes. */
    private static final Pattern STATE = Pattern.compile("[ -~]{1,1024}");

    private final String clientId;
    private final String redirectUri;
    private final String issuer;
    private final String resource;
    private final HttpOptions options;
    private final HttpSender sender;
    private volatile Metadata metadata;

    private OAuthClient(Builder builder) {
        clientId = required("clientId", builder.clientId);
        redirectUri = required("redirectUri", builder.redirectUri);
        issuer = builder.issuer;
        resource = builder.resource == null ? issuer + "/v1" : builder.resource;
        options = builder.http == null ? HttpOptions.defaults() : builder.http;
        sender = senderFor(options);
    }

    /**
     * Starts a client.
     *
     * @return a builder
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Registers your app with the default server and connection. Do this once and store the client id.
     *
     * @param name the name people see when they sign in
     * @param redirectUris where the sign-in may come back to: https, or http on this computer
     * @return the registration
     */
    public static ClientRegistration registerClient(String name, List<String> redirectUris) {
        return registerClient(name, redirectUris, TaskToHumanBuilder.DEFAULT_BASE_URL, HttpOptions.defaults());
    }

    /**
     * Registers your app. After a lost answer it is not sent again, because that would register a second client.
     *
     * @param name the name people see when they sign in
     * @param redirectUris where the sign-in may come back to: https, or http on this computer
     * @param issuer the sign-in server, {@code https://api.tasktohuman.com}
     * @param http your own connection, timeout and retries
     * @return the registration
     */
    public static ClientRegistration registerClient(
            String name, List<String> redirectUris, String issuer, HttpOptions http) {
        HttpSender sender = senderFor(http);
        Metadata metadata = fetchMetadata(sender, Urls.base("OAuthClient: issuer", issuer));
        byte[] body = Json.write(Map.of("client_name", name, "redirect_uris", redirectUris));
        TransportResponse response = sender.send(new Call(
                "POST",
                endpoint("registration_endpoint", metadata.registrationEndpoint()),
                Map.of("Content-Type", "application/json"),
                RequestBody.of(body),
                Retry.RATE_LIMIT_ONLY));
        ClientRegistration registration = read(response, ClientRegistration.class);
        if (registration.clientId() == null) {
            throw unexpected(response.status());
        }
        return registration;
    }

    /**
     * Starts a sign-in with a random state, see {@link #createAuthorization(String)}.
     *
     * @return the URL for the browser, and what to keep for the callback
     */
    public Authorization createAuthorization() {
        return createAuthorization(randomText());
    }

    /**
     * Starts a sign-in. The first call of a client also asks the server for its addresses.
     *
     * @param state your own unguessable value, tied to the person's browser session: 1 to 1024 printable ASCII
     *     characters
     * @return the URL for the browser, and what to keep for the callback
     */
    public Authorization createAuthorization(String state) {
        if (state == null || !STATE.matcher(state).matches()) {
            throw new IllegalArgumentException(
                    "createAuthorization: state must be 1 to 1024 printable ASCII characters.");
        }
        String codeVerifier = randomText();
        Map<String, String> query = new LinkedHashMap<>();
        query.put("response_type", "code");
        query.put("client_id", clientId);
        query.put("redirect_uri", redirectUri);
        query.put("state", state);
        query.put("scope", "tasks");
        query.put("resource", resource);
        query.put("code_challenge", challenge(codeVerifier));
        query.put("code_challenge_method", "S256");
        URI endpoint = endpoint("authorization_endpoint", metadata().authorizationEndpoint());
        String separator = endpoint.getRawQuery() == null ? "?" : "&";
        return new Authorization(endpoint + separator + Urls.encode(query), state, codeVerifier);
    }

    /**
     * Checks the callback and returns the code. Exchange it at once: it lasts 2 minutes and works once.
     *
     * @param urlOrQuery the callback's full URL, or only its query string; null (no query at all) is refused as
     *     {@code invalid_callback}
     * @param expectedState the state of {@link Authorization}
     * @return the code
     * @throws OAuthException when the person refused ({@code access_denied}), or when the callback does not belong to
     *     this sign-in ({@code state_mismatch}, {@code issuer_mismatch}, {@code invalid_callback})
     */
    public String parseCallback(String urlOrQuery, String expectedState) {
        if (expectedState == null || expectedState.isEmpty()) {
            throw new IllegalArgumentException("parseCallback: expectedState must not be empty.");
        }
        Map<String, String> query = parseQuery(urlOrQuery);
        if (!MessageDigest.isEqual(bytes(expectedState), bytes(query.getOrDefault("state", "")))) {
            throw OAuthException.callback(
                    "The callback's state is not the one this sign-in started with.", "state_mismatch");
        }
        if (!issuer.equals(query.get("iss"))) {
            throw OAuthException.callback("The callback does not come from " + issuer + ".", "issuer_mismatch");
        }
        if (query.containsKey("error")) {
            String code = OAuthException.safeCode(query.get("error"), "invalid_callback");
            throw OAuthException.callback(
                    code.equals("access_denied")
                            ? "The person did not allow the connection (access_denied)."
                            : "The sign-in failed (" + code + ").",
                    code);
        }
        String code = query.get("code");
        if (code == null || code.isEmpty()) {
            throw OAuthException.callback("The callback has no code.", "invalid_callback");
        }
        return code;
    }

    /**
     * Exchanges the code for tokens. After a lost answer it is not sent again: a code works once, and a second use would
     * end the connection.
     *
     * @param code the code from {@link #parseCallback}
     * @param codeVerifier the verifier of {@link Authorization}
     * @return the tokens; store them
     */
    public TokenSet exchangeCode(String code, String codeVerifier) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", required("code", code));
        form.put("code_verifier", required("codeVerifier", codeVerifier));
        form.put("client_id", clientId);
        form.put("redirect_uri", redirectUri);
        form.put("resource", resource);
        return tokens(form, Retry.RATE_LIMIT_ONLY);
    }

    /**
     * Gets new tokens. The given refresh token is replaced: store the new set at once. {@link OAuthSession} does this for
     * you, also when the calling thread is interrupted; here an interrupt can lose the new tokens.
     *
     * <p>The server takes a replaced refresh token for 60 more seconds, so that a lost answer can be asked for again. To
     * stay inside that time, an attempt takes at most 15 seconds and none starts later than 45 seconds after the first.
     *
     * @param refreshToken the newest refresh token
     * @return the new tokens
     * @throws SignInRequiredException when the connection is over
     */
    public TokenSet refresh(String refreshToken) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "refresh_token");
        form.put("refresh_token", required("refreshToken", refreshToken));
        form.put("client_id", clientId);
        try {
            return tokens(form, Retry.REFRESH);
        } catch (OAuthException e) {
            if (e.code().equals("invalid_grant")) {
                throw new SignInRequiredException(e.status());
            }
            throw e;
        }
    }

    /**
     * Ends the connection a token belongs to. The server does not say whether the token existed.
     *
     * @param token the access token or the refresh token
     */
    public void revoke(String token) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("token", required("token", token));
        form.put("client_id", clientId);
        post("revocation_endpoint", metadata().revocationEndpoint(), form, Retry.SAFE);
    }

    HttpOptions options() {
        return options;
    }

    private TokenSet tokens(Map<String, String> form, Retry retry) {
        TransportResponse response = post("token_endpoint", metadata().tokenEndpoint(), form, retry);
        TokenAnswer answer = read(response, TokenAnswer.class);
        if (answer.accessToken() == null || answer.refreshToken() == null || answer.expiresIn() == null) {
            throw unexpected(response.status());
        }
        return new TokenSet(
                answer.accessToken(),
                answer.refreshToken(),
                options.clock.instant().plusSeconds(answer.expiresIn()),
                answer.scope());
    }

    private TransportResponse post(String name, String url, Map<String, String> form, Retry retry) {
        return sender.send(new Call("POST", endpoint(name, url), FORM, RequestBody.of(bytes(Urls.encode(form))), retry));
    }

    /** Asked once. Two threads may ask at the same time at the start; both get the same answer. */
    private Metadata metadata() {
        Metadata known = metadata;
        if (known == null) {
            known = fetchMetadata(sender, issuer);
            metadata = known;
        }
        return known;
    }

    private static Metadata fetchMetadata(HttpSender sender, String issuer) {
        URI uri = URI.create(issuer + "/.well-known/oauth-authorization-server");
        TransportResponse response = sender.send(new Call("GET", uri, Map.of(), null, Retry.SAFE));
        Metadata metadata = read(response, Metadata.class);
        if (!issuer.equals(metadata.issuer())) {
            throw new OAuthException(
                    "The sign-in server's metadata names another issuer than " + issuer + ".",
                    "issuer_mismatch",
                    response.status(),
                    null);
        }
        endpoint("authorization_endpoint", metadata.authorizationEndpoint()); // On another host, for the browser.
        ownEndpoint("token_endpoint", metadata.tokenEndpoint(), issuer);
        ownEndpoint("registration_endpoint", metadata.registrationEndpoint(), issuer);
        ownEndpoint("revocation_endpoint", metadata.revocationEndpoint(), issuer);
        return metadata;
    }

    private static <T> T read(TransportResponse response, Class<T> type) {
        try {
            return Json.read(response, type);
        } catch (TaskToHumanException e) {
            throw unexpected(response.status());
        }
    }

    private static OAuthException unexpected(int status) {
        return new OAuthException(
                "The sign-in server's answer (" + status + ") is not what the SDK expects.",
                "invalid_response",
                status,
                null);
    }

    /** Codes and tokens go only to the issuer itself. */
    private static void ownEndpoint(String name, String url, String issuer) {
        if (!Urls.sameOrigin(endpoint(name, url), URI.create(issuer))) {
            throw noUsable(name);
        }
    }

    private static OAuthException noUsable(String name) {
        return new OAuthException(
                "The sign-in server's metadata has no usable " + name + ".", "invalid_response", 200, null);
    }

    private static URI endpoint(String name, String url) {
        try {
            return Urls.secure(name, url);
        } catch (IllegalArgumentException e) {
            throw noUsable(name);
        }
    }

    private static HttpSender senderFor(HttpOptions options) {
        return new HttpSender(options, null, false, OAuthException::from);
    }

    private static Map<String, String> parseQuery(String urlOrQuery) {
        String text = urlOrQuery == null ? "" : urlOrQuery.replaceFirst("#.*$", "");
        int start = text.indexOf('?');
        if (start >= 0) {
            text = text.substring(start + 1);
        } else if (text.contains("://")) {
            text = ""; // A URL without a query: somebody opened the callback address by hand.
        }
        if (text.isBlank()) {
            throw OAuthException.callback("The callback has no parameters.", "invalid_callback");
        }
        Map<String, String> query = new HashMap<>();
        for (String pair : text.split("&")) {
            String[] parts = pair.split("=", 2);
            boolean repeated;
            try {
                repeated = query.put(decode(parts[0]), parts.length == 2 ? decode(parts[1]) : "") != null;
            } catch (IllegalArgumentException e) {
                throw OAuthException.callback("The callback's query cannot be read.", "invalid_callback");
            }
            if (repeated) {
                throw OAuthException.callback("The callback repeats a parameter.", "invalid_callback");
            }
        }
        return query;
    }

    private static String decode(String text) {
        return URLDecoder.decode(text, StandardCharsets.UTF_8);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** 43 characters from 32 random bytes. */
    private static String randomText() {
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        return base64Url(random);
    }

    private static String challenge(String codeVerifier) {
        try {
            return base64Url(MessageDigest.getInstance("SHA-256").digest(bytes(codeVerifier)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("This Java runtime has no SHA-256.", e);
        }
    }

    private static String base64Url(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static String required(String name, String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("OAuthClient: " + name + " is required.");
        }
        return value;
    }

    record Metadata(
            String issuer,
            String authorizationEndpoint,
            String tokenEndpoint,
            String registrationEndpoint,
            String revocationEndpoint) {}

    record TokenAnswer(String accessToken, String refreshToken, Long expiresIn, String scope) {
        @Override
        public String toString() {
            return "TokenAnswer[]";
        }
    }

    /** Builds an {@link OAuthClient}. */
    public static final class Builder {
        private String clientId;
        private String redirectUri;
        private String issuer = TaskToHumanBuilder.DEFAULT_BASE_URL;
        private String resource;
        private HttpOptions http;

        private Builder() {}

        /**
         * Your app's client id. Required.
         *
         * @param clientId from {@link OAuthClient#registerClient}, or the https URL of your client ID metadata document
         * @return this builder
         */
        public Builder clientId(String clientId) {
            this.clientId = clientId;
            return this;
        }

        /**
         * Where the sign-in comes back to. Required.
         *
         * @param redirectUri one of the registered redirect URIs
         * @return this builder
         */
        public Builder redirectUri(String redirectUri) {
            this.redirectUri = redirectUri;
            return this;
        }

        /**
         * Another sign-in server, for tests.
         *
         * @param issuer default {@code https://api.tasktohuman.com}
         * @return this builder
         */
        public Builder issuer(String issuer) {
            this.issuer = Urls.base("OAuthClient: issuer", issuer);
            return this;
        }

        /**
         * What the tokens are for.
         *
         * @param resource default the issuer followed by {@code /v1}
         * @return this builder
         */
        public Builder resource(String resource) {
            this.resource = resource;
            return this;
        }

        /**
         * Your own connection, timeout, retries or clock.
         *
         * @param http the options; default {@link HttpOptions#defaults()}
         * @return this builder
         */
        public Builder http(HttpOptions http) {
            this.http = Objects.requireNonNull(http, "http");
            return this;
        }

        /**
         * Builds the client. Nothing is sent yet.
         *
         * @return the client
         */
        public OAuthClient build() {
            return new OAuthClient(this);
        }
    }
}
