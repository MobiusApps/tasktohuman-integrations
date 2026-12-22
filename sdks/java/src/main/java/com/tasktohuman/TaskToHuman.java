package com.tasktohuman;

/**
 * The TaskToHuman API client. Server-side only: it holds your credentials. Every method blocks until the answer is
 * there, and one client may be used from any number of threads (virtual threads included).
 *
 * <p>Methods throw a {@link TaskToHumanException} when a call fails ({@link ApiException} when the API answered with an
 * error) and an {@link IllegalArgumentException} for a wrong argument, before anything is sent. Interrupting the calling
 * thread stops a call, also while it waits between retries.
 *
 * <p>This is an interface so that your tests can replace it.
 */
public interface TaskToHuman {
    /**
     * A client with an API key and the default settings.
     *
     * @param apiKey a workspace API key, {@code tth_live_…} or {@code tth_test_…}
     * @return the client
     */
    static TaskToHuman create(String apiKey) {
        return builder().apiKey(apiKey).build();
    }

    /**
     * Starts a client with your own settings.
     *
     * @return a builder
     */
    static TaskToHumanBuilder builder() {
        return new TaskToHumanBuilder();
    }

    /**
     * Creates a task with a generated idempotency key: the SDK's own retries are safe, and an exception carries the key
     * as {@link TaskToHumanException#idempotencyKey()}.
     *
     * @param request the task
     * @return the created task
     */
    default Task createTask(CreateTaskRequest request) {
        return createTask(request, java.util.UUID.randomUUID().toString());
    }

    /**
     * Creates a task. Sending the same key and request again returns the task you already have instead of asking a
     * person twice, so use a key that names the real-world request, such as {@code refund-4821}.
     *
     * <p>Files given as {@link FileUpload} are uploaded first, one at a time. If the call fails after some uploads, call
     * again with the same key and files: they are uploaded again and the API returns the task once.
     *
     * @param request the task
     * @param idempotencyKey 1 to 255 printable ASCII characters, no space at either end
     * @return the created task, or the one an earlier call with this key created
     */
    Task createTask(CreateTaskRequest request, String idempotencyKey);

    /**
     * Reads one task, with its payload and, once decided, the decision with its comment, fields and attachments.
     *
     * @param taskId the task's id
     * @return the task
     */
    Task getTask(String taskId);

    /**
     * Lists the newest 50 tasks, without payloads or comments.
     *
     * @return the first page
     */
    default Page<Task> listTasks() {
        return listTasks(ListTasksRequest.builder().build());
    }

    /**
     * Lists tasks, one page per call: while the answer has a {@code nextCursor}, pass it on with the same filters, or
     * use {@link #listAllTasks}.
     *
     * @param request the filters and the page
     * @return one page
     */
    Page<Task> listTasks(ListTasksRequest request);

    /**
     * Every task that matches, page after page, fetched while you iterate. The request's limit is the page size (default
     * 100) and its cursor, when given, is where it starts. Each {@code iterator()} starts again.
     *
     * @param request the filters
     * @return the tasks
     */
    Iterable<Task> listAllTasks(ListTasksRequest request);

    /**
     * Cancels an open task. A finished task throws {@link ConflictException} with code {@code task_already_finished}.
     *
     * @param taskId the task's id
     * @return the cancelled task
     */
    Task cancelTask(String taskId);

    /**
     * Uploads one file for a task you create next: send the returned id with {@link CreateTaskRequest.Builder#fileId}
     * within 24 hours. Or give the file to {@link CreateTaskRequest.Builder#file} and createTask uploads it for you.
     *
     * @param file the file
     * @return the uploaded file
     */
    StagedFile uploadAttachment(FileUpload file);

    /**
     * Downloads a file the person sent with their answer, or one the task was created with. The request is built from
     * the two ids, never from the entry's URL, so your credentials go only to the base URL. Files are not virus-scanned.
     *
     * @param taskId the task's id
     * @param attachmentId the id of an {@link Attachment} or a {@link TaskFile}
     * @return the file
     */
    AttachmentFile downloadTaskAttachment(String taskId, String attachmentId);

    /**
     * Lists the first 50 task types of the workspace, by key.
     *
     * @return the first page
     */
    default Page<TaskType> listTaskTypes() {
        return listTaskTypes(new ListTaskTypesRequest(null, null));
    }

    /**
     * Lists the task types of the workspace, by key, with their fields and steps.
     *
     * @param request the page
     * @return one page
     */
    Page<TaskType> listTaskTypes(ListTaskTypesRequest request);

    /**
     * Reads one task type.
     *
     * @param key the task type's key
     * @return the task type
     */
    TaskType getTaskType(String key);

    /**
     * Lists the first 50 active humans of the workspace.
     *
     * @return the first page
     */
    default Page<HumanRef> listHumans() {
        return listHumans(new ListHumansRequest(null, null, null));
    }

    /**
     * Lists the active humans of the workspace or of one group, id and name only. Use the ids in approvers or a chain.
     *
     * @param request the group and the page
     * @return one page
     */
    Page<HumanRef> listHumans(ListHumansRequest request);

    /**
     * Which organization, workspace and mode the credentials belong to. A good health check.
     *
     * @return the organization, workspace and key
     */
    Me getMe();

    /**
     * The plan and every feature and limit as it applies now.
     *
     * @return the entitlements
     */
    Entitlements getEntitlements();

    /**
     * Waits up to 10 minutes for a task to finish, see {@link #waitForDecision(String, WaitOptions)}.
     *
     * @param taskId the task's id
     * @return the finished task
     */
    default Task waitForDecision(String taskId) {
        return waitForDecision(taskId, WaitOptions.DEFAULT);
    }

    /**
     * Checks a task until it is resolved, expired or cancelled, and returns it. For scripts, tests and short agent
     * turns: in production use a callback URL and {@link CallbackVerifier}.
     *
     * @param taskId the task's id
     * @param options how long and how often
     * @return the finished task; check {@code decision().automatic()} before acting
     * @throws WaitTimeoutException when the time is up; it has the last task
     */
    Task waitForDecision(String taskId, WaitOptions options);
}
