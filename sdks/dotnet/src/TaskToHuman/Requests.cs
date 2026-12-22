using System.Text.Json.Nodes;

namespace TaskToHuman;

// What callers send. Properties left null are left out of the request.

/// <summary>A task to create.</summary>
public sealed class CreateTaskRequest
{
    /// <summary>The task type's key, in the workspace of your credentials.</summary>
    public required string TaskType { get; set; }
    /// <summary>Up to 200 characters. Not encrypted and shown in notifications: keep sensitive data out of it.</summary>
    public string? Title { get; set; }
    /// <summary>The task type's fields, up to 64 KB: a <c>JsonObject</c>, or your own type through <c>JsonSerializer.SerializeToNode(value, options)</c>.</summary>
    public JsonNode? Payload { get; set; }
    /// <summary>A public https URL that receives the decision.</summary>
    public string? CallbackUrl { get; set; }
    /// <summary>1 to 525600.</summary>
    public int? DeadlineMinutes { get; set; }
    /// <summary>The id of a human of the workspace who gets the task first.</summary>
    public string? Owner { get; set; }
    /// <summary>Only for a task type with open steps: the human of each open step.</summary>
    public IReadOnlyList<Approver>? Approvers { get; set; }
    /// <summary>Only for a task type with <see cref="TaskType.ChainOverride"/>: this task's own chain, 1 to 10 steps. Not with <see cref="Approvers"/> or <see cref="Owner"/>.</summary>
    public IReadOnlyList<ChainStep>? Chain { get; set; }
    /// <summary><c>normal</c> (the default) or <c>high</c>: marked in the app and in email subjects; it never changes a timer.</summary>
    public string? Urgency { get; set; }
    /// <summary>Files for the people answering to download, up to 10, in the order shown: ids from <see cref="ITaskToHumanClient.UploadAttachmentAsync"/>, or <see cref="FileUpload"/>s that are uploaded first.</summary>
    public IReadOnlyList<TaskFileInput>? Files { get; set; }
}

/// <summary>The human of one open step: by id (preferred) or by email address, never both.</summary>
public sealed class Approver
{
    /// <summary>The step's number in the task type's chain, from 1.</summary>
    public required int Step { get; set; }
    /// <summary>The human's id.</summary>
    public string? Human { get; set; }
    /// <summary>The email address of exactly one active human of the workspace.</summary>
    public string? Email { get; set; }
}

/// <summary>One step of a task's own chain: one human (<see cref="Human"/> or <see cref="Email"/>), or a consensus step (<see cref="Approvers"/> and <see cref="ApprovalsNeeded"/>).</summary>
public sealed class ChainStep
{
    /// <summary>The human's id.</summary>
    public string? Human { get; set; }
    /// <summary>The email address of exactly one active human of the workspace.</summary>
    public string? Email { get; set; }
    /// <summary>A consensus step: 2 to 10 different people.</summary>
    public IReadOnlyList<ChainApprover>? Approvers { get; set; }
    /// <summary>A consensus step: how many approvals decide it, from 2 to the number of approvers.</summary>
    public int? ApprovalsNeeded { get; set; }
    /// <summary>How long the step waits for an answer before the task moves on, in seconds: your plan's minimum to 604800.</summary>
    public required int WaitSeconds { get; set; }
    /// <summary>A reminder at half the wait. The API's default is true.</summary>
    public bool? Remind { get; set; }
}

/// <summary>One person of a consensus step in a task's own chain: by id (preferred) or by email address, never both.</summary>
public sealed class ChainApprover
{
    /// <summary>The human's id.</summary>
    public string? Human { get; set; }
    /// <summary>The email address of exactly one active human of the workspace.</summary>
    public string? Email { get; set; }
    /// <summary>True: this person's answer decides the step whatever the others say. The API's default is false.</summary>
    public bool? CanDecideAlone { get; set; }
}

/// <summary>A file to upload: its name (the type is checked by name and content) and its bytes, kept in memory so that a retry can send them again.</summary>
/// <param name="name">The file name, such as <c>contract.pdf</c>.</param>
/// <param name="content">The bytes; a <c>byte[]</c> converts by itself. Do not change them while the call runs.</param>
public sealed class FileUpload(string name, ReadOnlyMemory<byte> content)
{
    /// <summary>The file name.</summary>
    public string Name { get; } = name;
    /// <summary>The bytes.</summary>
    public ReadOnlyMemory<byte> Content { get; } = content;
}

/// <summary>A file of <see cref="CreateTaskRequest.Files"/>: the id of an uploaded file or a <see cref="FileUpload"/>. Both convert by themselves.</summary>
public sealed class TaskFileInput
{
    private TaskFileInput(string? id, FileUpload? upload) => (Id, Upload) = (id, upload);

    /// <summary>The id of an uploaded file; null when this is a file to upload.</summary>
    public string? Id { get; }
    /// <summary>A file to upload first; null when this is an id.</summary>
    public FileUpload? Upload { get; }

    /// <summary>The id of an uploaded file (<see cref="StagedFile.Id"/>).</summary>
    public static implicit operator TaskFileInput(string id) => new(id ?? throw new ArgumentNullException(nameof(id)), null);
    /// <summary>A file that the create call uploads first.</summary>
    public static implicit operator TaskFileInput(FileUpload upload) => new(null, upload ?? throw new ArgumentNullException(nameof(upload)));
}

/// <summary>The filters and the page of a task list.</summary>
public sealed class ListTasksParams
{
    /// <summary>One of <see cref="TaskStates"/>.</summary>
    public string? State { get; set; }
    /// <summary>A task type's key.</summary>
    public string? TaskType { get; set; }
    /// <summary>Created at or after this time.</summary>
    public DateTimeOffset? CreatedAfter { get; set; }
    /// <summary>Created before this time.</summary>
    public DateTimeOffset? CreatedBefore { get; set; }
    /// <summary>Only finished tasks whose <see cref="HumanTask.FinishedAt"/> is at or after this time, oldest finished first. When you poll, subtract a margin (for example one minute) from the latest time you have seen and skip the ids you already handled.</summary>
    public DateTimeOffset? FinishedAfter { get; set; }
    /// <summary><c>details</c>, only with <see cref="FinishedAfter"/>: every task as a single read returns it, at most 25 per page.</summary>
    public string? Expand { get; set; }
    /// <summary>The <see cref="TaskList.NextCursor"/> of the page before, with the same filters.</summary>
    public string? Cursor { get; set; }
    /// <summary>1 to 100, default 50.</summary>
    public int? Limit { get; set; }
}

/// <summary>The page of a task type list.</summary>
public sealed class ListTaskTypesParams
{
    /// <summary>1 to 100, default 50.</summary>
    public int? Limit { get; set; }
    /// <summary>The <see cref="TaskTypeList.NextCursor"/> of the page before.</summary>
    public string? Cursor { get; set; }
}

/// <summary>The filter and the page of a human list.</summary>
public sealed class ListHumansParams
{
    /// <summary>Only the members of this human group (a group id from a task type's step).</summary>
    public string? Group { get; set; }
    /// <summary>1 to 100, default 50.</summary>
    public int? Limit { get; set; }
    /// <summary>The <see cref="HumanList.NextCursor"/> of the page before.</summary>
    public string? Cursor { get; set; }
}

/// <summary>How <see cref="ITaskToHumanClient.WaitForDecisionAsync"/> waits.</summary>
public sealed class WaitOptions
{
    /// <summary>When to give up. Default 10 minutes.</summary>
    public TimeSpan Timeout { get; set; } = TimeSpan.FromMinutes(10);
    /// <summary>The first wait between checks. Default 5 seconds.</summary>
    public TimeSpan InitialInterval { get; set; } = TimeSpan.FromSeconds(5);
    /// <summary>Waits double up to this. Default 60 seconds.</summary>
    public TimeSpan MaxInterval { get; set; } = TimeSpan.FromSeconds(60);
}
