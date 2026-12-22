package com.tasktohuman;

import java.net.URI;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One HTTP request, ready to send. {@code toString} leaves out the headers, the query and the body, which can hold
 * credentials.
 *
 * @param method {@code GET} or {@code POST}
 * @param uri the full URL
 * @param headers every header to send, {@code Content-Type} included; {@code Content-Length} is the transport's to set
 * @param body the body, or null for none
 * @param timeout the time this one request may take, from start to the last byte of the answer
 */
public record TransportRequest(
        String method, URI uri, Map<String, String> headers, RequestBody body, Duration timeout) {
    /** Copies the headers. */
    public TransportRequest {
        headers = Collections.unmodifiableMap(new LinkedHashMap<>(headers));
    }

    @Override
    public String toString() {
        return "TransportRequest[" + method + " " + uri.getScheme() + "://" + uri.getRawAuthority()
                + uri.getRawPath() + "]";
    }
}
