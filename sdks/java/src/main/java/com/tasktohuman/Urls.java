package com.tasktohuman;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** URL checks and form encoding. */
final class Urls {
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");

    private Urls() {}

    /** An https URL (http only for this computer) without credentials, query or fragment; trailing slashes removed. */
    static String base(String what, String value) {
        URI uri = secure(what, value);
        if (uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException(what + " must not contain credentials, a query or a fragment.");
        }
        return value.replaceAll("/+$", "");
    }

    /** Checks that a URL uses https, or http on this computer. */
    static URI secure(String what, String value) {
        URI uri;
        try {
            uri = new URI(value == null ? "" : value);
        } catch (URISyntaxException e) {
            // Without the cause: it quotes the URL, which may hold credentials.
            throw new IllegalArgumentException(what + " is not a valid URL.");
        }
        if (uri.getHost() == null) {
            throw new IllegalArgumentException(what + " is not a valid URL.");
        }
        String host = uri.getHost();
        boolean local = LOOPBACK.contains(host) || host.endsWith(".localhost");
        if (!"https".equalsIgnoreCase(uri.getScheme()) && !("http".equalsIgnoreCase(uri.getScheme()) && local)) {
            throw new IllegalArgumentException(what + " must use https (plain http only for localhost).");
        }
        return uri;
    }

    /** Same scheme, host and port. */
    static boolean sameOrigin(URI a, URI b) {
        return a.getScheme().equalsIgnoreCase(b.getScheme())
                && a.getHost().equalsIgnoreCase(b.getHost())
                && port(a) == port(b);
    }

    private static int port(URI uri) {
        return uri.getPort() >= 0 ? uri.getPort() : uri.getScheme().equalsIgnoreCase("https") ? 443 : 80;
    }

    /** name=value pairs, encoded as a query string or a form; null values are left out. */
    static String encode(Map<String, ?> values) {
        return values.entrySet().stream()
                .filter(entry -> entry.getValue() != null)
                .map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue().toString()))
                .collect(Collectors.joining("&"));
    }

    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }
}
