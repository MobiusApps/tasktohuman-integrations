package com.tasktohuman.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import com.tasktohuman.ApiConnectionException;
import com.tasktohuman.CreateTaskRequest;
import com.tasktohuman.FileUpload;
import com.tasktohuman.HttpOptions;
import com.tasktohuman.HttpTransport;
import com.tasktohuman.OAuthClient;
import com.tasktohuman.ServerException;
import com.tasktohuman.TaskToHuman;
import com.tasktohuman.TaskToHumanBuilder;
import com.tasktohuman.TransportResponse;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.Test;

/** The README's examples work, using only the public API. */
class ExamplesTest {
    @Test
    void anOpenCircuitStopsTheMainClientAndTheOAuthClient() {
        AtomicInteger sent = new AtomicInteger();
        HttpTransport down = request -> {
            sent.incrementAndGet();
            return new TransportResponse(503, Map.of(), null);
        };
        CircuitBreaker breaker = CircuitBreaker.of("test", CircuitBreakerConfig.custom()
                .slidingWindowSize(4)
                .minimumNumberOfCalls(4)
                .recordResult(answer -> answer instanceof TransportResponse response && response.status() >= 500)
                .build());
        HttpOptions http = HttpOptions.builder().transport(new CircuitBreakerTransport(down, breaker)).sleeper(time -> {}).build();
        TaskToHuman client = TaskToHuman.builder().apiKey("k").http(http).build();
        assertThrows(ServerException.class, client::getMe);
        assertThrows(CallNotPermittedException.class, client::getMe);
        assertEquals(4, sent.get(), "the SDK's retry stops when the circuit opens");
        OAuthClient oauth = OAuthClient.builder().clientId("c").redirectUri("https://a.example").http(http).build();
        assertThrows(CallNotPermittedException.class, oauth::createAuthorization);
        assertEquals(4, sent.get());
    }

    @Test
    void theOwnClientExampleBuilds() {
        assertNotNull(OwnHttpClient.build("k"));
    }

    @Test
    void okHttpWorksAsATransport() throws Exception {
        CopyOnWriteArrayList<String> seen = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            int length = exchange.getRequestBody().readAllBytes().length;
            String type = exchange.getRequestHeaders().getFirst("Content-Type");
            seen.add(exchange.getRequestURI().getPath() + " " + (length > 0) + " " + (type == null ? null : type.split(";")[0]));
            byte[] answer = "{\"id\":\"01a1e3a7-6489-7106-aa3a-c976287f9999\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            if (exchange.getRequestURI().getPath().equals("/v1/entitlements")) {
                try {
                    Thread.sleep(700);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        try {
            TaskToHumanBuilder builder = TaskToHuman.builder().apiKey("k").baseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            TaskToHuman client = builder.http(HttpOptions.builder()
                            .transport(new OkHttpTransport(new OkHttpClient()))
                            .timeout(Duration.ofMillis(300)).maxRetries(0).build())
                    .build();
            String id = client.createTask(CreateTaskRequest.builder("t").file(FileUpload.of("a.txt", new byte[] {1})).build()).id();
            client.cancelTask(id);
            client.getTask(id);
            assertEquals(
                    java.util.List.of("/v1/attachments true multipart/form-data", "/v1/tasks true application/json",
                            "/v1/tasks/" + id + "/cancel false null", "/v1/tasks/" + id + " false null"),
                    seen);
            assertThrows(ApiConnectionException.class, client::getEntitlements);
        } finally {
            server.stop(0);
        }
    }
}
