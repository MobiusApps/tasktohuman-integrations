using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;

namespace TaskToHuman.Tests;

/// <summary>The shared vectors of fixtures/callback-signature.json.</summary>
public class CallbackVerifierTests
{
    private static readonly JsonNode V = Repo.Json("fixtures/callback-signature.json");
    private static readonly string Body = V["body"]!.ToString();
    private static readonly string Header = V["header"]!.ToString();
    private static readonly string Secret = V["secret"]!.ToString();
    private static readonly long T = V["t"]!.GetValue<long>();

    private sealed class At(long seconds) : TimeProvider
    {
        public override DateTimeOffset GetUtcNow() => DateTimeOffset.FromUnixTimeSeconds(seconds);
    }

    private static CallbackTask Verify(string? header = null, string? body = null, string[]? secrets = null, long offset = 0) =>
        CallbackVerifier.Verify(Encoding.UTF8.GetBytes(body ?? Body), header ?? Header, secrets ?? [Secret], timeProvider: new At(T + offset));

    private static string Sign(string body) =>
        $"t={T},v1={Convert.ToHexString(HMACSHA256.HashData(Encoding.UTF8.GetBytes(Secret), Encoding.UTF8.GetBytes($"{T}.{body}"))).ToLowerInvariant()}";

    [Fact]
    public void Accepts_the_vector_and_returns_the_whole_body()
    {
        var task = CallbackVerifier.Verify(Encoding.UTF8.GetBytes(Body), Header, Secret, timeProvider: new At(T));
        SameJson.Assert(JsonNode.Parse(Body)!, task);
        Assert.Equal(("Ana", "Refunds over 200"), (task.Decision!.By!.Name, task.Routing!.Rule!.Name));
    }

    [Fact]
    public void Accepts_a_rotation_the_edge_of_the_tolerance_spaces_and_unknown_parts()
    {
        var rotation = V["header_rotation"]!.ToString();
        Verify(rotation);
        Verify(rotation, secrets: [V["previous_secret"]!.ToString()]);
        Verify(secrets: ["whsec_new", Secret]);
        Verify(offset: 300);
        Verify(offset: -300);
        Verify(Header.Replace(",", " , ") + ",v2=abc");
    }

    [Fact]
    public void Accepts_an_older_body_and_one_after_a_consensus_step()
    {
        var older = """{"id":"x","state":"resolved","decision":null}""";
        Assert.Null(Verify(Sign(older), older).Urgency);
        var quorum = """{"id":"x","quorum":{"needed":2,"approvals":2,"rejections":0,"outcome":"met","answers":[]}}""";
        Assert.Equal("met", Verify(Sign(quorum), quorum).Quorum!.Outcome);
    }

    [Fact]
    public void Refuses_a_changed_body_a_wrong_secret_a_stale_and_a_missing_signature()
    {
        Refused(SignatureFailure.NoMatchingSignature, () => Verify(body: Body.Replace("approved", "rejected")));
        Refused(SignatureFailure.NoMatchingSignature, () => Verify(secrets: ["whsec_wrong"]));
        Refused(SignatureFailure.TimestampOutOfTolerance, () => Verify(offset: 301));
        Refused(SignatureFailure.TimestampOutOfTolerance, () => Verify(offset: -301));
        Refused(SignatureFailure.MissingHeader, () => Verify(""));
        Refused(SignatureFailure.MissingHeader, () => CallbackVerifier.Verify("{}"u8, null, Secret));
    }

    [Fact]
    public void Refuses_malformed_headers()
    {
        var signature = Header.Split("v1=")[1];
        foreach (var header in new[]
        {
            $"v1={signature}", $"t={T}", $"t={T},t={T},v1={signature}", $"t=abc,v1={signature}", $"t=,v1={signature}", $"t=-{T},v1={signature}",
            $"t={T}\n,v1={signature}x", $"t={T},v1={signature.ToUpperInvariant()}", $"t={T},v1={signature[..63]}", $"t={T},v1={signature}0", $"t={T},v1=", "garbage",
            $"t=1234567890123456,v1={signature}", $"{Header},{Header}",
        })
        {
            Refused(SignatureFailure.MalformedHeader, () => Verify(header));
        }
    }

    [Fact]
    public void An_empty_secret_or_a_negative_tolerance_is_misuse_never_a_pass()
    {
        foreach (var secrets in new string[][] { [], [""], [Secret, ""], [null!] })
        {
            Assert.Throws<ArgumentException>(() => Verify(secrets: secrets));
        }

        Assert.Throws<ArgumentOutOfRangeException>(() => CallbackVerifier.Verify("{}"u8, Header, Secret, TimeSpan.FromSeconds(-1)));
    }

    [Fact]
    public void A_signed_body_that_is_not_a_task_is_an_error()
    {
        Assert.Throws<TaskToHumanException>(() => Verify(Sign("nope"), "nope"));
    }

    private static void Refused(SignatureFailure reason, Func<CallbackTask> verify) =>
        Assert.Equal(reason, Assert.Throws<SignatureVerificationException>(verify).Reason);
}
