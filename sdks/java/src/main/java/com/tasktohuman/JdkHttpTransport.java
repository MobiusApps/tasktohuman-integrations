package com.tasktohuman;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** The default transport, on the JDK's {@link HttpClient}. Wrap it to add your own behaviour around each request. */
public final class JdkHttpTransport implements HttpTransport {
    private final HttpClient client;

    /** Created on first use. */
    private static final class Shared {
        static final JdkHttpTransport INSTANCE = new JdkHttpTransport();
    }

    /** One for every client without its own: Java 17 cannot close an HttpClient, and each one has a thread. */
    static JdkHttpTransport shared() {
        return Shared.INSTANCE;
    }

    /** Uses a new client with the JDK's default settings. It has a thread of its own, so create few and share them. */
    public JdkHttpTransport() {
        this(HttpClient.newHttpClient());
    }

    /**
     * Uses your client: its executor, proxy, SSL context, connect timeout and HTTP version.
     *
     * @param client the client; it must not follow redirects (the JDK's default)
     */
    public JdkHttpTransport(HttpClient client) {
        if (client.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException(
                    "JdkHttpTransport: the HttpClient must not follow redirects (Redirect.NEVER): "
                            + "a redirect could send your credentials to another host.");
        }
        this.client = client;
    }

    @Override
    public TransportResponse send(TransportRequest request) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(request.uri())
                .timeout(request.timeout())
                .method(request.method(), publisher(request.body()));
        request.headers().forEach(builder::setHeader);

        // HttpRequest.timeout stops counting when the headers arrive; waiting on the future also bounds the body.
        CompletableFuture<HttpResponse<byte[]>> answer =
                client.sendAsync(builder.build(), BodyHandlers.ofByteArray());
        try {
            HttpResponse<byte[]> response = answer.get(request.timeout().toMillis(), TimeUnit.MILLISECONDS);
            return new TransportResponse(response.statusCode(), response.headers().map(), response.body());
        } catch (TimeoutException e) {
            throw new HttpTimeoutException("request timed out");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException cause) {
                throw cause;
            }
            throw new IOException("The request failed.", e.getCause());
        } finally {
            answer.cancel(true); // Does nothing once the answer is complete.
        }
    }

    private static BodyPublisher publisher(RequestBody body) throws IOException {
        long length = body == null ? 0 : body.contentLength();
        if (length == 0) {
            return BodyPublishers.noBody();
        }
        return BodyPublishers.fromPublisher(BodyPublishers.ofInputStream(() -> open(body)), length);
    }

    private static InputStream open(RequestBody body) {
        try {
            return body.openStream();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
