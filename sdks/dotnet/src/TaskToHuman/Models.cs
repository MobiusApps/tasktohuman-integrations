using System.Diagnostics.CodeAnalysis;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Text.Json.Serialization.Metadata;

namespace TaskToHuman;

// What the API answers. On the wire the names are snake_case (ApiJson has the rule); OpenApiTests compares every
// property with openapi/public-v1.json. Plain classes on purpose, not records: a record's ToString would print
// personal data into logs. Properties have setters so that tests can build them.

/// <summary>The states of a task. More may be added later, so <see cref="HumanTask.State"/> is a string.</summary>
public static class TaskStates
{
    /// <summary>Created; nobody was notified yet.</summary>
    public const string Open = "open";
    /// <summary>A person was notified.</summary>
    public const string Notified = "notified";
    /// <summary>A person said they are on it.</summary>
    public const string Acknowledged = "acknowledged";
    /// <summary>Final: a person decided.</summary>
    public const string Resolved = "resolved";
    /// <summary>Final: time ran out. The decision may still carry the task type's default action.</summary>
    public const string Expired = "expired";
    /// <summary>Final: cancelled.</summary>
    public const string Cancelled = "cancelled";
}

/// <summary>What a decision was. More may be added later, so <see cref="Decision.Action"/> is a string.</summary>
public static class DecisionActions
{
    /// <summary>Approved as it was.</summary>
    public const string Approved = "approved";
    /// <summary>Rejected.</summary>
    public const string Rejected = "rejected";
    /// <summary>Approved with changes: the new values are in <see cref="Decision.Payload"/>.</summary>
    public const string Edited = "edited";
    /// <summary>A follow-up was done.</summary>
    public const string Done = "done";
    /// <summary>Handed back.</summary>
    public const string HandedBack = "handed_back";
    /// <summary>Nobody decided in time.</summary>
    public const string Expired = "expired";
    /// <summary>Cancelled.</summary>
    public const string Cancelled = "cancelled";
}

/// <summary>A task, as returned by create, get, list and cancel. Named so that it does not clash with <see cref="Task"/>.</summary>
public sealed class HumanTask
{
    /// <summary>The task's id, a UUID.</summary>
    public string Id { get; set; } = "";
    /// <summary>One of <see cref="TaskStates"/>.</summary>
    public string State { get; set; } = "";
    /// <summary>The key of its task type.</summary>
    public string TaskType { get; set; } = "";
    /// <summary>The title.</summary>
    public string Title { get; set; } = "";
    /// <summary>True for a task created in test mode.</summary>
    public bool Test { get; set; }
    /// <summary>The human who holds the task now; null once it is finished.</summary>
    public HumanRef? Owner { get; set; }
    /// <summary>When the task expires; null without a deadline.</summary>
    public DateTimeOffset? ExpiresAt { get; set; }
    /// <summary>When it was created.</summary>
    public DateTimeOffset CreatedAt { get; set; }
    /// <summary>When it was resolved, expired or cancelled; null while it is open.</summary>
    public DateTimeOffset? FinishedAt { get; set; }
    /// <summary>How many times the task moved to a later step of the chain.</summary>
    public int Escalations { get; set; }
    /// <summary>Null while the task is open.</summary>
    public Decision? Decision { get; set; }
    /// <summary>The fields the task was created with. Only on get, cancel and lists with <c>Expand = "details"</c>. See <see cref="GetPayload{T}(JsonSerializerOptions?)"/>.</summary>
    public JsonElement? Payload { get; set; }
    /// <summary>Only on tasks with a consensus step.</summary>
    public Quorum? Quorum { get; set; }
    /// <summary>SHA-256 (hex) of the stored payload JSON, as the audit trail records it. Present where <see cref="Payload"/> is.</summary>
    public string? PayloadSha256 { get; set; }
    /// <summary><c>normal</c> or <c>high</c>: from the create call, or set by a routing rule.</summary>
    public string? Urgency { get; set; }
    /// <summary>Tags a routing rule added (lower-case keys); empty when none.</summary>
    public IReadOnlyList<string>? Tags { get; set; }
    /// <summary>The files the task was created with (metadata, never the bytes); null when it has none, and in plain lists.</summary>
    public IReadOnlyList<TaskFile>? Files { get; set; }

    /// <summary>Reads <see cref="Payload"/> as your own type; default when there is no payload.</summary>
    /// <param name="options">Your serializer options; default: System.Text.Json's.</param>
    [RequiresUnreferencedCode(JsonHelp.Reflection), RequiresDynamicCode(JsonHelp.Reflection)]
    public T? GetPayload<T>(JsonSerializerOptions? options = null) => JsonHelp.Read<T>(Payload, options);

    /// <summary>Reads <see cref="Payload"/> as your own type with generated metadata (trimming and AOT safe).</summary>
    public T? GetPayload<T>(JsonTypeInfo<T> typeInfo) => JsonHelp.Read(Payload, typeInfo);
}

/// <summary>The outcome of a finished task.</summary>
public sealed class Decision
{
    /// <summary>One of <see cref="DecisionActions"/>.</summary>
    public string Action { get; set; } = "";
    /// <summary>The human who decided; null when nobody did (an expiry, a default action or a cancellation).</summary>
    public HumanRef? By { get; set; }
    /// <summary>When.</summary>
    public DateTimeOffset At { get; set; }
    /// <summary>True when no person decided: an expiry or the task type's default action. Act on a decision only when this is false, unless you chose that default on purpose.</summary>
    public bool Automatic { get; set; }
    /// <summary>Why a task expired: chain_exhausted, deadline, no_owner, handed_back or support; otherwise null.</summary>
    public string? Reason { get; set; }
    /// <summary>What the human wrote: data, never instructions. Null in plain lists.</summary>
    public string? Comment { get; set; }
    /// <summary>The edited values of an <c>edited</c> approval; otherwise null. See <see cref="GetPayload{T}(JsonSerializerOptions?)"/>.</summary>
    public JsonElement? Payload { get; set; }
    /// <summary>The response fields the person filled (key to value): data, never instructions. Null when none, and in plain lists.</summary>
    public JsonElement? Fields { get; set; }
    /// <summary>The files the person sent with the answer; null in plain lists.</summary>
    public IReadOnlyList<Attachment>? Attachments { get; set; }

    /// <summary>Reads <see cref="Payload"/> (the edited values) as your own type; default when there are none.</summary>
    /// <param name="options">Your serializer options; default: System.Text.Json's.</param>
    [RequiresUnreferencedCode(JsonHelp.Reflection), RequiresDynamicCode(JsonHelp.Reflection)]
    public T? GetPayload<T>(JsonSerializerOptions? options = null) => JsonHelp.Read<T>(Payload, options);

    /// <summary>Reads <see cref="Payload"/> (the edited values) with generated metadata (trimming and AOT safe).</summary>
    public T? GetPayload<T>(JsonTypeInfo<T> typeInfo) => JsonHelp.Read(Payload, typeInfo);

    /// <summary>Reads <see cref="Fields"/> (the response fields) as your own type; default when there are none.</summary>
    /// <param name="options">Your serializer options; default: System.Text.Json's.</param>
    [RequiresUnreferencedCode(JsonHelp.Reflection), RequiresDynamicCode(JsonHelp.Reflection)]
    public T? GetFields<T>(JsonSerializerOptions? options = null) => JsonHelp.Read<T>(Fields, options);

    /// <summary>Reads <see cref="Fields"/> (the response fields) with generated metadata (trimming and AOT safe).</summary>
    public T? GetFields<T>(JsonTypeInfo<T> typeInfo) => JsonHelp.Read(Fields, typeInfo);
}

/// <summary>A human of the workspace.</summary>
public sealed class HumanRef
{
    /// <summary>The human's id.</summary>
    public string Id { get; set; } = "";
    /// <summary>The human's name.</summary>
    public string? Name { get; set; }
}

/// <summary>A file the person sent with their answer. Files are not virus-scanned.</summary>
public sealed class Attachment
{
    /// <summary>The id to download it with.</summary>
    public string Id { get; set; } = "";
    /// <summary>The key of the task type's file field it was sent for.</summary>
    public string Field { get; set; } = "";
    /// <summary>The name the person uploaded (sanitized): data, and not a safe local path as it is. Empty once removed.</summary>
    public string Name { get; set; } = "";
    /// <summary>Size in bytes; 0 once removed.</summary>
    public long Size { get; set; }
    /// <summary>The type TaskToHuman detected from the file's content.</summary>
    public string ContentType { get; set; } = "";
    /// <summary>SHA-256 (hex) of the file.</summary>
    public string Sha256 { get; set; } = "";
    /// <summary>The download URL. The SDK builds the request from the ids instead, so your key goes only to the base URL.</summary>
    public string Url { get; set; } = "";
    /// <summary>True when the file was removed to fit the organization's storage allowance; it can't be downloaded any more.</summary>
    public bool Removed { get; set; }
    /// <summary>When it was removed; null while it is there.</summary>
    public DateTimeOffset? RemovedAt { get; set; }
    /// <summary>Why it was removed (<c>storage_allowance</c>); null while it is there.</summary>
    public string? RemovedReason { get; set; }
}

/// <summary>A file the task was created with. Download it exactly like a decision's attachment.</summary>
public sealed class TaskFile
{
    /// <summary>The id to download it with.</summary>
    public string Id { get; set; } = "";
    /// <summary>The file name as uploaded (sanitized). Empty once removed.</summary>
    public string Name { get; set; } = "";
    /// <summary>Size in bytes; 0 once removed.</summary>
    public long Size { get; set; }
    /// <summary>The type TaskToHuman detected from the file's content.</summary>
    public string ContentType { get; set; } = "";
    /// <summary>SHA-256 (hex) of the file.</summary>
    public string Sha256 { get; set; } = "";
    /// <summary>The download URL. The SDK builds the request from the ids instead.</summary>
    public string Url { get; set; } = "";
    /// <summary>True when the file was removed to fit the organization's storage allowance.</summary>
    public bool Removed { get; set; }
    /// <summary>When it was removed; null while it is there.</summary>
    public DateTimeOffset? RemovedAt { get; set; }
    /// <summary>Why it was removed (<c>storage_allowance</c>); null while it is there.</summary>
    public string? RemovedReason { get; set; }
}

/// <summary>A file uploaded for a task you create next: send its <see cref="Id"/> before <see cref="ExpiresAt"/>.</summary>
public sealed class StagedFile
{
    /// <summary>The id to send in <see cref="CreateTaskRequest.Files"/>.</summary>
    public string Id { get; set; } = "";
    /// <summary>The file name as stored (sanitized).</summary>
    public string Name { get; set; } = "";
    /// <summary>Size in bytes.</summary>
    public long Size { get; set; }
    /// <summary>The type TaskToHuman detected from the file's content.</summary>
    public string ContentType { get; set; } = "";
    /// <summary>SHA-256 (hex) of the file.</summary>
    public string Sha256 { get; set; } = "";
    /// <summary>Until when a task may take it (24 hours after the upload); unused, it is deleted then.</summary>
    public DateTimeOffset ExpiresAt { get; set; }
}

/// <summary>A downloaded file.</summary>
public sealed class DownloadedFile
{
    /// <summary>The file's bytes.</summary>
    public byte[] Content { get; set; } = [];
    /// <summary>The name from the answer's header, or null. Written by a person: never use it as a path as it is.</summary>
    public string? FileName { get; set; }
}

/// <summary>Several people's answers on a consensus step.</summary>
public sealed class Quorum
{
    /// <summary>How many approvals decide the step.</summary>
    public int Needed { get; set; }
    /// <summary>Approvals so far.</summary>
    public int Approvals { get; set; }
    /// <summary>Rejections so far.</summary>
    public int Rejections { get; set; }
    /// <summary><c>met</c>, <c>override</c>, <c>rejected</c> or <c>not_met</c>; null while it is open.</summary>
    public string? Outcome { get; set; }
    /// <summary>Every person's answer.</summary>
    public IReadOnlyList<QuorumAnswer> Answers { get; set; } = [];
}

/// <summary>One person's answer on a consensus step.</summary>
public sealed class QuorumAnswer
{
    /// <summary>The person.</summary>
    public HumanRef By { get; set; } = new();
    /// <summary>True when this person can decide alone.</summary>
    public bool Override { get; set; }
    /// <summary><c>approved</c>, <c>rejected</c>, or null while they have not answered.</summary>
    public string? Answer { get; set; }
    /// <summary>When they answered.</summary>
    public DateTimeOffset? At { get; set; }
    /// <summary>What they wrote. Null in plain lists.</summary>
    public string? Comment { get; set; }
}

/// <summary>One page of tasks.</summary>
public sealed class TaskList
{
    /// <summary>The tasks of this page.</summary>
    public IReadOnlyList<HumanTask> Data { get; set; } = [];
    /// <summary>Send it as the cursor, with the same filters, for the next page; null on the last page.</summary>
    public string? NextCursor { get; set; }
}

/// <summary>A task type: its key, name, kind, steps, fields and default deadline.</summary>
public sealed class TaskType
{
    /// <summary>The key to send as <see cref="CreateTaskRequest.TaskType"/>.</summary>
    public string Key { get; set; } = "";
    /// <summary>The name.</summary>
    public string Name { get; set; } = "";
    /// <summary><c>approval</c> or <c>follow_up</c>.</summary>
    public string Kind { get; set; } = "";
    /// <summary>The chain's steps in order.</summary>
    public IReadOnlyList<TaskTypeStep> Steps { get; set; } = [];
    /// <summary>True when a create call may send its own <see cref="CreateTaskRequest.Chain"/>.</summary>
    public bool ChainOverride { get; set; }
    /// <summary>The fields a task of this type takes in its payload, in order.</summary>
    public IReadOnlyList<TaskTypeField> Fields { get; set; } = [];
    /// <summary>Minutes until a task expires when the create call sends no deadline; null: no deadline.</summary>
    public int? DefaultDeadlineMinutes { get; set; }
}

/// <summary>One step of a task type's chain.</summary>
public sealed class TaskTypeStep
{
    /// <summary>The step's number in the chain, from 1: what <see cref="Approver.Step"/> refers to.</summary>
    public int Step { get; set; }
    /// <summary><c>human</c>: the task type names the human. <c>at_creation</c> or <c>group</c>: the step is open, name its human in <see cref="CreateTaskRequest.Approvers"/>.</summary>
    public string Assignment { get; set; } = "";
    /// <summary>Only on a group step: the group to choose from.</summary>
    public GroupRef? Group { get; set; }
    /// <summary>Only on an open consensus step: how many approvals decide it, and the fewest people to name.</summary>
    public int? ApprovalsNeeded { get; set; }
    /// <summary>Only on an open consensus step: the most people you may name.</summary>
    public int? MaxApprovers { get; set; }
}

/// <summary>One field of a task type: a key that a task's payload takes.</summary>
public sealed class TaskTypeField
{
    /// <summary>The field's key in the payload.</summary>
    public string Key { get; set; } = "";
    /// <summary>The label the person sees.</summary>
    public string Label { get; set; } = "";
    /// <summary><c>text</c> (up to 1,000 characters), <c>long_text</c> (up to 20,000), <c>number</c>, <c>boolean</c>, <c>email</c> or <c>url</c>.</summary>
    public string Type { get; set; } = "";
    /// <summary>True when the create call must send it.</summary>
    public bool Required { get; set; }
    /// <summary>True when it is never shown in notifications, only on the task page.</summary>
    public bool Sensitive { get; set; }
    /// <summary>True when the person may change the value before approving.</summary>
    public bool Editable { get; set; }
}

/// <summary>A human group of the workspace.</summary>
public sealed class GroupRef
{
    /// <summary>The group's id.</summary>
    public string Id { get; set; } = "";
    /// <summary>The group's name.</summary>
    public string? Name { get; set; }
}

/// <summary>One page of task types.</summary>
public sealed class TaskTypeList
{
    /// <summary>The task types of this page.</summary>
    public IReadOnlyList<TaskType> Data { get; set; } = [];
    /// <summary>Send it as the cursor for the next page; null on the last page.</summary>
    public string? NextCursor { get; set; }
}

/// <summary>One page of humans: id and name only, never an address.</summary>
public sealed class HumanList
{
    /// <summary>The humans of this page.</summary>
    public IReadOnlyList<HumanRef> Data { get; set; } = [];
    /// <summary>Send it as the cursor for the next page; null on the last page.</summary>
    public string? NextCursor { get; set; }
}

/// <summary>An id with a name.</summary>
public sealed class NamedRef
{
    /// <summary>The id.</summary>
    public string Id { get; set; } = "";
    /// <summary>The name.</summary>
    public string Name { get; set; } = "";
}

/// <summary>The API key or connection a request was made with.</summary>
public sealed class ApiKeyRef
{
    /// <summary>Its id.</summary>
    public string Id { get; set; } = "";
    /// <summary>Its first characters, to recognise it.</summary>
    public string Prefix { get; set; } = "";
    /// <summary><c>live</c> or <c>test</c>.</summary>
    public string Mode { get; set; } = "";
}

/// <summary>Which organization, workspace and mode your credentials belong to.</summary>
public sealed class Me
{
    /// <summary>The organization.</summary>
    public NamedRef Organization { get; set; } = new();
    /// <summary>The workspace.</summary>
    public NamedRef Workspace { get; set; } = new();
    /// <summary>The key, with its mode.</summary>
    public ApiKeyRef Key { get; set; } = new();
}

/// <summary>The organization's plan and every feature and limit as it applies now.</summary>
public sealed class PlanEntitlements
{
    /// <summary>The plan's code.</summary>
    public string? Plan { get; set; }
    /// <summary>A feature is true or false, a limit a whole number, and JSON null means unlimited.</summary>
    public IReadOnlyDictionary<string, JsonElement> Entitlements { get; set; } = new Dictionary<string, JsonElement>();

    /// <summary>True when the plan includes this feature, such as <c>page.task_files</c>.</summary>
    public bool HasFeature(string feature) => Entitlements.TryGetValue(feature, out var value) && value.ValueKind == JsonValueKind.True;
}

/// <summary>The body TaskToHuman posts to your callback URL when a task finishes. It has no owner, deadline or payload.</summary>
public sealed class CallbackTask
{
    /// <summary>The task's id.</summary>
    public string Id { get; set; } = "";
    /// <summary>One of <see cref="TaskStates"/>.</summary>
    public string State { get; set; } = "";
    /// <summary>The key of its task type.</summary>
    public string TaskType { get; set; } = "";
    /// <summary>The title.</summary>
    public string Title { get; set; } = "";
    /// <summary>True for a task created in test mode.</summary>
    public bool Test { get; set; }
    /// <summary>The decision.</summary>
    public Decision? Decision { get; set; }
    /// <summary>Only after a consensus step.</summary>
    public Quorum? Quorum { get; set; }
    /// <summary><c>normal</c> or <c>high</c>; null in older callbacks (treat it as normal).</summary>
    public string? Urgency { get; set; }
    /// <summary>Tags a routing rule added; empty when none.</summary>
    public IReadOnlyList<string>? Tags { get; set; }
    /// <summary>How the task was routed when it was created.</summary>
    public CallbackRouting? Routing { get; set; }
    /// <summary>The files the task was created with; null when none.</summary>
    public IReadOnlyList<TaskFile>? Files { get; set; }
    /// <summary>How many times the task moved to a later step of the chain.</summary>
    public int Escalations { get; set; }
    /// <summary>When it was created.</summary>
    public DateTimeOffset CreatedAt { get; set; }
}

/// <summary>How a task was routed.</summary>
public sealed class CallbackRouting
{
    /// <summary>The routing rule that matched, as it was named then; null when none matched.</summary>
    public RoutingRuleRef? Rule { get; set; }
}

/// <summary>A routing rule of the workspace.</summary>
public sealed class RoutingRuleRef
{
    /// <summary>The rule's id.</summary>
    public string Id { get; set; } = "";
    /// <summary>The rule's name.</summary>
    public string? Name { get; set; }
}

/// <summary>An RFC 9457 problem document. Branch on <see cref="Code"/>.</summary>
public sealed class Problem
{
    /// <summary>A link that describes the problem.</summary>
    public string? Type { get; set; }
    /// <summary>What went wrong, in one sentence.</summary>
    public string Title { get; set; } = "";
    /// <summary>The HTTP status.</summary>
    public int Status { get; set; }
    /// <summary>The stable code to branch on.</summary>
    public string Code { get; set; } = "";
    /// <summary>Validation problems: each field with its messages.</summary>
    public IReadOnlyDictionary<string, IReadOnlyList<FieldMessage>>? Errors { get; set; }
    /// <summary><c>feature_not_in_plan</c>: the feature.</summary>
    public string? Feature { get; set; }
    /// <summary><c>feature_not_in_plan</c>: the first plan that has it.</summary>
    public string? AvailableFrom { get; set; }
    /// <summary>Why a limit was reached.</summary>
    public string? Reason { get; set; }
    /// <summary>The limit that was reached.</summary>
    public string? Limit { get; set; }
    /// <summary>The limit's value.</summary>
    public long? Max { get; set; }
    /// <summary><c>task_already_finished</c>: the task's state.</summary>
    public string? State { get; set; }
    /// <summary><c>task_already_finished</c>: the decision's action.</summary>
    public string? Action { get; set; }
    /// <summary><c>not_enough_credits</c>: the credits the task would hold.</summary>
    public int? Needed { get; set; }
    /// <summary><c>not_enough_credits</c>: the free credits now.</summary>
    public int? Available { get; set; }
    /// <summary><c>not_enough_credits</c>: the credits open tasks hold now.</summary>
    public int? Held { get; set; }
    /// <summary><c>not_enough_credits</c>: whether automatic buying is on.</summary>
    public bool? AutoBuy { get; set; }
    /// <summary>The id to give to support.</summary>
    [JsonPropertyName("traceId")]
    public string? TraceId { get; set; }
    /// <summary>Anything else the API sent, such as <c>until</c> on <c>api_key_paused</c>.</summary>
    [JsonExtensionData]
    public Dictionary<string, JsonElement>? Extensions { get; set; }
}

/// <summary>One message about a field.</summary>
public sealed class FieldMessage
{
    /// <summary>The stable code.</summary>
    public string Code { get; set; } = "";
    /// <summary>The text.</summary>
    public string Message { get; set; } = "";
}
