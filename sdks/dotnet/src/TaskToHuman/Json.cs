using System.Diagnostics.CodeAnalysis;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using System.Text.Json.Serialization.Metadata;

namespace TaskToHuman;

/// <summary>The JSON of the wire, generated at build time (no reflection): snake_case names, nulls left out, unknown properties ignored.</summary>
[JsonSourceGenerationOptions(PropertyNamingPolicy = JsonKnownNamingPolicy.SnakeCaseLower, DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull)]
[JsonSerializable(typeof(CreateTaskBody))]
[JsonSerializable(typeof(HumanTask))]
[JsonSerializable(typeof(TaskList))]
[JsonSerializable(typeof(StagedFile))]
[JsonSerializable(typeof(TaskType))]
[JsonSerializable(typeof(TaskTypeList))]
[JsonSerializable(typeof(HumanList))]
[JsonSerializable(typeof(Me))]
[JsonSerializable(typeof(PlanEntitlements))]
[JsonSerializable(typeof(Problem))]
[JsonSerializable(typeof(CallbackTask))]
[JsonSerializable(typeof(OAuthMetadata))]
[JsonSerializable(typeof(OAuthTokenAnswer))]
[JsonSerializable(typeof(OAuthErrorAnswer))]
[JsonSerializable(typeof(OAuthRegistrationBody))]
[JsonSerializable(typeof(OAuthRegistration))]
internal sealed partial class ApiJson : JsonSerializerContext;

/// <summary>The body of POST /v1/tasks: a <see cref="CreateTaskRequest"/> whose files are ids.</summary>
internal sealed record CreateTaskBody(
    string TaskType, string? Title, JsonNode? Payload, string? CallbackUrl, int? DeadlineMinutes, string? Owner,
    IReadOnlyList<Approver>? Approvers, IReadOnlyList<ChainStep>? Chain, string? Urgency, IReadOnlyList<string>? Files);

internal static class JsonHelp
{
    public const string Reflection = "Reads your type with reflection. In a trimmed or AOT app, use the overload that takes a JsonTypeInfo.";

    [RequiresUnreferencedCode(Reflection), RequiresDynamicCode(Reflection)]
    public static T? Read<T>(JsonElement? json, JsonSerializerOptions? options) =>
        json is { } value ? value.Deserialize<T>(options) : default;

    public static T? Read<T>(JsonElement? json, JsonTypeInfo<T> typeInfo) =>
        json is { } value ? value.Deserialize(typeInfo) : default;

    /// <summary>The parsed JSON, or null when it is not JSON of this shape.</summary>
    public static T? TryParse<T>(ReadOnlySpan<byte> json, JsonTypeInfo<T> typeInfo) where T : class
    {
        try
        {
            return JsonSerializer.Deserialize(json, typeInfo);
        }
        catch (JsonException)
        {
            return null;
        }
    }
}
