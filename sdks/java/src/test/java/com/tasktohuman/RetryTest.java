package com.tasktohuman;

import static com.tasktohuman.FakeTransport.drop;
import static com.tasktohuman.FakeTransport.problem;
import static com.tasktohuman.FakeTransport.text;
import static com.tasktohuman.Fixtures.TASK_ID;
import static com.tasktohuman.Fixtures.api;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tasktohuman.FakeTransport.Reply;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Which failures are sent again, and how long the SDK waits. */
class RetryTest {
    private final FakeTime time = new FakeTime();
    private final Reply ok = api("get").reply();

    private List<Long> sleeps() {
        return time.sleeps.stream().map(Duration::toMillis).toList();
    }

    @ParameterizedTest
    @ValueSource(ints = {429, 500, 502, 503, 504})
    void theseStatusesAreRetriedWithBackoff(int status) {
        FakeTransport transport = new FakeTransport(problem(status, "x"), problem(status, "x"), ok);
        assertEquals(TASK_ID, time.client(transport).getTask(TASK_ID).id());
        assertEquals(List.of(500L, 1000L), sleeps());
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 402, 403, 404, 409, 410, 413, 422, 501})
    void theseAreNot(int status) {
        FakeTransport transport = new FakeTransport(problem(status, "x"));
        assertThrows(ApiException.class, () -> time.client(transport).getTask(TASK_ID));
        assertEquals(1, transport.sent.size());
    }

    @Test
    void retryAfterIsWaitedFor() {
        FakeTransport transport = new FakeTransport(problem(429, "x", "retry-after", "7"), problem(503, "x", "Retry-After", "60"), ok);
        time.client(transport).getTask(TASK_ID);
        assertEquals(List.of(7000L, 60000L), sleeps());
    }

    @Test
    void aLongRetryAfterIsThrownAtOnce() {
        FakeTransport transport = new FakeTransport(problem(429, "rate_limited", "Retry-After", "61"));
        RateLimitException error = assertThrows(RateLimitException.class, () -> time.client(transport).getTask(TASK_ID));
        assertEquals(Duration.ofSeconds(61), error.retryAfter());
        assertEquals(1, transport.sent.size());
    }

    @Test
    void aRetryAfterThatIsNotSecondsFallsBackToTheBackoff() {
        time.client(new FakeTransport(problem(429, "x", "Retry-After", "Wed, 21 Oct 2015 07:28:00 GMT"), ok)).getTask(TASK_ID);
        assertEquals(List.of(500L), sleeps());
    }

    @Test
    void failuresThatLastEndAfterTwoRetries() {
        FakeTransport limited = new FakeTransport(problem(429, "rate_limited", "Retry-After", "0"));
        assertThrows(RateLimitException.class, () -> time.client(limited).getTask(TASK_ID));
        assertEquals(3, limited.sent.size());
        FakeTransport dropped = new FakeTransport(drop());
        ApiConnectionException error = assertThrows(ApiConnectionException.class, () -> time.client(dropped).getTask(TASK_ID));
        assertEquals("connection reset", error.getCause().getMessage());
        assertEquals(3, dropped.sent.size());
    }

    @Test
    void retriesCanBeTurnedOff() {
        FakeTransport transport = new FakeTransport(problem(503, "x"), drop());
        TaskToHuman client = TaskToHuman.builder().apiKey("k").http(time.options(transport).maxRetries(0).build()).build();
        assertThrows(ServerException.class, () -> client.getTask(TASK_ID));
        assertThrows(ApiConnectionException.class, () -> client.getTask(TASK_ID));
        assertEquals(2, transport.sent.size());
        assertEquals(List.of(), sleeps());
        assertThrows(IllegalArgumentException.class, () -> HttpOptions.builder().maxRetries(-1));
        assertThrows(IllegalArgumentException.class, () -> HttpOptions.builder().timeout(Duration.ZERO));
    }

    @Test
    void createTaskKeepsItsKeyAndBodyAcrossRetries() {
        FakeTransport transport = new FakeTransport(problem(503, "x"), drop(), api("create").reply());
        time.client(transport).createTask(CreateTaskRequest.builder("t").title("x").build());
        assertEquals(3, transport.sent.size());
        assertEquals(1, transport.sent.stream().map(s -> s.headers().get("Idempotency-Key") + s.body()).collect(Collectors.toSet()).size());
    }

    @Test
    void cancelTaskIsRetriedOnlyOn429() {
        for (Reply reply : List.of(problem(503, "x"), drop())) {
            FakeTransport transport = new FakeTransport(reply);
            assertThrows(TaskToHumanException.class, () -> time.client(transport).cancelTask(TASK_ID));
            assertEquals(1, transport.sent.size());
        }
        FakeTransport limited = new FakeTransport(problem(429, "x"), api("cancel").reply());
        time.client(limited).cancelTask(TASK_ID);
        assertEquals(2, limited.sent.size());
    }

    @Test
    void aRedirectIsRefused() {
        FakeTransport transport = new FakeTransport(text(302, "", "Location", "https://elsewhere.example/steal"));
        ApiConnectionException error = assertThrows(ApiConnectionException.class, () -> time.client(transport).getTask(TASK_ID));
        assertTrue(error.getMessage().contains("redirect (302)"));
        assertEquals(1, transport.sent.size());
    }

    @Test
    void timeoutsOfAnyTransportAreNamed() {
        for (java.io.IOException cause : List.of(new HttpTimeoutException("x"), new SocketTimeoutException("x"))) {
            FakeTransport transport = new FakeTransport(request -> {
                assertEquals(Duration.ofSeconds(3), request.timeout());
                throw cause;
            });
            TaskToHuman client = TaskToHuman.builder().apiKey("k")
                    .http(time.options(transport).timeout(Duration.ofSeconds(3)).build()).build();
            ApiConnectionException error = assertThrows(ApiConnectionException.class, () -> client.getTask(TASK_ID));
            assertEquals("The API did not answer within 3000 ms.", error.getMessage());
            assertEquals(3, transport.sent.size());
        }
    }

    @Test
    void aRuntimeExceptionOfTheTransportIsNeitherRetriedNorWrapped() {
        IllegalStateException open = new IllegalStateException("circuit open");
        FakeTransport transport = new FakeTransport(request -> {
            throw open;
        });
        assertSame(open, assertThrows(IllegalStateException.class, () -> time.client(transport).getTask(TASK_ID)));
        assertEquals(1, transport.sent.size());
    }

    @Test
    void anInterruptStopsTheWaitBetweenRetries() {
        FakeTransport transport = new FakeTransport(problem(503, "x"));
        TaskToHuman client = TaskToHuman.builder().apiKey("k").http(HttpOptions.builder().transport(transport).build()).build();
        Thread.currentThread().interrupt();
        ApiConnectionException error = assertThrows(ApiConnectionException.class, () -> client.getTask(TASK_ID));
        assertInstanceOf(InterruptedException.class, error.getCause());
        assertTrue(Thread.interrupted(), "the interrupt flag is set again");
        assertEquals(1, transport.sent.size());
    }
}
