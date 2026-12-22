package com.tasktohuman;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tasktohuman.HttpSender.Call;
import com.tasktohuman.HttpSender.Retry;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.regex.Pattern;

/** The client over HTTP. */
final class DefaultTaskToHuman implements TaskToHuman {
    /** 1 to 255 printable ASCII characters, no space at either end (a header value; the API's limit is 255). */
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[!-~](?:[ -~]{0,253}[!-~])?");
    /** Ids and keys are checked before they become part of a request's path. */
    private static final Pattern TASK_TYPE_KEY = Pattern.compile("[A-Za-z0-9_-]{1,255}");

    private static final Pattern UUID =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final int DEFAULT_PAGE_SIZE = 100;

    private final String baseUrl;
    private final HttpOptions options;
    private final HttpSender sender;

    DefaultTaskToHuman(String baseUrl, AccessTokenSource credentials, boolean renewable, HttpOptions options) {
        this.baseUrl = baseUrl;
        this.options = options;
        this.sender = new HttpSender(options, credentials, renewable, ApiException::from);
    }

    @Override
    public Task createTask(CreateTaskRequest request, String idempotencyKey) {
        if (idempotencyKey == null || !IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
            throw new IllegalArgumentException(
                    "createTask: idempotencyKey must be 1 to 255 printable ASCII characters, no space at either end.");
        }
        try {
            byte[] body = Json.write(createBody(request));
            return Json.read(
                    sender.send(new Call(
                            "POST",
                            uri("/v1/tasks", Map.of()),
                            Map.of("Content-Type", "application/json", "Idempotency-Key", idempotencyKey),
                            RequestBody.of(body),
                            Retry.SAFE)),
                    Task.class);
        } catch (TaskToHumanException e) {
            e.setIdempotencyKey(idempotencyKey);
            throw e;
        }
    }

    /**
     * What is not set is no property at all: the API reads null or [] as a different request when it compares a retry
     * with the same Idempotency-Key.
     */
    private ObjectNode createBody(CreateTaskRequest request) {
        ObjectNode body = Json.API.createObjectNode();
        body.put("task_type", request.taskType);
        if (request.title != null) {
            body.put("title", request.title);
        }
        if (request.payload != null) {
            body.set("payload", request.payload);
        }
        if (request.callbackUrl != null) {
            body.put("callback_url", request.callbackUrl);
        }
        if (request.deadlineMinutes != null) {
            body.put("deadline_minutes", request.deadlineMinutes);
        }
        if (request.owner != null) {
            body.put("owner", request.owner);
        }
        if (!request.approvers.isEmpty()) {
            body.set("approvers", Json.API.valueToTree(request.approvers));
        }
        if (!request.chain.isEmpty()) {
            body.set("chain", Json.API.valueToTree(request.chain));
        }
        if (request.urgency != null) {
            body.put("urgency", request.urgency);
        }
        if (!request.files.isEmpty()) {
            // The API compares a retry by the files' content and names, not their ids: uploading them again is safe.
            ArrayNode files = body.putArray("files");
            for (Object file : request.files) {
                files.add(file instanceof FileUpload upload ? uploadAttachment(upload).id() : (String) file);
            }
        }
        return body;
    }

    @Override
    public StagedFile uploadAttachment(FileUpload file) {
        MultipartBody body = new MultipartBody(file);
        return Json.read(
                sender.send(new Call(
                        "POST",
                        uri("/v1/attachments", Map.of()),
                        Map.of("Content-Type", body.contentType),
                        body,
                        Retry.SAFE)),
                StagedFile.class);
    }

    @Override
    public Task getTask(String taskId) {
        return get("/v1/tasks/" + uuid(taskId, "A task id"), Map.of(), type(Task.class));
    }

    @Override
    public AttachmentFile downloadTaskAttachment(String taskId, String attachmentId) {
        String path = "/v1/tasks/" + uuid(taskId, "A task id") + "/attachments/"
                + uuid(attachmentId, "An attachment id");
        TransportResponse response = sender.send(new Call(
                "GET",
                uri(path, Map.of()),
                Map.of("Accept", "application/octet-stream, application/problem+json"),
                null,
                Retry.SAFE));
        return new AttachmentFile(
                response.body(), ContentDisposition.filename(response.header("Content-Disposition")));
    }

    @Override
    public Page<Task> listTasks(ListTasksRequest request) {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("state", request.state());
        query.put("task_type", request.taskType());
        query.put("created_after", request.createdAfter());
        query.put("created_before", request.createdBefore());
        query.put("finished_after", request.finishedAfter());
        query.put("expand", request.details() ? "details" : null);
        query.put("limit", request.limit());
        query.put("cursor", request.cursor());
        return get("/v1/tasks", query, pageOf(Task.class));
    }

    @Override
    public Iterable<Task> listAllTasks(ListTasksRequest request) {
        ListTasksRequest first = request.limit() == null ? request.withLimit(DEFAULT_PAGE_SIZE) : request;
        return () -> new TaskIterator(first);
    }

    @Override
    public Task cancelTask(String taskId) {
        return Json.read(
                sender.send(new Call(
                        "POST",
                        uri("/v1/tasks/" + uuid(taskId, "A task id") + "/cancel", Map.of()),
                        Map.of(),
                        null,
                        Retry.RATE_LIMIT_ONLY)),
                Task.class);
    }

    @Override
    public Page<TaskType> listTaskTypes(ListTaskTypesRequest request) {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("limit", request.limit());
        query.put("cursor", request.cursor());
        return get("/v1/task-types", query, pageOf(TaskType.class));
    }

    @Override
    public TaskType getTaskType(String key) {
        if (key == null || !TASK_TYPE_KEY.matcher(key).matches()) {
            throw new IllegalArgumentException(
                    "A task type key is letters, digits, _ and - (such as approve_refund).");
        }
        return get("/v1/task-types/" + key, Map.of(), type(TaskType.class));
    }

    @Override
    public Page<HumanRef> listHumans(ListHumansRequest request) {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("group", request.group());
        query.put("limit", request.limit());
        query.put("cursor", request.cursor());
        return get("/v1/humans", query, pageOf(HumanRef.class));
    }

    @Override
    public Me getMe() {
        return get("/v1/me", Map.of(), type(Me.class));
    }

    @Override
    public Entitlements getEntitlements() {
        return get("/v1/entitlements", Map.of(), type(Entitlements.class));
    }

    @Override
    public Task waitForDecision(String taskId, WaitOptions wait) {
        Instant deadline = options.clock.instant().plus(wait.timeout());
        Duration interval = wait.initialInterval();
        while (true) {
            Task task = getTask(taskId);
            if (task.finished()) {
                return task;
            }
            Duration remaining = Duration.between(options.clock.instant(), deadline);
            if (remaining.isNegative() || remaining.isZero()) {
                throw new WaitTimeoutException(task, wait.timeout());
            }
            sender.pause(shorter(interval, remaining));
            interval = shorter(interval.multipliedBy(2), wait.maxInterval());
        }
    }

    private <T> T get(String path, Map<String, ?> query, JavaType type) {
        return Json.read(sender.send(new Call("GET", uri(path, query), Map.of(), null, Retry.SAFE)), type);
    }

    private URI uri(String path, Map<String, ?> query) {
        String encoded = Urls.encode(query);
        return URI.create(baseUrl + path + (encoded.isEmpty() ? "" : "?" + encoded));
    }

    private static JavaType type(Class<?> type) {
        return Json.API.constructType(type);
    }

    private static JavaType pageOf(Class<?> type) {
        return Json.API.getTypeFactory().constructParametricType(Page.class, type);
    }

    private static Duration shorter(Duration a, Duration b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    private static String uuid(String id, String what) {
        if (id == null || !UUID.matcher(id).matches()) {
            throw new IllegalArgumentException(what + " is a UUID.");
        }
        return id;
    }

    /** Fetches a page when the one before is used up. */
    private final class TaskIterator implements Iterator<Task> {
        private ListTasksRequest next;
        private Iterator<Task> page = List.<Task>of().iterator();

        TaskIterator(ListTasksRequest first) {
            next = first;
        }

        @Override
        public boolean hasNext() {
            while (!page.hasNext() && next != null) {
                Page<Task> fetched = listTasks(next);
                page = fetched.data().iterator();
                String cursor = fetched.nextCursor();
                next = cursor == null || cursor.isEmpty() ? null : next.withCursor(cursor);
            }
            return page.hasNext();
        }

        @Override
        public Task next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            return page.next();
        }
    }
}
