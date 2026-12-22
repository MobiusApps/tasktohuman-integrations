using System.Reflection;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;

namespace TaskToHuman.Tests;

/// <summary>Drift check: the SDK's types and operations against openapi/public-v1.json. When the API changes, this names what must follow.</summary>
public class OpenApiTests
{
    private static readonly JsonNode Spec = Repo.Json("openapi/public-v1.json");

    public static TheoryData<string, Type> Schemas => new()
    {
        { "PublicTaskView", typeof(HumanTask) },
        { "PublicDecisionView", typeof(Decision) },
        { "PublicAttachmentView", typeof(Attachment) },
        { "PublicTaskFileView", typeof(TaskFile) },
        { "PublicStagedFileView", typeof(StagedFile) },
        { "PublicHumanRef", typeof(HumanRef) },
        { "PublicQuorumView", typeof(Quorum) },
        { "PublicQuorumAnswerView", typeof(QuorumAnswer) },
        { "PublicTaskList", typeof(TaskList) },
        { "PublicTaskTypeList", typeof(TaskTypeList) },
        { "PublicTaskTypeView", typeof(TaskType) },
        { "PublicTaskTypeField", typeof(TaskTypeField) },
        { "PublicStepView", typeof(TaskTypeStep) },
        { "PublicGroupRef", typeof(GroupRef) },
        { "PublicHumanList", typeof(HumanList) },
        { "CreateTaskBody", typeof(CreateTaskBody) },
        { "PublicProblem", typeof(Problem) },
        { "PublicFieldMessage", typeof(FieldMessage) },
        { "ApiKeyMeResponse", typeof(Me) },
        { "NamedRef", typeof(NamedRef) },
        { "ApiKeyRef", typeof(ApiKeyRef) },
        { "PublicEntitlementsResponse", typeof(PlanEntitlements) },
    };

    [Theory]
    [MemberData(nameof(Schemas))]
    public void Types_have_the_schemas_properties_and_nullability(string schema, Type type)
    {
        var json = Spec["components"]!["schemas"]![schema]!;
        var required = (json["required"]?.AsArray() ?? []).Select(n => n!.ToString()).ToHashSet();
        var expected = json["properties"]!.AsObject()
            .ToDictionary(p => p.Key, p => !required.Contains(p.Key) || Nullable(p.Value!));
        // The API leaves removed out for false; the SDK reads that as false. It types task_type as nullable, only to refuse null.
        expected.Remove("removed", out var removed);
        if (removed)
        {
            expected["removed"] = false;
        }

        if (schema == "CreateTaskBody")
        {
            expected["task_type"] = false;
        }

        Assert.Equal(expected.OrderBy(p => p.Key), Properties(type).OrderBy(p => p.Key));
    }

    [Fact]
    public void Approvers_and_chain_steps_have_the_schemas_properties()
    {
        var body = Spec["components"]!["schemas"]!["CreateTaskBody"]!["properties"]!;
        AssertKeys(Resolve(body["approvers"]!["items"]!), typeof(Approver));
        var step = Resolve(body["chain"]!["items"]!);
        AssertKeys(step, typeof(ChainStep));
        AssertKeys(Resolve(step["properties"]!["approvers"]!["items"]!), typeof(ChainApprover));

        static void AssertKeys(JsonNode schema, Type type) =>
            Assert.Equal(schema["properties"]!.AsObject().Select(p => p.Key).Order(), Properties(type).Keys.Order());
    }

    [Theory]
    [InlineData("/v1/tasks", typeof(ListTasksParams))]
    [InlineData("/v1/task-types", typeof(ListTaskTypesParams))]
    [InlineData("/v1/humans", typeof(ListHumansParams))]
    public void List_parameters_match(string path, Type type)
    {
        var query = Spec["paths"]![path]!["get"]!["parameters"]!.AsArray().Where(p => p!["in"]!.ToString() == "query").Select(p => p!["name"]!.ToString());
        Assert.Equal(query.Order(), Properties(type).Keys.Order());
    }

    [Fact]
    public void The_client_covers_every_operation()
    {
        var operations = Spec["paths"]!.AsObject().SelectMany(p => p.Value!.AsObject()).Select(o => o.Value!["operationId"]?.ToString()).OfType<string>()
            // The no-code door: a secret URL, no credentials.
            .Where(id => id != "createTaskFromWebhook")
            .Select(id => (id == "uploadTaskFile" ? "UploadAttachment" : char.ToUpperInvariant(id[0]) + id[1..]) + "Async");
        var extra = new[] { "ListAllTasksAsync", "WaitForDecisionAsync" };
        Assert.Equal(operations.Concat(extra).Order(), typeof(ITaskToHumanClient).GetMethods().Select(m => m.Name).Order());
    }

    /// <summary>Wire name to whether it can be null.</summary>
    private static Dictionary<string, bool> Properties(Type type)
    {
        var nullability = new NullabilityInfoContext();
        return type.GetProperties(BindingFlags.Public | BindingFlags.Instance)
            .Where(p => p.GetCustomAttribute<JsonExtensionDataAttribute>() is null)
            .ToDictionary(
                p => p.GetCustomAttribute<JsonPropertyNameAttribute>()?.Name ?? JsonNamingPolicy.SnakeCaseLower.ConvertName(p.Name),
                p => nullability.Create(p).ReadState == NullabilityState.Nullable);
    }

    private static bool Nullable(JsonNode schema) =>
        (schema["type"] is JsonArray types && types.Any(t => t!.ToString() == "null")) ||
        (schema["oneOf"] is JsonArray any && any.Any(s => s!["type"]?.ToString() == "null"));

    private static JsonNode Resolve(JsonNode schema)
    {
        var one = (schema["oneOf"] as JsonArray)?.First(s => s!["type"]?.ToString() != "null") ?? schema;
        return one["$ref"] is { } reference ? Spec["components"]!["schemas"]![reference.ToString().Split('/')[^1]]! : one;
    }
}
