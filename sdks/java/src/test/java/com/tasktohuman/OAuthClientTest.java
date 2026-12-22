package com.tasktohuman;

import static com.tasktohuman.FakeTransport.drop;
import static com.tasktohuman.FakeTransport.json;
import static com.tasktohuman.FakeTransport.problem;
import static com.tasktohuman.FakeTransport.text;
import static com.tasktohuman.Fixtures.object;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tasktohuman.FakeTransport.Reply;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** The sign-in: URL, callback, exchange, refresh, revoke and registration. */
class OAuthClientTest {
    static final String ISSUER = "https://api.tasktohuman.com";
    static final String CLIENT_ID = "tth_" + "oac_" + "client";
    static final String REDIRECT = "https://app.example.com/callback?x=1";
    static final String ACCESS = "tth_" + "oat_" + "ACCESS";
    static final String REFRESH = "tth_" + "ort_" + "REFRESH";

    static final Reply METADATA = json(200, object("{'issuer':'" + ISSUER
            + "','authorization_endpoint':'https://app.tasktohuman.com/oauth/authorize','token_endpoint':'" + ISSUER
            + "/oauth/token','registration_endpoint':'" + ISSUER + "/oauth/register','revocation_endpoint':'" + ISSUER
            + "/oauth/revoke','code_challenge_methods_supported':['S256']}"));

    static Reply tokens(int number) {
        return json(200, object("{'access_token':'" + ACCESS + number + "','token_type':'Bearer','expires_in':900,"
                + "'refresh_token':'" + REFRESH + number + "','scope':'tasks'}"));
    }

    static Reply oauthError(int status, String error, String... headers) {
        return json(status, object("{'error':'" + error + "'}"), headers);
    }

    private final FakeTime time = new FakeTime();

    static OAuthClient client(FakeTime time, HttpTransport transport) {
        return OAuthClient.builder().clientId(CLIENT_ID).redirectUri(REDIRECT).http(time.options(transport).build()).build();
    }

    private OAuthClient client(Reply... afterMetadata) {
        Reply[] replies = new Reply[afterMetadata.length + 1];
        replies[0] = METADATA;
        System.arraycopy(afterMetadata, 0, replies, 1, afterMetadata.length);
        transport = new FakeTransport(replies);
        return client(time, transport);
    }

    private FakeTransport transport;

    @Test
    void theAuthorizationUrlHasEverythingAndPkce() throws Exception {
        OAuthClient client = client();
        Authorization authorization = client.createAuthorization();
        URI url = URI.create(authorization.url());
        assertEquals("https://app.tasktohuman.com/oauth/authorize", authorization.url().split("\\?")[0]);
        Map<String, String> query = new TreeMap<>(
                new FakeTransport.Sent("", url, Map.of(), url.getRawQuery(), null).form());
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(authorization.codeVerifier().getBytes(StandardCharsets.US_ASCII));
        assertEquals(
                new TreeMap<>(Map.of(
                        "response_type", "code", "client_id", CLIENT_ID, "redirect_uri", REDIRECT, "state", authorization.state(),
                        "scope", "tasks", "resource", ISSUER + "/v1", "code_challenge_method", "S256",
                        "code_challenge", Base64.getUrlEncoder().withoutPadding().encodeToString(hash))),
                query);
        assertTrue(authorization.codeVerifier().matches("[A-Za-z0-9_-]{43}"));
        assertTrue(authorization.state().matches("[A-Za-z0-9_-]{43}"));

        Authorization second = client.createAuthorization("my state&");
        assertEquals("my state&", second.state());
        assertTrue(second.url().contains("state=my+state%26&"));
        assertNotEquals(authorization.codeVerifier(), second.codeVerifier());
        assertEquals(List.of("/.well-known/oauth-authorization-server"), transport.targets(), "asked once");
        assertFalse(transport.sent.get(0).headers().containsKey("Authorization"));
        assertFalse(authorization.toString().contains(authorization.codeVerifier()));
        for (String bad : new String[] {null, "", "x".repeat(1025), "caf\u00e9", "line\nbreak", "end\n", "\u007f"}) {
            assertThrows(IllegalArgumentException.class, () -> client.createAuthorization(bad));
        }
        assertEquals(1024, client.createAuthorization(" ~".repeat(512)).state().length());
    }

    @Test
    void metadataMustNameTheIssuerAndUseHttps() {
        FakeTransport other = new FakeTransport(json(200, object("{'issuer':'https://evil.example'}")));
        assertEquals("issuer_mismatch", assertThrows(OAuthException.class, () -> client(time, other).createAuthorization()).code());
        FakeTransport plain = new FakeTransport(json(200, object("{'issuer':'" + ISSUER + "','authorization_endpoint':'http://app.example.com'}")));
        assertEquals("invalid_response", assertThrows(OAuthException.class, () -> client(time, plain).createAuthorization()).code());
        for (Reply bad : List.of(json(200, object("{'access_token':'a'}")), text(200, "<html>"))) {
            assertEquals("invalid_response", assertThrows(OAuthException.class, () -> client(bad).exchangeCode("c", "v")).code());
        }
        assertThrows(IllegalArgumentException.class, () -> OAuthClient.builder().issuer("http://example.com"));
        assertThrows(IllegalArgumentException.class, () -> OAuthClient.builder().clientId("x").build());
    }

    @Test
    void tokensGoOnlyToTheIssuersOwnOrigin() {
        ObjectNode good = (ObjectNode) Fixtures.json(new String(answer(METADATA).body(), StandardCharsets.UTF_8));
        for (String name : List.of("token_endpoint", "registration_endpoint", "revocation_endpoint")) {
            for (String bad : List.of("https://evil.example/x", "https://app.tasktohuman.com/x", "http://api.tasktohuman.com/x",
                    "https://api.tasktohuman.com:8443/x", "/relative", "")) {
                refusedMetadata(good.deepCopy().put(name, bad));
            }
            ObjectNode missing = good.deepCopy();
            missing.remove(name);
            refusedMetadata(missing);
        }
        refusedMetadata(good.deepCopy().put("authorization_endpoint", "http://app.tasktohuman.com/x"));
        client(time, new FakeTransport(json(200, good.deepCopy().put("token_endpoint", "https://API.tasktohuman.com:443/t"))))
                .createAuthorization();
    }

    private static TransportResponse answer(Reply reply) {
        try {
            return reply.to(null);
        } catch (java.io.IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private void refusedMetadata(ObjectNode document) {
        FakeTransport fake = new FakeTransport(json(200, document));
        OAuthException error = assertThrows(OAuthException.class, () -> client(time, fake).refresh(REFRESH));
        assertEquals("invalid_response", error.code());
        assertEquals(1, fake.sent.size(), "the token is not sent");
    }

    /** An answer that takes this long and is lost. */
    private Reply lostAfter(int seconds) {
        return request -> {
            time.advance(Duration.ofSeconds(seconds));
            throw new java.net.http.HttpTimeoutException("x");
        };
    }

    private int refreshesOf(HttpOptions options) {
        ApiConnectionException error = assertThrows(ApiConnectionException.class, () -> OAuthClient.builder()
                .clientId(CLIENT_ID).redirectUri(REDIRECT).http(options).build().refresh(REFRESH));
        assertTrue(error.getMessage().contains(" within "));
        return transport.sent.size() - 1;
    }

    @Test
    void aRefreshStaysInsideTheServersGrace() {
        transport = new FakeTransport(METADATA, lostAfter(15));
        assertEquals(3, refreshesOf(time.options(transport).build()), "at 0, 15.5 and 31.5 seconds");
        assertEquals(Duration.ofSeconds(30), transport.sent.get(0).request().timeout());
        assertEquals(Duration.ofSeconds(15), transport.sent.get(1).request().timeout());

        // The fourth would start at 48.5 seconds.
        transport = new FakeTransport(METADATA, lostAfter(15));
        assertEquals(3, refreshesOf(time.options(transport).maxRetries(9).build()));

        // A shorter timeout of the caller stays: 0, 5.5, 11.5, 18.5 and 27.5; then 40.5; the next would be at 61.5.
        transport = new FakeTransport(METADATA, lostAfter(5));
        assertEquals(6, refreshesOf(time.options(transport).timeout(Duration.ofSeconds(5)).maxRetries(9).build()));
        assertEquals(Duration.ofSeconds(5), transport.sent.get(1).request().timeout());
    }

    @Test
    void aRefreshThatSleptTooLongIsNotSentAgain() {
        transport = new FakeTransport(METADATA, drop());
        HttpOptions options = time.options(transport).sleeper(asked -> time.advance(Duration.ofMinutes(5))).build();
        assertThrows(ApiConnectionException.class, () -> OAuthClient.builder()
                .clientId(CLIENT_ID).redirectUri(REDIRECT).http(options).build().refresh(REFRESH));
        assertEquals(2, transport.sent.size());
    }

    @Test
    void aRefreshWaitsForRetryAfterOnlyInsideTheWindow() {
        client(oauthError(429, "temporarily_unavailable", "Retry-After", "45"), tokens(1)).refresh(REFRESH);
        assertEquals(3, transport.sent.size());
        OAuthException error = assertThrows(OAuthException.class,
                () -> client(oauthError(429, "temporarily_unavailable", "Retry-After", "46"), tokens(1)).refresh(REFRESH));
        assertEquals("temporarily_unavailable", error.code());
        assertEquals(2, transport.sent.size());
    }

    private void callbackRefused(String code, String callback) {
        OAuthException error = assertThrows(OAuthException.class, () -> client().parseCallback(callback, "s1"));
        assertEquals(code, error.code());
        assertEquals(0, error.status());
        assertFalse(error.toString().contains("SECRET"));
    }

    @Test
    void callbacks() {
        String iss = "&iss=https%3A%2F%2Fapi.tasktohuman.com";
        for (String good : List.of(REDIRECT + "&code=abc&state=s1" + iss, "code=abc&state=s1" + iss, "?code=abc&state=s1" + iss + "#f")) {
            assertEquals("abc", client().parseCallback(good, "s1"));
        }
        callbackRefused("access_denied", "error=access_denied&state=s1" + iss);
        callbackRefused("invalid_callback", "error=SECRET&state=s1" + iss);
        callbackRefused("state_mismatch", "code=SECRET&state=other" + iss);
        callbackRefused("state_mismatch", "code=SECRET" + iss);
        for (String empty : new String[] {null, "", " ", "?", "#f", "https://app.example.com/callback", "https://app.example.com/callback?"}) {
            callbackRefused("invalid_callback", empty);
        }
        callbackRefused("issuer_mismatch", "code=SECRET&state=s1&iss=https%3A%2F%2Fevil.example");
        callbackRefused("issuer_mismatch", "code=SECRET&state=s1");
        callbackRefused("invalid_callback", "state=s1" + iss);
        callbackRefused("invalid_callback", "code=SECRET&code=b&state=s1" + iss);
        callbackRefused("invalid_callback", "code=%zz&state=s1" + iss);
        assertThrows(IllegalArgumentException.class, () -> client().parseCallback("code=a&state=", ""));
    }

    @Test
    void exchangeSendsTheFormAndComputesTheExpiry() {
        TokenSet tokens = client(tokens(1)).exchangeCode("the code", "the-verifier");
        assertEquals(new TokenSet(ACCESS + 1, REFRESH + 1, time.instant().plusSeconds(900), "tasks"), tokens);
        FakeTransport.Sent sent = transport.sent.get(1);
        assertEquals("POST", sent.method());
        assertEquals(ISSUER + "/oauth/token", sent.uri().toString());
        assertEquals("application/x-www-form-urlencoded", sent.headers().get("Content-Type"));
        assertFalse(sent.headers().containsKey("Authorization"));
        assertEquals(
                Map.of("grant_type", "authorization_code", "code", "the code", "code_verifier", "the-verifier",
                        "client_id", CLIENT_ID, "redirect_uri", REDIRECT, "resource", ISSUER + "/v1"),
                sent.form());
    }

    @Test
    void aCodeIsNeverSentTwiceExceptAfterA429() {
        for (Reply reply : List.of(drop(), problem(503, "server_error"))) {
            OAuthClient client = client(reply);
            assertThrows(TaskToHumanException.class, () -> client.exchangeCode("SECRET", "v"));
            assertEquals(2, transport.sent.size());
        }
        client(oauthError(429, "temporarily_unavailable", "Retry-After", "3"), tokens(1)).exchangeCode("c", "v");
        assertEquals(3, transport.sent.size());
    }

    @Test
    void refreshSendsTheFormAndIsRetried() {
        assertEquals(ACCESS + 2, client(drop(), tokens(2)).refresh(REFRESH + 1).accessToken());
        assertEquals(3, transport.sent.size());
        assertEquals(
                Map.of("grant_type", "refresh_token", "refresh_token", REFRESH + 1, "client_id", CLIENT_ID),
                transport.sent.get(2).form());
    }

    @Test
    void refusalsHaveTheServersCode() {
        SignInRequiredException ended = assertThrows(
                SignInRequiredException.class, () -> client(oauthError(400, "invalid_grant")).refresh(REFRESH));
        assertEquals("invalid_grant", ended.code());
        assertEquals(400, ended.status());
        OAuthException unknown = assertThrows(OAuthException.class, () -> client(oauthError(401, "invalid_client")).refresh(REFRESH));
        assertEquals("invalid_client", unknown.code());
        assertEquals(401, unknown.status());
        OAuthException busy = assertThrows(
                OAuthException.class, () -> client(oauthError(429, "temporarily_unavailable", "Retry-After", "90")).refresh(REFRESH));
        assertEquals(Duration.ofSeconds(90), busy.retryAfter());
        assertEquals("http_502", assertThrows(OAuthException.class, () -> client(text(502, "<html>")).exchangeCode("c", "v")).code());
        assertEquals("oauth_disabled", assertThrows(OAuthException.class, () -> client(problem(404, "oauth_disabled")).exchangeCode("c", "v")).code());
    }

    @Test
    void nothingSecretIsInAnyMessage() {
        String echo = "{'error':'" + REFRESH + "','error_description':'" + REFRESH + "'}";
        for (Reply reply : List.of(json(400, object(echo)), json(200, object(echo)), text(200, REFRESH), text(500, REFRESH), drop())) {
            for (Throwable error = assertThrows(TaskToHumanException.class, () -> client(reply).refresh(REFRESH)); error != null; error = error.getCause()) {
                assertFalse(error.toString().contains(REFRESH), error.toString());
            }
        }
        TokenSet tokens = client(tokens(1)).refresh(REFRESH);
        assertFalse(tokens.toString().contains("tth_"));
    }

    @Test
    void revokeTakesTheEmptyAnswer() {
        client(text(200, "")).revoke(ACCESS);
        assertEquals("/oauth/revoke", transport.sent.get(1).target());
        assertEquals(Map.of("token", ACCESS, "client_id", CLIENT_ID), transport.sent.get(1).form());
    }

    @Test
    void registerClient() {
        FakeTransport fake = new FakeTransport(METADATA, json(201, object("{'client_id':'" + CLIENT_ID
                + "','client_id_issued_at':1,'client_name':'My app','redirect_uris':['" + REDIRECT + "']}")));
        ClientRegistration registration = OAuthClient.registerClient("My app", List.of(REDIRECT), ISSUER, time.options(fake).build());
        assertEquals(new ClientRegistration(CLIENT_ID, "My app", List.of(REDIRECT), 1L), registration);
        assertEquals("/oauth/register", fake.sent.get(1).target());
        for (Reply lost : List.of(drop(), problem(503, "server_error"))) {
            FakeTransport once = new FakeTransport(METADATA, lost);
            assertThrows(TaskToHumanException.class,
                    () -> OAuthClient.registerClient("My app", List.of(REDIRECT), ISSUER, time.options(once).build()));
            assertEquals(2, once.sent.size(), "a second one would register another client");
        }
        assertEquals(object("{'client_name':'My app','redirect_uris':['" + REDIRECT + "']}"), fake.sent.get(1).json());
    }

    @Test
    void tokenSetsAreStoredAsJson() {
        TokenSet tokens = new TokenSet(ACCESS, REFRESH, time.instant(), null);
        assertEquals(
                object("{'accessToken':'" + ACCESS + "','refreshToken':'" + REFRESH + "','expiresAt':'2026-12-22T10:00:00Z'}"),
                Fixtures.json(tokens.toJson()));
        assertEquals(tokens, TokenSet.fromJson(tokens.toJson()));
        for (String bad : new String[] {null, "", "null", "{}", REFRESH}) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> TokenSet.fromJson(bad));
            assertNull(error.getCause());
        }
    }
}
