namespace TaskToHuman;

/// <summary>
/// The TaskToHuman API. <see cref="TaskToHumanClient"/> implements it; replace it with a mock in your tests.
/// Failed calls throw a <see cref="TaskToHumanException"/>; a wrong argument throws an <see cref="ArgumentException"/> before anything is sent.
/// </summary>
public interface ITaskToHumanClient
{
    /// <summary>
    /// Creates a task (POST /v1/tasks). Every attempt of one call sends the same Idempotency-Key, so a person is never
    /// asked twice. Files given as <see cref="FileUpload"/> are uploaded first, one at a time.
    /// </summary>
    /// <param name="request">The task.</param>
    /// <param name="idempotencyKey">
    /// Identifies the real-world request, such as <c>refund-4821</c>: 1 to 255 printable ASCII characters. The same key and
    /// request again return the task you already have. Null: the SDK makes one per call and puts it on any exception as
    /// <see cref="TaskToHumanException.IdempotencyKey"/>.
    /// </param>
    /// <param name="cancellationToken">Cancels the call, including any wait between retries.</param>
    Task<HumanTask> CreateTaskAsync(CreateTaskRequest request, string? idempotencyKey = null, CancellationToken cancellationToken = default);

    /// <summary>
    /// Uploads one file for a task you create next (POST /v1/attachments): send the returned id in
    /// <see cref="CreateTaskRequest.Files"/> within 24 hours; unused, the file is deleted then. Retried like a read: a lost
    /// answer may leave one more unused copy.
    /// </summary>
    Task<StagedFile> UploadAttachmentAsync(FileUpload file, CancellationToken cancellationToken = default);

    /// <summary>Reads one task (GET /v1/tasks/{id}) with its payload and, once decided, the whole decision.</summary>
    Task<HumanTask> GetTaskAsync(string id, CancellationToken cancellationToken = default);

    /// <summary>
    /// Downloads a file the person sent with their answer, or one the task was created with
    /// (GET /v1/tasks/{id}/attachments/{attachmentId}). A file removed for storage throws <see cref="AttachmentRemovedException"/>.
    /// Files are not virus-scanned.
    /// </summary>
    Task<DownloadedFile> DownloadTaskAttachmentAsync(string id, string attachmentId, CancellationToken cancellationToken = default);

    /// <summary>Lists tasks, newest first, one page per call (GET /v1/tasks). With <see cref="ListTasksParams.FinishedAfter"/>: finished tasks, oldest finished first.</summary>
    Task<TaskList> ListTasksAsync(ListTasksParams? parameters = null, CancellationToken cancellationToken = default);

    /// <summary>Every task that matches, page after page, for <c>await foreach</c>. The page size is 100 unless you set a limit; a cursor is where it starts.</summary>
    IAsyncEnumerable<HumanTask> ListAllTasksAsync(ListTasksParams? parameters = null, CancellationToken cancellationToken = default);

    /// <summary>Cancels an open task (POST /v1/tasks/{id}/cancel). A finished task throws <see cref="ConflictException"/> with code <c>task_already_finished</c>. Retried only on 429.</summary>
    Task<HumanTask> CancelTaskAsync(string id, CancellationToken cancellationToken = default);

    /// <summary>Lists the workspace's task types with their fields and steps, one page per call (GET /v1/task-types).</summary>
    Task<TaskTypeList> ListTaskTypesAsync(ListTaskTypesParams? parameters = null, CancellationToken cancellationToken = default);

    /// <summary>Reads one task type by its key (GET /v1/task-types/{key}). An unknown or archived one throws <see cref="NotFoundException"/>.</summary>
    Task<TaskType> GetTaskTypeAsync(string key, CancellationToken cancellationToken = default);

    /// <summary>Lists the workspace's active humans, id and name only, one page per call (GET /v1/humans).</summary>
    Task<HumanList> ListHumansAsync(ListHumansParams? parameters = null, CancellationToken cancellationToken = default);

    /// <summary>Which organization, workspace and mode your credentials belong to (GET /v1/me). A good health check.</summary>
    Task<Me> GetMeAsync(CancellationToken cancellationToken = default);

    /// <summary>The plan and every feature and limit as it applies now (GET /v1/entitlements).</summary>
    Task<PlanEntitlements> GetEntitlementsAsync(CancellationToken cancellationToken = default);

    /// <summary>
    /// Checks a task at once, then after 5 seconds, doubling up to 60, until it is resolved, expired or cancelled, and
    /// returns it. Throws <see cref="WaitTimeoutException"/> when the time is up. For scripts, tests and short agent turns;
    /// in production use a callback and <see cref="CallbackVerifier"/>. Check <see cref="Decision.Automatic"/> before acting.
    /// </summary>
    Task<HumanTask> WaitForDecisionAsync(string id, WaitOptions? options = null, CancellationToken cancellationToken = default);
}
