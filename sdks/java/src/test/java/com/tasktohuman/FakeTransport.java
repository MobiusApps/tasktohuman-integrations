package com.tasktohuman;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Answers requests in order (the last answer serves any extra request) and records them. */
final class FakeTransport implements HttpTransport {
    /** An answer, or an exception to throw. */
    interface Reply {
        TransportResponse to(TransportRequest request) throws IOException, InterruptedException;
    }

    record Sent(String method, URI uri, Map<String, String> headers, String body, TransportRequest request) {
        String target() {
            return uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        }

        JsonNode json() {
            return Fixtures.json(body);
        }

        Map<String, String> form() {
            Map<String, String> form = new HashMap<>();
            for (String pair : body.split("&")) {
                String[] parts = pair.split("=", 2);
                form.put(parts[0], java.net.URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
            }
            return form;
        }
    }

    final List<Sent> sent = Collections.synchronizedList(new ArrayList<>());
    private final Reply[] replies;

    FakeTransport(Reply... replies) {
        this.replies = replies;
    }

    static Reply json(int status, JsonNode body, String... headers) {
        return raw(status, body.toString().getBytes(StandardCharsets.UTF_8), headers);
    }

    static Reply problem(int status, String code, String... headers) {
        return json(status, Fixtures.object("{'title':'Refused.','status':" + status + ",'code':'" + code + "'}"), headers);
    }

    static Reply text(int status, String body, String... headers) {
        return raw(status, body.getBytes(StandardCharsets.UTF_8), headers);
    }

    static Reply raw(int status, byte[] body, String... headers) {
        Map<String, List<String>> map = new HashMap<>();
        for (int i = 0; i < headers.length; i += 2) {
            map.put(headers[i], List.of(headers[i + 1]));
        }
        return request -> new TransportResponse(status, map, body);
    }

    static Reply drop() {
        return request -> {
            throw new IOException("connection reset");
        };
    }

    @Override
    public TransportResponse send(TransportRequest request) throws IOException, InterruptedException {
        String body = request.body() == null
                ? ""
                : new String(request.body().toBytes(), StandardCharsets.UTF_8);
        int index;
        synchronized (sent) {
            index = sent.size();
            sent.add(new Sent(request.method(), request.uri(), request.headers(), body, request));
        }
        return replies[Math.min(index, replies.length - 1)].to(request);
    }

    List<String> targets() {
        return sent.stream().map(Sent::target).toList();
    }
}
