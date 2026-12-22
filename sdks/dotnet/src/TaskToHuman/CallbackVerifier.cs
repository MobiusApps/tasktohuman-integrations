using System.Globalization;
using System.Security.Cryptography;
using System.Text;

namespace TaskToHuman;

/// <summary>Checks the signed callbacks TaskToHuman posts when a task finishes.</summary>
public static class CallbackVerifier
{
    /// <summary>The header with the signature.</summary>
    public const string SignatureHeader = "TTH-Signature";

    /// <summary>Checks a callback signed with one secret; see the overload with several.</summary>
    /// <param name="body">The raw request body exactly as it arrived, before any JSON parsing.</param>
    /// <param name="signature">The TTH-Signature header.</param>
    /// <param name="secret">The workspace's signing secret (<c>whsec_…</c>).</param>
    /// <param name="tolerance">How far the timestamp may be from your clock. Default 5 minutes.</param>
    /// <param name="timeProvider">The clock, for tests. Default: the system's.</param>
    /// <exception cref="SignatureVerificationException">The callback is refused: answer 400.</exception>
    public static CallbackTask Verify(ReadOnlySpan<byte> body, string? signature, string secret, TimeSpan? tolerance = null, TimeProvider? timeProvider = null) =>
        Verify(body, signature, [secret], tolerance, timeProvider);

    /// <summary>
    /// Checks a callback before you act on it and returns its body: the HMAC-SHA256 of the timestamp, a dot and the raw
    /// body must equal a <c>v1</c> of the header (compared in constant time), and the timestamp must be recent.
    /// Afterwards, skip a TTH-Event-Id you already handled, and act only when <see cref="Decision.Automatic"/> is false.
    /// </summary>
    /// <param name="body">The raw request body exactly as it arrived, before any JSON parsing.</param>
    /// <param name="signature">The TTH-Signature header.</param>
    /// <param name="secrets">The signing secrets (<c>whsec_…</c>): several while you deploy a rotated one.</param>
    /// <param name="tolerance">How far the timestamp may be from your clock. Default 5 minutes.</param>
    /// <param name="timeProvider">The clock, for tests. Default: the system's.</param>
    /// <exception cref="SignatureVerificationException">The callback is refused: answer 400.</exception>
    /// <exception cref="ArgumentException">A secret is missing or empty (an HMAC keyed with nothing would accept forgeries).</exception>
    public static CallbackTask Verify(ReadOnlySpan<byte> body, string? signature, IReadOnlyCollection<string> secrets, TimeSpan? tolerance = null, TimeProvider? timeProvider = null)
    {
        if (secrets is null || secrets.Count == 0 || secrets.Any(string.IsNullOrEmpty))
        {
            throw new ArgumentException("Give a signing secret that is not empty.", nameof(secrets));
        }

        var allowed = tolerance ?? TimeSpan.FromMinutes(5);
        ArgumentOutOfRangeException.ThrowIfLessThan(allowed, TimeSpan.Zero, nameof(tolerance));

        var (timestamp, signatures) = Parse(signature);
        var now = (timeProvider ?? TimeProvider.System).GetUtcNow().ToUnixTimeMilliseconds();
        if (Math.Abs(now - (long.Parse(timestamp, CultureInfo.InvariantCulture) * 1000)) > allowed.TotalMilliseconds)
        {
            throw new SignatureVerificationException(SignatureFailure.TimestampOutOfTolerance);
        }

        byte[] signed = [.. Encoding.ASCII.GetBytes(timestamp + "."), .. body];
        var matched = false;
        foreach (var secret in secrets)
        {
            var expected = HMACSHA256.HashData(Encoding.UTF8.GetBytes(secret), signed);
            foreach (var candidate in signatures)
            {
                // Goes on after a match, so the time taken does not tell which one it was.
                matched |= CryptographicOperations.FixedTimeEquals(expected, candidate);
            }
        }

        if (!matched)
        {
            throw new SignatureVerificationException(SignatureFailure.NoMatchingSignature);
        }

        return JsonHelp.TryParse(body, ApiJson.Default.CallbackTask)
            ?? throw new TaskToHumanException("The callback's signature is valid, but its body is not a task.");
    }

    /// <summary><c>t=digits,v1=64 lower-case hex[,v1=…]</c>; spaces around each part are ignored, unknown keys skipped.</summary>
    private static (string Timestamp, List<byte[]> Signatures) Parse(string? header)
    {
        if (string.IsNullOrWhiteSpace(header))
        {
            throw new SignatureVerificationException(SignatureFailure.MissingHeader);
        }

        var malformed = false;
        string? timestamp = null;
        var signatures = new List<byte[]>();
        foreach (var part in header.Split(',', StringSplitOptions.TrimEntries))
        {
            if (part.StartsWith("t=", StringComparison.Ordinal))
            {
                malformed |= timestamp is not null;
                timestamp = part[2..];
            }
            else if (part.StartsWith("v1=", StringComparison.Ordinal))
            {
                var hex = part[3..];
                if (hex.Length == 64 && hex.All(char.IsAsciiHexDigitLower))
                {
                    signatures.Add(Convert.FromHexString(hex));
                }
                else
                {
                    malformed = true;
                }
            }
        }

        if (malformed || signatures.Count == 0 || timestamp is not { Length: >= 1 and <= 15 } || !timestamp.All(char.IsAsciiDigit))
        {
            throw new SignatureVerificationException(SignatureFailure.MalformedHeader);
        }

        return (timestamp, signatures);
    }
}
