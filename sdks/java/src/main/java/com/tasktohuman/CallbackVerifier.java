package com.tasktohuman;

import com.tasktohuman.SignatureVerificationException.Reason;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Checks that a callback really comes from TaskToHuman before you act on it: the HMAC-SHA256 of {@code t}, a dot and the
 * raw body, keyed with your signing secret, must equal a {@code v1} of the TTH-Signature header, and {@code t} must be
 * recent. Build one and use it from any thread.
 *
 * <p>Afterwards: skip a TTH-Event-Id you already handled, and act only when {@code decision().automatic()} is false.
 */
public final class CallbackVerifier {
    /** How far a callback's time may be from yours: 5 minutes. */
    public static final Duration DEFAULT_TOLERANCE = Duration.ofMinutes(5);

    private static final String HEADER = "TTH-Signature";
    private static final Pattern HEX64 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern SECONDS = Pattern.compile("[0-9]{1,15}");

    private final List<String> secrets;
    private final Duration tolerance;
    private final Clock clock;

    /**
     * A verifier with the default tolerance.
     *
     * @param secrets the workspace's signing secret ({@code whsec_…}), or several while you deploy a rotated one
     */
    public CallbackVerifier(String... secrets) {
        this(secrets == null ? List.of() : java.util.Arrays.asList(secrets), DEFAULT_TOLERANCE, Clock.systemUTC());
    }

    /**
     * A verifier with your own tolerance and clock.
     *
     * @param secrets the signing secrets, any of which may match; an empty one is refused, because an HMAC keyed with
     *     nothing would accept forgeries
     * @param tolerance how far a callback's time may be from yours
     * @param clock the clock
     */
    public CallbackVerifier(List<String> secrets, Duration tolerance, Clock clock) {
        if (secrets == null || secrets.isEmpty() || secrets.stream().anyMatch(s -> s == null || s.isEmpty())) {
            throw new IllegalArgumentException("CallbackVerifier: give at least one secret, none of them empty.");
        }
        if (tolerance.isNegative()) {
            throw new IllegalArgumentException("CallbackVerifier: tolerance must be >= 0.");
        }
        this.secrets = List.copyOf(secrets);
        this.tolerance = tolerance;
        this.clock = java.util.Objects.requireNonNull(clock, "clock");
    }

    /**
     * Checks a callback and returns its body.
     *
     * @param rawBody the request body exactly as it arrived, before any JSON parsing
     * @param signature the TTH-Signature header; null when there was none
     * @return the finished task
     * @throws SignatureVerificationException when the callback must be refused (answer 400)
     */
    public CallbackTask verify(byte[] rawBody, String signature) {
        Signature parsed = parse(signature);
        Duration age = Duration.between(Instant.ofEpochSecond(parsed.time()), clock.instant()).abs();
        if (age.compareTo(tolerance) > 0) {
            throw new SignatureVerificationException(Reason.TIMESTAMP_OUT_OF_TOLERANCE);
        }

        boolean matched = false;
        for (String secret : secrets) {
            byte[] expected = hmac(secret, parsed.timeText(), rawBody);
            for (byte[] candidate : parsed.values()) {
                // Constant time, and no stop at the first match: the time taken does not tell which one it was.
                matched |= MessageDigest.isEqual(expected, candidate);
            }
        }
        if (!matched) {
            throw new SignatureVerificationException(Reason.NO_MATCHING_SIGNATURE);
        }
        return Json.read(new TransportResponse(200, Map.of(), rawBody), CallbackTask.class);
    }

    /**
     * Checks a callback, reading the signature from the request's headers.
     *
     * @param rawBody the request body exactly as it arrived
     * @param headers the request's headers, with names in any case
     * @return the finished task
     * @throws SignatureVerificationException when the callback must be refused (answer 400)
     */
    public CallbackTask verify(byte[] rawBody, Map<String, List<String>> headers) {
        List<String> values = headers.entrySet().stream()
                .filter(header -> HEADER.equalsIgnoreCase(header.getKey()))
                .flatMap(header -> header.getValue().stream())
                .toList();
        if (values.size() > 1) {
            throw new SignatureVerificationException(Reason.MALFORMED_HEADER);
        }
        return verify(rawBody, values.isEmpty() ? null : values.get(0));
    }

    private record Signature(String timeText, List<byte[]> values) {
        long time() {
            return Long.parseLong(timeText);
        }
    }

    /** {@code t=<digits>,v1=<64 hex>[,v1=…]}; spaces around each part are ignored, unknown keys skipped. */
    private static Signature parse(String header) {
        if (header == null || header.isBlank()) {
            throw new SignatureVerificationException(Reason.MISSING_HEADER);
        }
        String time = null;
        boolean malformed = false;
        List<byte[]> values = new ArrayList<>();
        for (String part : header.split(",")) {
            String[] pair = part.trim().split("=", 2);
            String value = pair.length == 2 ? pair[1] : "";
            if (pair[0].equals("t")) {
                malformed |= time != null || !SECONDS.matcher(value).matches();
                time = value;
            } else if (pair[0].equals("v1")) {
                if (HEX64.matcher(value).matches()) {
                    values.add(HexFormat.of().parseHex(value));
                } else {
                    malformed = true;
                }
            }
        }
        if (malformed || time == null || values.isEmpty()) {
            throw new SignatureVerificationException(Reason.MALFORMED_HEADER);
        }
        return new Signature(time, values);
    }

    private static byte[] hmac(String secret, String time, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((time + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(body);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("This Java runtime has no HmacSHA256.", e);
        }
    }
}
