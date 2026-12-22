package com.tasktohuman;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tasktohuman.SignatureVerificationException.Reason;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/** The shared test vectors, the same the server's signer is tested with. */
class CallbackVerifierTest {
    private static final JsonNode VECTORS = Fixtures.repo("fixtures/callback-signature.json");
    private static final String SECRET = VECTORS.get("secret").textValue();
    private static final String PREVIOUS = VECTORS.get("previous_secret").textValue();
    private static final long T = VECTORS.get("t").longValue();
    private static final String BODY = VECTORS.get("body").textValue();
    private static final String HEADER = VECTORS.get("header").textValue();
    private static final String ROTATION = VECTORS.get("header_rotation").textValue();

    private static CallbackVerifier at(long seconds, String... secrets) {
        return new CallbackVerifier(
                List.of(secrets), CallbackVerifier.DEFAULT_TOLERANCE, Clock.fixed(Instant.ofEpochSecond(seconds), ZoneOffset.UTC));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static CallbackTask verifySigned(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(bytes(SECRET), "HmacSHA256"));
        return at(T, SECRET).verify(bytes(body), "t=" + T + ",v1=" + HexFormat.of().formatHex(mac.doFinal(bytes(T + "." + body))));
    }

    private static void refused(Reason reason, CallbackVerifier verifier, String body, String header) {
        assertEquals(reason, assertThrows(SignatureVerificationException.class, () -> verifier.verify(bytes(body), header)).reason());
    }

    @Test
    void acceptsTheVectorAndReturnsTheTask() {
        CallbackTask task = at(T, SECRET).verify(bytes(BODY), HEADER);
        assertEquals("01a1e3a7-6489-7106-aa3a-c976287f9999", task.id());
        assertEquals("Ana", task.decision().by().name());
        assertEquals("Refund \u20ac249 to order #4821?", task.title());
        assertEquals(Task.HIGH, task.urgency());
        assertEquals(List.of("refunds"), task.tags());
        assertEquals("Refunds over 200", task.routing().rule().name());
        assertNull(task.quorum());
    }

    @Test
    void acceptsRotationSpacesUnknownKeysAndTheEdgeOfTheTolerance() {
        at(T, SECRET).verify(bytes(BODY), ROTATION);
        at(T, PREVIOUS).verify(bytes(BODY), ROTATION);
        at(T, "whsec_" + "new_not_deployed_yet", SECRET).verify(bytes(BODY), HEADER);
        at(T, SECRET).verify(bytes(BODY), HEADER.replace(",", " , ") + ",v2=abc");
        at(T + 300, SECRET).verify(bytes(BODY), HEADER);
        at(T - 300, SECRET).verify(bytes(BODY), HEADER);
    }

    @Test
    void readsTheHeaderInAnyCase() {
        at(T, SECRET).verify(bytes(BODY), Map.of("tth-signature", List.of(HEADER), "Other", List.of("x")));
        at(T, SECRET).verify(bytes(BODY), Map.of("TTH-Signature", List.of(HEADER)));
        for (Map.Entry<Reason, Map<String, List<String>>> bad : Map.of(
                        Reason.MISSING_HEADER, Map.<String, List<String>>of(),
                        Reason.MALFORMED_HEADER, Map.of("TTH-Signature", List.of(HEADER, HEADER))).entrySet()) {
            assertEquals(
                    bad.getKey(),
                    assertThrows(SignatureVerificationException.class, () -> at(T, SECRET).verify(bytes(BODY), bad.getValue())).reason());
        }
    }

    @Test
    void readsOlderBodiesAndConsensusSteps() throws Exception {
        ObjectNode body = (ObjectNode) Fixtures.json(BODY);
        body.set("quorum", Fixtures.object("{'needed':2,'approvals':2,'rejections':0,'outcome':'met','answers':[]}"));
        body.set("routing", Fixtures.object("{'rule':null}"));
        CallbackTask task = verifySigned(body.toString());
        assertEquals("met", task.quorum().outcome());
        assertNull(task.routing().rule());
        body.remove(List.of("urgency", "tags", "routing", "quorum"));
        CallbackTask older = verifySigned(body.toString());
        assertEquals(Task.NORMAL, older.urgency());
        assertEquals(List.of(), older.tags());
        assertNull(older.routing());
    }

    @Test
    void refusesWhatWasNotSignedOrIsTooOld() {
        refused(Reason.NO_MATCHING_SIGNATURE, at(T, SECRET), BODY.replace("approved", "rejected"), HEADER);
        refused(Reason.NO_MATCHING_SIGNATURE, at(T, "whsec_wrong"), BODY, HEADER);
        refused(Reason.TIMESTAMP_OUT_OF_TOLERANCE, at(T + 301, SECRET), BODY, HEADER);
        refused(Reason.TIMESTAMP_OUT_OF_TOLERANCE, at(T - 301, SECRET), BODY, HEADER);
        refused(Reason.MISSING_HEADER, at(T, SECRET), BODY, null);
        refused(Reason.MISSING_HEADER, at(T, SECRET), BODY, " ");
        String v1 = HEADER.split("v1=")[1];
        for (String header : List.of("v1=" + v1, "t=" + T, "t=" + T + ",t=" + T + ",v1=" + v1, "t=abc,v1=" + v1,
                "t=" + T + ",v1=" + v1.toUpperCase(java.util.Locale.ROOT), "t=" + T + ",v1=" + v1.substring(1), "t=" + T + ",v1=" + v1 + "0",
                "t=" + T + ",v1=", "t=9999999999999999,v1=" + v1, "garbage")) {
            refused(Reason.MALFORMED_HEADER, at(T, SECRET), BODY, header);
        }
        refused(Reason.TIMESTAMP_OUT_OF_TOLERANCE, at(T, SECRET), BODY, "t=999999999999999,v1=" + v1);
    }

    @Test
    void aMissingSecretIsAnErrorNeverAPass() {
        assertThrows(IllegalArgumentException.class, () -> new CallbackVerifier());
        assertThrows(IllegalArgumentException.class, () -> new CallbackVerifier((String[]) null));
        assertThrows(IllegalArgumentException.class, () -> new CallbackVerifier((String) null));
        assertThrows(IllegalArgumentException.class, () -> new CallbackVerifier(SECRET, ""));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CallbackVerifier(List.of(SECRET), Duration.ofSeconds(-1), Clock.systemUTC()));
    }
}
