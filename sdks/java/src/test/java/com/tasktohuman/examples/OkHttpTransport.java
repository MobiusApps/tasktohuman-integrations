package com.tasktohuman.examples;

import com.tasktohuman.HttpTransport;
import com.tasktohuman.RequestBody;
import com.tasktohuman.TransportRequest;
import com.tasktohuman.TransportResponse;
import java.io.IOException;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okio.BufferedSink;
import okio.Okio;
import okio.Source;

// README
/** Sends every request with OkHttp. */
public final class OkHttpTransport implements HttpTransport {
    private final OkHttpClient client;

    public OkHttpTransport(OkHttpClient client) {
        // The SDK refuses redirects and does its own retries; share the pool and the dispatcher of your client.
        this.client = client.newBuilder().followRedirects(false).retryOnConnectionFailure(false).build();
    }

    @Override
    public TransportResponse send(TransportRequest request) throws IOException {
        Request.Builder builder = new Request.Builder().url(request.uri().toString());
        request.headers().forEach(builder::header);
        builder.method(request.method(), request.method().equals("GET") ? null : body(request.body()));

        var call = client.newCall(builder.build());
        call.timeout().timeout(request.timeout().toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
        try (Response response = call.execute()) {
            return new TransportResponse(response.code(), response.headers().toMultimap(), response.body().bytes());
        }
    }

    private static okhttp3.RequestBody body(RequestBody body) {
        if (body == null) {
            return okhttp3.RequestBody.create(new byte[0]);
        }
        return new okhttp3.RequestBody() {
            @Override
            public okhttp3.MediaType contentType() {
                return null; // Already in the request's headers.
            }

            @Override
            public long contentLength() throws IOException {
                return body.contentLength();
            }

            @Override
            public void writeTo(BufferedSink sink) throws IOException {
                try (Source source = Okio.source(body.openStream())) {
                    sink.writeAll(source);
                }
            }
        };
    }
}
// README end
