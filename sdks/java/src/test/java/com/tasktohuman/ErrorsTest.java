package com.tasktohuman;

import static com.tasktohuman.FakeTransport.json;
import static com.tasktohuman.FakeTransport.problem;
import static com.tasktohuman.FakeTransport.text;
import static com.tasktohuman.Fixtures.TASK_ID;
import static com.tasktohuman.Fixtures.api;
import static com.tasktohuman.Fixtures.object;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Which exception each answer becomes. */
class ErrorsTest {
    private final FakeTime time = new FakeTime();

    private ApiException failure(FakeTransport.Reply reply) {
        FakeTransport transport = new FakeTransport(reply);
        TaskToHuman client = TaskToHuman.builder()
                .apiKey(FakeTime.API_KEY)
                .http(time.options(transport).maxRetries(0).build())
                .build();
        ApiException error = assertThrows(
                ApiException.class, () -> client.createTask(CreateTaskRequest.builder("t").build(), "refund-1"));
        assertEquals("refund-1", error.idempotencyKey());
        assertEquals(1, transport.sent.size());
        return error;
    }

    @ParameterizedTest
    @CsvSource({
        "400, validation_failed, ValidationException",
        "413, attachment_too_large, ValidationException",
        "401, unauthorized, AuthenticationException",
        "402, task_limit_reached, LimitReachedException",
        "402, not_enough_credits, NotEnoughCreditsException",
        "403, feature_not_in_plan, PermissionDeniedException",
        "404, not_found, NotFoundException",
        "409, idempotency_conflict, ConflictException",
        "410, attachment_removed, AttachmentRemovedException",
        "410, gone, ApiException",
        "418, teapot, ApiException",
        "422, no_owner_available, UnprocessableException",
        "429, rate_limited, RateLimitException",
        "500, server_error, ServerException",
        "503, server_error, ServerException",
    })
    void everyStatusHasItsClass(int status, String code, String type) {
        ApiException error = failure(problem(status, code));
        assertEquals(type, error.getClass().getSimpleName());
        assertEquals(status, error.status());
        assertEquals(code, error.code());
        assertTrue(error.getMessage().startsWith("Refused. (" + status + " " + code + ")"));
    }

    @ParameterizedTest
    @CsvSource({"502, server_error", "429, rate_limited", "401, unauthorized", "404, not_found", "418, http_418"})
    void anAnswerWithoutAProblemDocumentGetsTheDocumentedCode(int status, String code) {
        ApiException error = failure(text(status, "<html>proxy</html>"));
        assertEquals(code, error.code());
        assertNull(error.document());
        assertFalse(error.getMessage().contains("html"));
    }

    @Test
    void validationErrorsNameTheFields() {
        ApiException error = failure(api("validation").reply());
        assertEquals("field_invalid", error.errors().get("payload.amount").get(0).code());
        assertEquals("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", error.traceId());
        assertEquals("unknown_property", failure(api("unknown-property").reply()).errors().get("data").get(0).code());
    }

    @Test
    void recordedRefusals() {
        assertEquals("idempotency_conflict", ((ConflictException) failure(api("conflict").reply())).code());
        assertEquals("unauthorized", ((AuthenticationException) failure(api("unauthorized").reply())).code());
        ConflictException finished = (ConflictException) failure(api("cancel-finished").reply());
        assertEquals("cancelled", finished.problem().state());
        assertEquals("cancelled", finished.problem().action());

        NotEnoughCreditsException credits = (NotEnoughCreditsException) failure(api("not-enough-credits").reply());
        assertEquals(4, credits.needed());
        assertEquals(2, credits.available());
        assertEquals(196, credits.held());
        assertEquals("auto_buy_off", credits.reason());
        assertEquals(false, credits.autoBuy());
        assertTrue(credits.getMessage().contains("It needs 4 credits; 2 are free and 196 are held by open tasks."));
    }

    @Test
    void propertiesTheSdkDoesNotKnowAreInTheDocument() {
        ApiException error = failure(json(403, object(
                "{'title':'Paused.','status':403,'code':'api_key_paused','until':'2026-11-27','feature':'x','available_from':'team'}")));
        assertEquals("2026-11-27", error.document().get("until").textValue());
        assertEquals("team", error.problem().availableFrom());
    }

    @Test
    void aProblemWithAWrongTypeStillGivesItsCode() {
        ApiException error = failure(json(402, object("{'title':1,'code':'not_enough_credits','needed':'many'}")));
        assertEquals("not_enough_credits", error.code());
        assertNull(error.problem().needed());
    }

    @Test
    void noExceptionHoldsTheKey() {
        for (FakeTransport.Reply reply : new FakeTransport.Reply[] {
            problem(401, "unauthorized"), problem(503, "server_error"), text(302, ""), FakeTransport.drop()
        }) {
            Throwable error = assertThrows(
                    TaskToHumanException.class, () -> time.client(new FakeTransport(reply)).getTask(TASK_ID));
            for (; error != null; error = error.getCause()) {
                assertFalse(error.toString().contains(FakeTime.API_KEY));
            }
        }
        FakeTransport transport = new FakeTransport(api("me").reply());
        TaskToHuman client = time.client(transport);
        client.getMe();
        assertFalse(client.toString().contains(FakeTime.API_KEY));
        assertEquals(
                "TransportRequest[GET https://api.tasktohuman.com/v1/me]",
                transport.sent.get(0).request().toString());
    }
}
