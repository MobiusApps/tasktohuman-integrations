package com.tasktohuman;

import static com.tasktohuman.FakeTransport.drop;
import static com.tasktohuman.FakeTransport.problem;
import static com.tasktohuman.Fixtures.api;
import static com.tasktohuman.OAuthClientTest.ACCESS;
import static com.tasktohuman.OAuthClientTest.METADATA;
import static com.tasktohuman.OAuthClientTest.REFRESH;
import static com.tasktohuman.OAuthClientTest.oauthError;
import static com.tasktohuman.OAuthClientTest.tokens;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tasktohuman.FakeTransport.Reply;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Renewing tokens. */
@Timeout(30)
class OAuthSessionTest {
    private static final int THREADS = 16;

    private final FakeTime time = new FakeTime();
    private final List<TokenSet> stored = java.util.Collections.synchronizedList(new ArrayList<>());
    private FakeTransport transport;

    /** A session whose token has the given time left. The first answer is always the server's metadata. */
    private OAuthSession session(Duration left, Reply... afterMetadata) {
        Reply[] replies = new Reply[afterMetadata.length + 1];
        replies[0] = METADATA;
        System.arraycopy(afterMetadata, 0, replies, 1, afterMetadata.length);
        transport = new FakeTransport(replies);
        return new OAuthSession(
                OAuthClientTest.client(time, transport),
                new TokenSet(ACCESS + 0, REFRESH + 0, time.instant().plus(left), "tasks"),
                stored::add);
    }

    @Test
    void aTokenIsRenewedInItsLastMinute() {
        OAuthSession session = session(Duration.ofSeconds(900), tokens(1), tokens(2));
        time.advance(Duration.ofSeconds(839));
        assertEquals(ACCESS + 0, session.accessToken());
        assertEquals(0, transport.sent.size());
        time.advance(Duration.ofSeconds(1));
        assertEquals(ACCESS + 1, session.accessToken());
        assertEquals(ACCESS + 1, session.accessToken());
        time.advance(Duration.ofSeconds(900));
        assertEquals(ACCESS + 2, session.accessToken());
        assertEquals(REFRESH + 0, transport.sent.get(1).form().get("refresh_token"));
        assertEquals(REFRESH + 1, transport.sent.get(2).form().get("refresh_token"), "the rotated token is used next");
        assertEquals(List.of(REFRESH + 1, REFRESH + 2), stored.stream().map(TokenSet::refreshToken).toList());
        assertEquals(stored.get(1), session.tokens());
    }

    @Test
    void tokensAreStoredBeforeTheyAreUsed() {
        List<String> order = new ArrayList<>();
        FakeTransport fake = new FakeTransport(METADATA, tokens(1), api("me").reply());
        HttpOptions options = time.options(request -> {
            order.add(request.uri().getPath());
            return fake.send(request);
        }).build();
        OAuthClient oauth = OAuthClient.builder().clientId("c").redirectUri("https://a.example").http(options).build();
        OAuthSession session = new OAuthSession(
                oauth, new TokenSet(ACCESS, REFRESH, time.instant(), null), newTokens -> order.add("stored"));
        TaskToHuman.builder().accessTokenSource(session).http(options).build().getMe();
        assertEquals(List.of("/.well-known/oauth-authorization-server", "/oauth/token", "stored", "/v1/me"), order);
        assertEquals("Bearer " + ACCESS + 1, fake.sent.get(2).headers().get("Authorization"));
    }

    @Test
    void whenStoringFailsTheTokensAreKeptAndStoredAgain() {
        FakeTransport fake = new FakeTransport(METADATA, tokens(1));
        List<Integer> calls = new ArrayList<>();
        OAuthSession session = new OAuthSession(
                OAuthClientTest.client(time, fake), new TokenSet(ACCESS, REFRESH, time.instant(), null), newTokens -> {
                    calls.add(1);
                    if (calls.size() == 1) {
                        throw new IllegalStateException("database down");
                    }
                });
        assertThrows(IllegalStateException.class, session::accessToken);
        assertEquals(ACCESS + 1, session.accessToken());
        assertEquals(ACCESS + 1, session.accessToken());
        assertEquals(2, calls.size());
        assertEquals(2, fake.sent.size(), "one refresh");
    }

    /** Runs the call on many threads at once, and answers the refresh only when all of them had time to ask. */
    private <T> List<Future<T>> together(CountDownLatch release, Callable<T> call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch ready = new CountDownLatch(THREADS);
        List<Future<T>> results = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            results.add(pool.submit(() -> {
                ready.countDown();
                ready.await();
                return call.call();
            }));
        }
        ready.await();
        Thread.sleep(100);
        release.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(20, TimeUnit.SECONDS));
        return results;
    }

    private static Reply when(CountDownLatch release, Reply reply) {
        return request -> {
            release.await();
            return reply.to(request);
        };
    }

    @Test
    void manyThreadsShareOneRefresh() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        OAuthSession session = session(Duration.ZERO, when(release, tokens(1)), tokens(2));
        for (Future<String> result : together(release, session::accessToken)) {
            assertEquals(ACCESS + 1, result.get());
        }
        assertEquals(2, transport.sent.size(), "metadata and one refresh");
        assertEquals(1, stored.size());
    }

    @Test
    void manyThreadsWithTheSameRefusedTokenShareOneRefresh() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        OAuthSession session = session(Duration.ofMinutes(10), when(release, tokens(1)), tokens(2));
        for (Future<String> result : together(release, () -> session.refreshAccessToken(ACCESS + 0))) {
            assertEquals(ACCESS + 1, result.get());
        }
        assertEquals(ACCESS + 1, session.refreshAccessToken(ACCESS + 0), "already replaced: no second refresh");
        assertEquals(2, transport.sent.size());
    }

    @Test
    void manyThreadsShareAFailedRefreshAndEachGetsItsOwnException() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        OAuthSession session = session(Duration.ZERO, when(release, oauthError(401, "invalid_client")));
        List<Throwable> errors = new ArrayList<>();
        for (Future<String> result : together(release, session::accessToken)) {
            errors.add(assertThrows(ExecutionException.class, result::get).getCause());
        }
        assertEquals(2, transport.sent.size());
        errors.forEach(error -> assertEquals("invalid_client", assertInstanceOf(OAuthException.class, error).code()));
        assertNotSame(errors.get(0), errors.get(1));
    }

    /** The server replaced the refresh token, but the caller is stopped before the answer is read. */
    @Test
    void anInterruptedCallerDoesNotLoseTheRotatedTokens() throws Exception {
        CountDownLatch rotated = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch saved = new CountDownLatch(1);
        FakeTransport fake = new FakeTransport(METADATA, request -> {
            rotated.countDown();
            release.await();
            return tokens(1).to(request);
        });
        OAuthSession session = new OAuthSession(
                OAuthClientTest.client(time, fake), new TokenSet(ACCESS, REFRESH, time.instant(), null), newTokens -> {
                    stored.add(newTokens);
                    saved.countDown();
                });
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Boolean> flags = new java.util.concurrent.CopyOnWriteArrayList<>();
        CountDownLatch stopped = new CountDownLatch(1);
        Future<String> caller = pool.submit(() -> {
            try {
                return session.accessToken();
            } catch (ApiConnectionException e) {
                flags.add(Thread.currentThread().isInterrupted() && e.getCause() instanceof InterruptedException);
                throw e;
            } finally {
                stopped.countDown();
            }
        });
        rotated.await();
        Future<String> other = pool.submit(session::accessToken);
        caller.cancel(true);
        stopped.await(); // While the server's answer is still on its way.
        assertEquals(List.of(true), flags);

        release.countDown();
        saved.await();
        assertEquals(List.of(REFRESH + 1), stored.stream().map(TokenSet::refreshToken).toList());
        assertEquals(ACCESS + 1, other.get(), "another caller of the same refresh is not disturbed");
        assertEquals(ACCESS + 1, session.accessToken());
        assertEquals(2, fake.sent.size(), "one refresh");
        pool.shutdown();
    }

    @Test
    void aCallerWithATimeLimitDoesNotLoseTheRotatedTokensEither() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        OAuthSession session = session(Duration.ZERO, when(release, tokens(1)));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<String> caller = pool.submit(session::accessToken);
        assertThrows(java.util.concurrent.TimeoutException.class, () -> caller.get(50, TimeUnit.MILLISECONDS));
        caller.cancel(true);
        pool.shutdown();
        assertTrue(pool.awaitTermination(20, TimeUnit.SECONDS));
        release.countDown();
        assertEquals(ACCESS + 1, session.accessToken());
        assertEquals(List.of(REFRESH + 1), stored.stream().map(TokenSet::refreshToken).toList());
        assertEquals(2, transport.sent.size());
    }

    @Test
    void anEndedConnectionStaysEnded() {
        OAuthSession session = session(Duration.ZERO, oauthError(400, "invalid_grant"));
        for (int i = 0; i < 3; i++) {
            assertThrows(SignInRequiredException.class, session::accessToken);
        }
        assertEquals(2, transport.sent.size(), "no retry storm");
        assertEquals(0, stored.size());
    }

    @Test
    void passingFailuresKeepTheTokens() {
        OAuthSession session = session(
                Duration.ZERO, oauthError(429, "temporarily_unavailable", "Retry-After", "2"), drop(), tokens(1));
        assertEquals(ACCESS + 1, session.accessToken());
        assertEquals(4, transport.sent.size());

        OAuthSession lost = session(Duration.ZERO, drop(), drop(), drop(), tokens(1));
        assertThrows(ApiConnectionException.class, lost::accessToken);
        assertEquals(REFRESH + 0, lost.tokens().refreshToken());
        assertEquals(ACCESS + 1, lost.accessToken());

        OAuthSession busy = session(Duration.ZERO, oauthError(429, "temporarily_unavailable", "Retry-After", "46"), tokens(1));
        assertEquals(Duration.ofSeconds(46), assertThrows(OAuthException.class, busy::accessToken).retryAfter());
        assertEquals(REFRESH + 0, busy.tokens().refreshToken());
        assertEquals(ACCESS + 1, busy.accessToken());
    }

    @Test
    void aRefusedTokenIsRenewedAndTheRequestSentOnceMore() {
        Reply refused = problem(401, "unauthorized", "WWW-Authenticate", "Bearer error=\"invalid_token\"");
        OAuthSession session = session(Duration.ofMinutes(10), tokens(1));
        FakeTransport api = new FakeTransport(refused, api("me").reply());
        TaskToHuman.builder().accessTokenSource(session).http(time.options(api).build()).build().getMe();
        assertEquals(
                List.of("Bearer " + ACCESS + 0, "Bearer " + ACCESS + 1),
                api.sent.stream().map(sent -> sent.headers().get("Authorization")).toList());
        assertEquals(1, stored.size());

        OAuthSession ended = session(Duration.ofMinutes(10), oauthError(400, "invalid_grant"));
        TaskToHuman client = TaskToHuman.builder().accessTokenSource(ended).http(time.options(new FakeTransport(refused)).build()).build();
        SignInRequiredException error = assertThrows(
                SignInRequiredException.class, () -> client.createTask(CreateTaskRequest.builder("t").build(), "k1"));
        assertEquals("k1", error.idempotencyKey());
    }
}
