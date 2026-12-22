package com.tasktohuman;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One HTTP answer, read to the end. {@code toString} shows only the status.
 *
 * @param status the HTTP status
 * @param headers the headers, found whatever their case
 * @param body the body; empty when there is none
 */
public record TransportResponse(int status, Map<String, List<String>> headers, byte[] body) {
    /** Copies the headers into a map that ignores case. */
    public TransportResponse {
        Map<String, List<String>> copy = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        copy.putAll(headers);
        headers = Collections.unmodifiableMap(copy);
        body = body == null ? new byte[0] : body;
    }

    /**
     * The first value of a header.
     *
     * @param name the header's name, in any case
     * @return the value, or null
     */
    public String header(String name) {
        List<String> values = headers.get(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    @Override
    public String toString() {
        return "TransportResponse[" + status + "]";
    }
}
