package com.tasktohuman;

import static com.tasktohuman.FakeTime.API_KEY;
import static com.tasktohuman.FakeTransport.json;
import static com.tasktohuman.FakeTransport.problem;
import static com.tasktohuman.FakeTransport.raw;
import static com.tasktohuman.FakeTransport.text;
import static com.tasktohuman.Fixtures.TASK_ID;
import static com.tasktohuman.Fixtures.api;
import static com.tasktohuman.Fixtures.object;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tasktohuman.Fixtures.Fixture;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Every operation: the request it sends and the answer it returns. */
class TaskToHumanTest {
    private static final String FILE_ID = "0199c1a4-9a00-7b7a-9f43-2f1c6a1d8e55";
    private static final String HUMAN = "0199c1a4-6d2e-7b7a-9f43-2f1c6a1d8e55";

    private final FakeTime time = new FakeTime();

    /** The answer, written back in the API's form, has every value the API sent. */
    private static void assertHolds(JsonNode expected, Object value) {
        assertContains(expected, Json.API.valueToTree(value), "$");
    }

    private static void assertContains(JsonNode expected, JsonNode actual, String path) {
        if (expected.isObject()) {
            expected.properties().forEach(entry -> {
                JsonNode found = actual.path(entry.getKey());
                if (!entry.getValue().isNull() || !found.isMissingNode()) {
                    assertContains(entry.getValue(), found, path + "." + entry.getKey());
                }
            });
        } else if (expected.isArray()) {
            assertEquals(expected.size(), actual.size(), path);
            for (int i = 0; i < expected.size(); i++) {
                assertContains(expected.get(i), actual.get(i), path + "[" + i + "]");
            }
        } else {
            String text = expected.asText();
            boolean time = text.matches("\\d{4}-\\d\\d-\\d\\dT.*Z");
            assertEquals(time ? Instant.parse(text).toString() : text, actual.asText(), path);
        }
    }

    private static CreateTaskRequest requestOf(JsonNode body) {
        CreateTaskRequest.Builder builder = CreateTaskRequest.builder(body.get("task_type").textValue())
                .title(body.path("title").textValue())
                .payload(body.get("payload"));
        return (body.has("deadline_minutes") ? builder.deadlineMinutes(body.get("deadline_minutes").intValue()) : builder)
                .build();
    }

    private static CreateTaskRequest minimal() {
        return CreateTaskRequest.builder("approve_refund").build();
    }

    @Test
    void createTaskSendsTheRecordedRequest() {
        Fixture fixture = api("create");
        FakeTransport transport = new FakeTransport(fixture.reply());
        Task task = time.client(transport).createTask(requestOf(fixture.request().get("body")), "refund-4821");
        assertHolds(fixture.body(), task);
        assertEquals("Ana", task.owner().name());
        assertEquals(Instant.parse("2026-11-16T09:19:20.7134083Z"), task.createdAt());

        FakeTransport.Sent sent = transport.sent.get(0);
        assertEquals("POST", sent.method());
        assertEquals("https://api.tasktohuman.com/v1/tasks", sent.uri().toString());
        assertEquals("refund-4821", sent.headers().get("Idempotency-Key"));
        assertEquals("Bearer " + API_KEY, sent.headers().get("Authorization"));
        assertEquals("application/json", sent.headers().get("Content-Type"));
        assertEquals("application/json", sent.headers().get("Accept"));
        assertEquals("tasktohuman-java/" + Version.VERSION, sent.headers().get("User-Agent"));
        assertEquals(fixture.request().get("body"), sent.json());
    }

    @Test
    void replayAndTestTasks() {
        assertEquals(TASK_ID, time.client(new FakeTransport(api("replay").reply())).createTask(minimal(), "k").id());
        assertTrue(time.client(new FakeTransport(api("create-test").reply())).createTask(minimal(), "k").test());
    }

    @Test
    void createTaskGeneratesAKeyAndLeavesOutWhatIsNotSet() {
        FakeTransport transport = new FakeTransport(api("create").reply());
        TaskToHuman client = time.client(transport);
        client.createTask(minimal());
        client.createTask(CreateTaskRequest.builder("approve_refund").approvers(List.of()).chain(null).payload(null).build());
        assertTrue(transport.sent.get(0).headers().get("Idempotency-Key").matches("[0-9a-f-]{36}"));
        for (FakeTransport.Sent sent : transport.sent) {
            assertEquals("{\"task_type\":\"approve_refund\"}", sent.body());
        }
    }

    @Test
    void createTaskSendsApproversChainAndTheOtherOptions() {
        FakeTransport transport = new FakeTransport(api("create").reply());
        TaskToHuman client = time.client(transport);
        client.createTask(CreateTaskRequest.builder("t")
                .callbackUrl("https://example.com/hook")
                .owner(HUMAN)
                .urgency(Task.HIGH)
                .approvers(List.of(Approver.email(1, "marta@example.com"), Approver.human(3, HUMAN)))
                .build());
        assertEquals(
                object("{'task_type':'t','callback_url':'https://example.com/hook','owner':'" + HUMAN
                        + "','approvers':[{'step':1,'email':'marta@example.com'},{'step':3,'human':'" + HUMAN
                        + "'}],'urgency':'high'}"),
                transport.sent.get(0).json());

        client.createTask(CreateTaskRequest.builder("t")
                .chain(List.of(
                        ChainStep.human(HUMAN, Duration.ofHours(1)),
                        ChainStep.consensus(
                                        List.of(ChainApprover.email("cfo@example.com").decidingAlone(), ChainApprover.human(HUMAN)),
                                        2,
                                        Duration.ofDays(1))
                                .withoutReminder()))
                .build());
        assertEquals(
                object("{'task_type':'t','chain':[{'human':'" + HUMAN + "','wait_seconds':3600},"
                        + "{'approvers':[{'email':'cfo@example.com','can_decide_alone':true},{'human':'" + HUMAN
                        + "'}],'approvals_needed':2,'wait_seconds':86400,'remind':false}]}"),
                transport.sent.get(1).json());
        assertThrows(IllegalArgumentException.class, () -> new Approver(1, null, null));
        assertThrows(IllegalArgumentException.class, () -> new Approver(1, HUMAN, "a@example.com"));
    }

    record Refund(@JsonProperty("order_id") String orderId, BigDecimal amount) {}

    @Test
    void payloadsConvertFromAndToTheCallersClasses() {
        FakeTransport transport = new FakeTransport(api("get").reply());
        TaskToHuman client = time.client(transport);
        client.createTask(CreateTaskRequest.builder("t").payload(new Refund("4821", new BigDecimal("249.10"))).build());
        client.createTask(CreateTaskRequest.builder("t").payload(Map.of("orderId", 1)).build());
        assertEquals("{\"task_type\":\"t\",\"payload\":{\"order_id\":\"4821\",\"amount\":249.1}}", transport.sent.get(0).body());
        assertEquals("{\"task_type\":\"t\",\"payload\":{\"orderId\":1}}", transport.sent.get(1).body());

        // The fixture's payload has more properties than the class.
        Refund refund = Payloads.convert(client.getTask(TASK_ID).payload(), Refund.class);
        assertEquals(new Refund("4821", new BigDecimal("249")), refund);
        assertNull(Payloads.convert(null, Refund.class));
        assertThrows(
                IllegalArgumentException.class,
                () -> Payloads.convert(client.getTask(TASK_ID).payload(), Refund.class, new com.fasterxml.jackson.databind.ObjectMapper()));
    }

    @Test
    void refusesAnIdempotencyKeyTheApiWouldNotTake() {
        FakeTransport transport = new FakeTransport(api("create").reply());
        TaskToHuman client = time.client(transport);
        for (String key : new String[] {null, "", "x".repeat(256), " padded", "na\u00efve", "line\nbreak", "end\n"}) {
            assertThrows(IllegalArgumentException.class, () -> client.createTask(minimal(), key));
        }
        client.createTask(minimal(), "k".repeat(255));
        assertEquals(1, transport.sent.size());
    }

    @Test
    void getTaskReadsPayloadAndDecision() {
        FakeTransport transport = new FakeTransport(api("get").reply(), api("get-resolved").reply(), api("get-resolved-test").reply());
        TaskToHuman client = time.client(transport);
        Task open = client.getTask(TASK_ID);
        assertHolds(api("get").body(), open);
        assertEquals("GET", transport.sent.get(0).method());
        assertEquals(api("get").path(), transport.sent.get(0).target());
        assertFalse(transport.sent.get(0).headers().containsKey("Content-Type"));
        assertNull(open.decision());
        assertFalse(open.finished());
        assertEquals(Task.NORMAL, open.urgency());
        assertEquals(List.of(), open.files());

        Task resolved = client.getTask(TASK_ID);
        assertHolds(api("get-resolved").body(), resolved);
        assertTrue(resolved.finished());
        assertEquals(Decision.APPROVED, resolved.decision().action());
        assertFalse(resolved.decision().automatic());
        assertNull(resolved.decision().payload(), "a JSON null is null, not a NullNode");
        assertTrue(client.getTask(TASK_ID).test());
    }

    @Test
    void newPropertiesAndValuesFromTheServerAreFine() {
        ObjectNode body = api("get").body();
        body.put("state", "brand_new").put("something_new", 1);
        assertEquals("brand_new", time.client(new FakeTransport(json(200, body))).getTask(TASK_ID).state());
    }

    @Test
    void getTaskReadsQuorumFieldsAttachmentsTagsAndFiles() {
        ObjectNode body = api("get-resolved").body();
        ObjectNode file = object("{'id':'" + FILE_ID + "','name':'','size':0,'content_type':'application/pdf','sha256':'ab',"
                + "'url':'https://example.com','removed':true,'removed_at':'2026-11-20T10:00:00Z','removed_reason':'storage_allowance'}");
        ((ObjectNode) body.get("decision")).set("fields", object("{'note':'ok'}"));
        ((ObjectNode) body.get("decision")).putArray("attachments").add(file.deepCopy().put("field", "receipt"));
        body.putArray("files").add(file);
        body.putArray("tags").add("vip");
        body.put("urgency", "high");
        body.set("quorum", object("{'needed':2,'approvals':1,'rejections':0,'outcome':null,'answers':[{'by':{'id':'x','name':null},"
                + "'override':true,'answer':'approved','at':'2026-11-20T10:00:00Z','comment':null}]}"));
        Task task = time.client(new FakeTransport(json(200, body))).getTask(TASK_ID);
        assertHolds(body, task);
        assertEquals("ok", task.decision().fields().get("note").textValue());
        assertEquals("receipt", task.decision().attachments().get(0).field());
        assertTrue(task.files().get(0).removed());
        assertTrue(task.quorum().answers().get(0).override());
        assertNull(task.quorum().outcome());
    }

    @Test
    void listTasksSendsTheFiltersAndReadsThePage() {
        FakeTransport transport = new FakeTransport(api("list").reply(), api("list-finished-details").reply());
        TaskToHuman client = time.client(transport);
        Page<Task> page = client.listTasks(ListTasksRequest.builder().state(Task.NOTIFIED).taskType("approve_refund").limit(2).build());
        assertHolds(api("list").body(), page);
        assertNull(page.nextCursor());
        assertEquals(api("list").path(), transport.sent.get(0).target());

        Page<Task> details = client.listTasks(ListTasksRequest.builder()
                .finishedAfter(Instant.parse("2026-11-16T09:00:00Z")).withDetails().limit(1).build());
        assertHolds(api("list-finished-details").body(), details);
        assertEquals("Photos confirm the damage.", details.data().get(0).decision().comment());
        assertEquals("/v1/tasks?finished_after=2026-11-16T09%3A00%3A00Z&expand=details&limit=1", transport.sent.get(1).target());

        client.listTasks();
        client.listTasks(ListTasksRequest.builder()
                .createdAfter(Instant.parse("2026-11-01T00:00:00Z")).createdBefore(Instant.parse("2026-11-02T00:00:00Z")).cursor("c2 +/=").build());
        assertEquals("/v1/tasks", transport.sent.get(2).target());
        assertEquals(
                "/v1/tasks?created_after=2026-11-01T00%3A00%3A00Z&created_before=2026-11-02T00%3A00%3A00Z&cursor=c2+%2B%2F%3D",
                transport.sent.get(3).target());
    }

    private static FakeTransport.Reply page(String nextCursor, int... ids) {
        ObjectNode page = object("{}");
        for (int id : ids) {
            page.withArray("data").add(api("get").body().put("id", "task-" + id));
        }
        if (ids.length == 0) {
            page.putArray("data");
        }
        return json(200, nextCursor == null ? page : page.put("next_cursor", nextCursor));
    }

    @Test
    void listAllTasksFollowsTheCursorWithTheSameFilters() {
        FakeTransport transport = new FakeTransport(page("page-2", 1, 2), page("page-3"), page(null, 3));
        Iterable<Task> all = time.client(transport).listAllTasks(ListTasksRequest.builder().taskType("t").limit(2).build());
        assertEquals(0, transport.sent.size(), "nothing is sent before it is read");
        List<String> seen = new ArrayList<>();
        all.forEach(task -> seen.add(task.id()));
        assertEquals(List.of("task-1", "task-2", "task-3"), seen);
        assertEquals(
                List.of("/v1/tasks?task_type=t&limit=2", "/v1/tasks?task_type=t&limit=2&cursor=page-2", "/v1/tasks?task_type=t&limit=2&cursor=page-3"),
                transport.targets());
    }

    @Test
    void listAllTasksAsksForPagesOf100AndStopsWithTheCaller() {
        FakeTransport transport = new FakeTransport(page("more", 1, 2));
        int count = 0;
        for (Task task : time.client(transport).listAllTasks(ListTasksRequest.builder().cursor("page-2").build())) {
            assertFalse(task.id().isEmpty());
            if (++count == 3) {
                break;
            }
        }
        assertEquals(List.of("/v1/tasks?limit=100&cursor=page-2", "/v1/tasks?limit=100&cursor=more"), transport.targets());
    }

    @Test
    void cancelTaskPostsWithoutABody() {
        FakeTransport transport = new FakeTransport(api("cancel").reply());
        String id = "01a1e3a7-6cee-70ef-995d-129e212beeb0";
        assertEquals(Task.CANCELLED, time.client(transport).cancelTask(id).state());
        assertEquals("POST", transport.sent.get(0).method());
        assertEquals(api("cancel").path(), transport.sent.get(0).target());
        assertNull(transport.sent.get(0).request().body());
        assertFalse(transport.sent.get(0).headers().containsKey("Idempotency-Key"));
    }

    @Test
    void taskTypes() {
        FakeTransport transport = new FakeTransport(api("task-types").reply(), api("task-type").reply(), api("task-types").reply());
        TaskToHuman client = time.client(transport);
        Page<TaskType> page = client.listTaskTypes(new ListTaskTypesRequest(1, null));
        assertHolds(api("task-types").body(), page);
        assertEquals("approve_refund", page.nextCursor());
        TaskType type = client.getTaskType("approve_refund");
        assertHolds(api("task-type").body(), type);
        assertEquals(page.data().get(0), type);
        assertEquals(1440, type.defaultDeadlineMinutes());
        assertEquals(List.of(2), type.steps().stream().filter(TaskType.Step::open).map(TaskType.Step::step).toList());
        client.listTaskTypes();
        assertEquals(List.of(api("task-types").path(), api("task-type").path(), "/v1/task-types"), transport.targets());
    }

    @Test
    void humans() {
        FakeTransport transport = new FakeTransport(json(200, object("{'data':[{'id':'a','name':'Marta'},{'id':'b','name':null}],'next_cursor':null}")));
        TaskToHuman client = time.client(transport);
        assertEquals(List.of(new HumanRef("a", "Marta"), new HumanRef("b", null)), client.listHumans().data());
        client.listHumans(new ListHumansRequest("g", 1, "next"));
        assertEquals(List.of("/v1/humans", "/v1/humans?group=g&limit=1&cursor=next"), transport.targets());
    }

    @Test
    void meAndEntitlements() {
        FakeTransport transport = new FakeTransport(api("me").reply(), api("me-test").reply(), api("entitlements").reply());
        TaskToHuman client = time.client(transport);
        assertHolds(api("me").body(), client.getMe());
        assertEquals("test", client.getMe().key().mode());
        Entitlements entitlements = client.getEntitlements();
        assertHolds(api("entitlements").body(), entitlements);
        assertTrue(entitlements.entitlements().get("intake.api").booleanValue());
        assertEquals(List.of("/v1/me", "/v1/me", "/v1/entitlements"), transport.targets());
    }

    @Test
    void uploadSendsOnePartNamedFile(@TempDir Path folder) throws Exception {
        FakeTransport transport = new FakeTransport(problem(503, "server_error"), api("upload-file").reply());
        TaskToHuman client = time.client(transport);
        Path path = Files.writeString(folder.resolve("contract.pdf"), "%PDF-1.7 x");
        StagedFile staged = client.uploadAttachment(FileUpload.of(path));
        assertHolds(api("upload-file").body(), staged);

        assertEquals(2, transport.sent.size());
        FakeTransport.Sent sent = transport.sent.get(1);
        assertEquals("/v1/attachments", sent.target());
        assertEquals(transport.sent.get(0).body(), sent.body(), "a retry sends the same bytes");
        String boundary = sent.headers().get("Content-Type").replace("multipart/form-data; boundary=", "");
        assertEquals(
                "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"contract.pdf\"\r\n"
                        + "Content-Type: application/octet-stream\r\n\r\n%PDF-1.7 x\r\n--" + boundary + "--\r\n",
                sent.body());
        assertEquals(sent.body().length(), sent.request().body().contentLength());
        assertFalse(sent.headers().containsKey("Idempotency-Key"));

        client.uploadAttachment(FileUpload.of("a\"\r\nX: \u20ac.txt", new byte[] {1}));
        assertTrue(transport.sent.get(2).body().contains("filename=\"a%22%0D%0AX: \u20ac.txt\"\r\n"));
        assertThrows(IllegalArgumentException.class, () -> FileUpload.of(" ", new byte[1]));
        assertThrows(NullPointerException.class, () -> FileUpload.of("a.txt", null));
    }

    @Test
    void createTaskUploadsFilesFirstAndSendsTheIdsInOrder() {
        FakeTransport transport = new FakeTransport(api("upload-file").reply(), api("create").reply());
        String second = "01a1e3b2-77c4-7d21-9a0e-5b2f6c3d0002";
        time.client(transport).createTask(
                CreateTaskRequest.builder("t").file(FileUpload.of("contract.pdf", new byte[] {1, 2})).fileId(second).build(), "contract-7");
        assertEquals(List.of("/v1/attachments", "/v1/tasks"), transport.targets());
        assertEquals(
                object("{'task_type':'t','files':['01a1e3b2-77c4-7d21-9a0e-5b2f6c3d9999','" + second + "']}"),
                transport.sent.get(1).json());
        assertEquals("contract-7", transport.sent.get(1).headers().get("Idempotency-Key"));
    }

    @Test
    void aFailedUploadCarriesTheIdempotencyKey() {
        FakeTransport transport = new FakeTransport(problem(403, "attachment_storage_full"), api("upload-file").reply(), api("create").reply());
        TaskToHuman client = time.client(transport);
        CreateTaskRequest request = CreateTaskRequest.builder("t").file(FileUpload.of("a.pdf", new byte[] {1})).build();
        PermissionDeniedException error = assertThrows(PermissionDeniedException.class, () -> client.createTask(request));
        client.createTask(request, error.idempotencyKey());
        assertEquals(List.of("/v1/attachments", "/v1/attachments", "/v1/tasks"), transport.targets());
        assertEquals(error.idempotencyKey(), transport.sent.get(2).headers().get("Idempotency-Key"));
    }

    @Test
    void downloadReturnsTheBytesAndTheName() {
        byte[] bytes = {0x25, 0x50, 0, (byte) 0xff};
        FakeTransport transport = new FakeTransport(
                raw(200, bytes, "content-disposition", "attachment; filename=\"receipt _.pdf\"; filename*=UTF-8''receipt%20%E2%82%AC+.pdf"),
                raw(200, bytes, "Content-Disposition", "attachment; filename=\"a \\\"b\\\".txt\""),
                raw(200, bytes, "Content-Disposition", "attachment; filename=scan.png"),
                raw(200, bytes, "Content-Disposition", "attachment; filename=\"plain.txt\"; filename*=UTF-8''%zz"),
                raw(200, new byte[0]));
        TaskToHuman client = time.client(transport);
        AttachmentFile file = client.downloadTaskAttachment(TASK_ID, FILE_ID);
        assertArrayEquals(bytes, file.content());
        assertEquals("receipt \u20ac+.pdf", file.filename());
        assertEquals("/v1/tasks/" + TASK_ID + "/attachments/" + FILE_ID, transport.sent.get(0).target());
        assertEquals("application/octet-stream, application/problem+json", transport.sent.get(0).headers().get("Accept"));
        assertEquals("a \"b\".txt", client.downloadTaskAttachment(TASK_ID, FILE_ID).filename());
        assertEquals("scan.png", client.downloadTaskAttachment(TASK_ID, FILE_ID).filename());
        assertEquals("plain.txt", client.downloadTaskAttachment(TASK_ID, FILE_ID).filename());
        AttachmentFile empty = client.downloadTaskAttachment(TASK_ID, FILE_ID);
        assertEquals(0, empty.content().length);
        assertNull(empty.filename());
    }

    @Test
    void idsAndKeysThatWouldChangeThePathAreRefused() {
        FakeTransport transport = new FakeTransport(api("get").reply());
        TaskToHuman client = time.client(transport);
        for (String id : new String[] {null, "", "../me", TASK_ID + "?x=1", TASK_ID + "/cancel", TASK_ID + "\n"}) {
            assertThrows(IllegalArgumentException.class, () -> client.getTask(id));
            assertThrows(IllegalArgumentException.class, () -> client.cancelTask(id));
            assertThrows(IllegalArgumentException.class, () -> client.downloadTaskAttachment(id, FILE_ID));
            assertThrows(IllegalArgumentException.class, () -> client.downloadTaskAttachment(TASK_ID, id));
        }
        for (String key : new String[] {null, "", "..", "a/b", "a?x=1", "a b", "a%2Fb", "x".repeat(256)}) {
            assertThrows(IllegalArgumentException.class, () -> client.getTaskType(key));
        }
        assertEquals(0, transport.sent.size());
    }

    @Test
    void waitForDecisionChecksAtOnceThenWithGrowingWaits() {
        FakeTransport.Reply open = api("get").reply();
        FakeTransport transport = new FakeTransport(open, open, open, open, open, open, api("get-resolved").reply());
        assertEquals(Task.RESOLVED, time.client(transport).waitForDecision(TASK_ID).state());
        assertEquals(List.of(5L, 10L, 20L, 40L, 60L, 60L), time.sleeps.stream().map(Duration::toSeconds).toList());

        for (String state : List.of(Task.EXPIRED, Task.CANCELLED)) {
            FakeTransport once = new FakeTransport(json(200, api("get").body().put("state", state)));
            assertEquals(state, time.client(once).waitForDecision(TASK_ID).state());
            assertEquals(1, once.sent.size());
        }
    }

    @Test
    void waitForDecisionEndsWithTheLastTask() {
        FakeTransport transport = new FakeTransport(api("get").reply());
        WaitTimeoutException error = assertThrows(
                WaitTimeoutException.class,
                () -> time.client(transport).waitForDecision(TASK_ID, WaitOptions.timeout(Duration.ofSeconds(12))));
        assertEquals(Task.NOTIFIED, error.task().state());
        assertEquals(List.of(5L, 7L), time.sleeps.stream().map(Duration::toSeconds).toList(), "never waits past the end");
        assertEquals(3, transport.sent.size());
    }

    @Test
    void builderChecksCredentialsAndAddress() {
        assertThrows(IllegalArgumentException.class, () -> TaskToHuman.builder().build());
        assertThrows(IllegalArgumentException.class, () -> TaskToHuman.builder().apiKey("a").accessToken("b"));
        for (String bad : new String[] {null, "", API_KEY + "\nextra", API_KEY + "\u00e9", "tth test key"}) {
            Exception error = assertThrows(IllegalArgumentException.class, () -> TaskToHuman.create(bad));
            assertFalse(error.getMessage().contains(API_KEY));
        }
        for (String bad : new String[] {null, "nope", "http://api.example.com", "http://localhost.example.com", "ftp://localhost",
            "https://u:p@api.example.com", "https://api.example.com?x=1", "https://api.example.com#x"}) {
            Exception error = assertThrows(IllegalArgumentException.class, () -> TaskToHuman.builder().baseUrl(bad));
            assertFalse(error.getMessage().contains("u:p"));
        }
        for (String good : List.of("http://localhost:8080", "http://api.localhost:8080", "http://127.0.0.1:1", "http://[::1]:8080")) {
            TaskToHuman.builder().baseUrl(good);
        }
        FakeTransport transport = new FakeTransport(api("me").reply());
        TaskToHuman.builder().apiKey("  " + API_KEY + "\n").baseUrl("https://api.example.com/").http(time.options(transport).build()).build().getMe();
        assertEquals("https://api.example.com/v1/me", transport.sent.get(0).uri().toString());
        assertEquals("Bearer " + API_KEY, transport.sent.get(0).headers().get("Authorization"));
    }

    @Test
    void anAnswerThatIsNotJsonIsNotQuoted() {
        TaskToHumanException error = assertThrows(
                TaskToHumanException.class,
                () -> time.client(new FakeTransport(text(200, "<html>secret</html>"))).getTask(TASK_ID));
        assertFalse(error.toString().contains("secret"));
        assertNull(error.getCause());
        assertThrows(TaskToHumanException.class, () -> time.client(new FakeTransport(text(200, ""))).getMe());
        assertThrows(TaskToHumanException.class, () -> time.client(new FakeTransport(text(200, "null"))).getMe());
    }
}
