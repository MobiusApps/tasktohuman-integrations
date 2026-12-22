package com.tasktohuman;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The default transport against a real HTTP server on this computer. */
@Timeout(30)
class JdkHttpTransportTest {
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final CountDownLatch end = new CountDownLatch(1);
    private HttpServer server;

    private TaskToHumanBuilder start(HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(pool);
        server.createContext("/", handler);
        server.start();
        return TaskToHuman.builder().apiKey(FakeTime.API_KEY).baseUrl("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stop() {
        end.countDown();
        server.stop(0);
        pool.shutdownNow();
    }

    private static void answer(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @Test
    void sendsBodiesAndReadsAnswers(@TempDir Path folder) throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        TaskToHuman client = start(exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            seen.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " " + body.length + " "
                    + exchange.getRequestHeaders().getFirst("Content-Length") + " "
                    + exchange.getRequestHeaders().getFirst("User-Agent"));
            boolean upload = exchange.getRequestURI().getPath().endsWith("attachments");
            answer(exchange, 200, Fixtures.api(upload ? "upload-file" : "create").body().toString());
        }).build();
        client.createTask(CreateTaskRequest.builder("t").title("\u20ac").build());
        Path file = Files.write(folder.resolve("big.pdf"), new byte[300_000]);
        client.uploadAttachment(FileUpload.of(file));
        client.cancelTask(Fixtures.TASK_ID);

        String agent = " tasktohuman-java/" + Version.VERSION;
        assertEquals("POST /v1/tasks 31 31" + agent, seen.get(0));
        String[] upload = seen.get(1).split(" ");
        assertEquals(upload[2], upload[3]);
        assertTrue(Integer.parseInt(upload[2]) > 300_000);
        assertEquals("POST /v1/tasks/" + Fixtures.TASK_ID + "/cancel 0 0" + agent, seen.get(2));
    }

    @Test
    void usesTheCallersHttpClient() throws Exception {
        AtomicInteger used = new AtomicInteger();
        HttpClient mine = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .executor(task -> {
                    used.incrementAndGet();
                    pool.execute(task);
                })
                .build();
        TaskToHumanBuilder builder = start(exchange -> answer(exchange, 200, Fixtures.api("me").body().toString()));
        assertEquals("live", builder.http(HttpOptions.builder().httpClient(mine).build()).build().getMe().key().mode());
        assertTrue(used.get() > 0);
        assertThrows(
                IllegalArgumentException.class,
                () -> HttpOptions.builder().httpClient(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()));
    }

    @Test
    void clientsWithoutTheirOwnShareOneConnection() throws Exception {
        start(exchange -> answer(exchange, 200, ""));
        assertSame(HttpOptions.defaults().transport, HttpOptions.builder().maxRetries(0).build().transport);
        HttpOptions mine = HttpOptions.builder().httpClient(HttpClient.newHttpClient()).build();
        assertNotSame(HttpOptions.defaults().transport, mine.transport);
    }

    private void timesOut(HttpHandler handler) throws IOException {
        TaskToHuman client = start(handler)
                .http(HttpOptions.builder().timeout(Duration.ofMillis(300)).maxRetries(0).build())
                .build();
        ApiConnectionException error = assertThrows(ApiConnectionException.class, client::getMe);
        assertEquals("The API did not answer within 300 ms.", error.getMessage());
        assertInstanceOf(HttpTimeoutException.class, error.getCause());
    }

    private void untilTheEnd() {
        try {
            end.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void anAnswerThatNeverComesTimesOut() throws Exception {
        timesOut(exchange -> untilTheEnd());
    }

    @Test
    void aBodyThatNeverEndsTimesOutToo() throws Exception {
        timesOut(exchange -> {
            exchange.sendResponseHeaders(200, 100);
            exchange.getResponseBody().write('{');
            exchange.getResponseBody().flush();
            untilTheEnd();
        });
    }

    @Test
    void aDroppedConnectionAndARedirect() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        TaskToHumanBuilder builder = start(exchange -> {
            if (requests.incrementAndGet() == 1) {
                exchange.close();
            } else {
                exchange.getResponseHeaders().add("Location", "/elsewhere");
                answer(exchange, 302, "");
            }
        });
        TaskToHuman client = builder.http(HttpOptions.builder().maxRetries(0).build()).build();
        assertThrows(ApiConnectionException.class, () -> client.cancelTask(Fixtures.TASK_ID));
        ApiConnectionException redirect = assertThrows(ApiConnectionException.class, client::getMe);
        assertTrue(redirect.getMessage().contains("302"));
    }

    @Test
    void anInterruptStopsARequest() throws Exception {
        CountDownLatch asked = new CountDownLatch(1);
        TaskToHuman client = start(exchange -> {
            asked.countDown();
            untilTheEnd();
        }).build();
        Thread caller = Thread.currentThread();
        pool.execute(() -> {
            try {
                asked.await();
                caller.interrupt();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        ApiConnectionException error = assertThrows(ApiConnectionException.class, client::getMe);
        assertInstanceOf(InterruptedException.class, error.getCause());
        assertTrue(Thread.interrupted());
    }
}
