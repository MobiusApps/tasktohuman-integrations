namespace TaskToHuman;

/// <summary>The base of every exception the SDK throws for a failed call. None of them carries the request, its headers, or a key or token.</summary>
public class TaskToHumanException : Exception
{
    /// <summary>Creates the exception.</summary>
    public TaskToHumanException(string message, Exception? innerException = null) : base(message, innerException) { }

    /// <summary>On exceptions from <see cref="ITaskToHumanClient.CreateTaskAsync"/>: the Idempotency-Key that was sent. Retry with the same key and the task can never be created twice.</summary>
    public string? IdempotencyKey { get; set; }
}

/// <summary>The API answered with an error. Branch on <see cref="Code"/> (see https://docs.tasktohuman.com/errors).</summary>
public class ApiException : TaskToHumanException
{
    /// <summary>Creates the exception for a problem document.</summary>
    public ApiException(Problem problem, TimeSpan? retryAfter = null) : this(problem, retryAfter, Text(problem)) { }

    private protected ApiException(Problem problem, TimeSpan? retryAfter, string message) : base(message) =>
        (Problem, RetryAfter) = (problem, retryAfter);

    /// <summary>The HTTP status.</summary>
    public int Status => Problem.Status;
    /// <summary>The stable code to branch on.</summary>
    public string Code => Problem.Code;
    /// <summary>What went wrong, in one sentence.</summary>
    public string Title => Problem.Title;
    /// <summary>Validation problems: each field (<c>payload.order_id</c>, <c>approvers.0</c>, <c>files.0</c>) with its messages; otherwise null.</summary>
    public IReadOnlyDictionary<string, IReadOnlyList<FieldMessage>>? Errors => Problem.Errors;
    /// <summary>The id to give to support.</summary>
    public string? TraceId => Problem.TraceId;
    /// <summary>The wait from the Retry-After header, when there was one in seconds.</summary>
    public TimeSpan? RetryAfter { get; }
    /// <summary>The whole problem document, with extra data such as <see cref="Problem.Feature"/> or <see cref="Problem.State"/>.</summary>
    public Problem Problem { get; }

    private protected static string Text(Problem problem) => $"{problem.Title} ({problem.Status} {problem.Code})";

    /// <summary>The exception of a non-2xx answer.</summary>
    internal static ApiException From(Answer answer)
    {
        var status = answer.Status;
        var problem = JsonHelp.TryParse(answer.Body, ApiJson.Default.Problem);
        if (string.IsNullOrEmpty(problem?.Code))
        {
            // Not a problem document (a proxy's HTML page, for example): the documented code of the status.
            problem = new Problem { Title = $"The API answered {status} without a problem document.", Code = FallbackCode(status) };
        }
        else if (string.IsNullOrEmpty(problem.Title))
        {
            problem.Title = $"The API answered {status}.";
        }

        problem.Status = status;
        var retryAfter = answer.RetryAfter;
        return status switch
        {
            400 or 413 => new ValidationException(problem, retryAfter),
            401 => new AuthenticationException(problem, retryAfter),
            402 when problem.Code == "not_enough_credits" => new NotEnoughCreditsException(problem, retryAfter),
            402 => new LimitReachedException(problem, retryAfter),
            403 => new PermissionDeniedException(problem, retryAfter),
            404 => new NotFoundException(problem, retryAfter),
            409 => new ConflictException(problem, retryAfter),
            410 when problem.Code == "attachment_removed" => new AttachmentRemovedException(problem, retryAfter),
            422 => new UnprocessableException(problem, retryAfter),
            429 => new RateLimitException(problem, retryAfter),
            >= 500 => new ServerException(problem, retryAfter),
            _ => new ApiException(problem, retryAfter),
        };
    }

    private static string FallbackCode(int status) => status switch
    {
        >= 500 => "server_error",
        429 => "rate_limited",
        401 => "unauthorized",
        404 => "not_found",
        _ => $"http_{status}",
    };
}

/// <summary>400, or 413 <c>attachment_too_large</c>: fix the request and send it again.</summary>
public class ValidationException(Problem problem, TimeSpan? retryAfter = null) : ApiException(problem, retryAfter);

/// <summary>401: the API key or access token is missing, malformed, unknown, expired or revoked.</summary>
public class AuthenticationException(Problem problem, TimeSpan? retryAfter = null) : ApiException(problem, retryAfter);

/// <summary>402: a monthly allowance or a cap is reached, or (as <see cref="NotEnoughCreditsException"/>) the organization is out of credits.</summary>
public class LimitReachedException : ApiException
{
    /// <summary>Creates the exception for a problem document.</summary>
    public LimitReachedException(Problem problem, TimeSpan? retryAfter = null) : base(problem, retryAfter) { }

    private protected LimitReachedException(Problem problem, TimeSpan? retryAfter, string message) : base(problem, retryAfter, message) { }
}

/// <summary>
/// 402 <c>not_enough_credits</c>: the free credits cannot cover the most this task could cost, so nothing was created or
/// stored. Not retried: someone in the organization must buy a credit pack or turn on automatic buying (Plan, then
/// Credits). Then retry with the same idempotency key.
/// </summary>
public class NotEnoughCreditsException(Problem problem, TimeSpan? retryAfter = null)
    : LimitReachedException(problem, retryAfter, Describe(problem))
{
    /// <summary>The credits the task would hold (the most it could cost).</summary>
    public int? Needed => Problem.Needed;
    /// <summary>The organization's free credits now.</summary>
    public int? Available => Problem.Available;
    /// <summary>The credits open tasks hold now; they come back as those tasks end.</summary>
    public int? Held => Problem.Held;
    /// <summary>Why none were bought: <c>no_credits</c>, <c>auto_buy_off</c>, <c>spending_cap</c>, <c>top_up_failed</c> or <c>purchases_disabled</c>.</summary>
    public string? Reason => Problem.Reason;
    /// <summary>Whether automatic buying is on for the organization.</summary>
    public bool? AutoBuy => Problem.AutoBuy;

    private static string Describe(Problem problem)
    {
        var held = problem.Held > 0 ? $" and {problem.Held} are held by open tasks" : "";
        var counts = problem is { Needed: { } needed, Available: { } available } ? $" It needs {needed} credits; {available} are free{held}." : "";
        return $"{Text(problem)}{counts} Not retried: buy a credit pack or turn on automatic buying in the app (Plan > Credits), then retry with the same idempotency key.";
    }
}

/// <summary>403: the plan or the organization's status does not allow this, such as <c>feature_not_in_plan</c> (with <see cref="Problem.Feature"/>), <c>attachment_storage_full</c> or <c>api_key_paused</c>. Never retried.</summary>
public class PermissionDeniedException(Problem problem, TimeSpan? retryAfter = null) : ApiException(problem, retryAfter);

/// <summary>404: no such task, file or task type for these credentials.</summary>
public class NotFoundException(Problem problem, TimeSpan? retryAfter = null) : ApiException(problem, retryAfter);

/// <summary>410 <c>attachment_removed</c>: the file was removed to fit the organization's storage allowance. The task and its decision are kept.</summary>
public class AttachmentRemovedException(Problem problem, TimeSpan? retryAfter = null)
    : ApiException(problem, retryAfter, $"{Text(problem)} Not retried: the file cannot be downloaded any more.");

/// <summary>409: <c>idempotency_conflict</c>, or <c>task_already_finished</c> (with <see cref="Problem.State"/> and <see cref="Problem.Action"/>).</summary>
public class ConflictException(Problem problem, TimeSpan? retryAfter = null) : ApiException(problem, retryAfter);

/// <summary>422: <c>no_owner_available</c>.</summary>
public class UnprocessableException(Problem problem, TimeSpan? retryAfter = null) : ApiException(problem, retryAfter);

/// <summary>429: too many requests; <see cref="ApiException.RetryAfter"/> says how long to wait.</summary>
public class RateLimitException(Problem problem, TimeSpan? retryAfter = null) : ApiException(problem, retryAfter);

/// <summary>5xx: something failed on the API's side.</summary>
public class ServerException(Problem problem, TimeSpan? retryAfter = null) : ApiException(problem, retryAfter);

/// <summary>
/// The request did not get an answer: a network failure, a timeout, a refused redirect, or an exception from your own
/// HTTP pipeline. <see cref="Exception.InnerException"/> has the cause, such as Polly's <c>BrokenCircuitException</c>.
/// </summary>
public class ApiConnectionException(string message, Exception? innerException = null) : TaskToHumanException(message, innerException);

/// <summary><see cref="ITaskToHumanClient.WaitForDecisionAsync"/> ran out of time.</summary>
public class WaitTimeoutException(HumanTask task, TimeSpan timeout)
    : TaskToHumanException($"Task {task.Id} was not finished after {timeout} (state: {task.State}).")
{
    /// <summary>The last state seen.</summary>
    public HumanTask Task { get; } = task;
}

/// <summary>Why <see cref="CallbackVerifier"/> refused a callback.</summary>
public enum SignatureFailure
{
    /// <summary>No TTH-Signature header.</summary>
    MissingHeader,
    /// <summary>The header is not <c>t=…,v1=…</c>.</summary>
    MalformedHeader,
    /// <summary>The callback is too old, or your clock is wrong.</summary>
    TimestampOutOfTolerance,
    /// <summary>No signature matches: a changed body or another secret.</summary>
    NoMatchingSignature,
}

/// <summary><see cref="CallbackVerifier"/> refused the callback. Answer it with 400 and do not act on it.</summary>
public class SignatureVerificationException(SignatureFailure reason)
    : TaskToHumanException($"The callback's TTH-Signature was refused: {reason}.")
{
    /// <summary>Why.</summary>
    public SignatureFailure Reason { get; } = reason;
}

/// <summary>An OAuth sign-in step failed.</summary>
public class OAuthException : TaskToHumanException
{
    /// <summary>Creates the exception.</summary>
    /// <param name="code">The error code.</param>
    /// <param name="message">What happened. Never put a token, code or verifier in it.</param>
    /// <param name="status">The HTTP status, when a server answered.</param>
    /// <param name="retryAfter">The wait from the Retry-After header.</param>
    public OAuthException(string code, string message, int? status = null, TimeSpan? retryAfter = null) : base(message) =>
        (Code, Status, RetryAfter) = (code, status, retryAfter);

    /// <summary>The server's code, such as <c>access_denied</c>, <c>invalid_grant</c> or <c>temporarily_unavailable</c>; or the SDK's own: <c>state_mismatch</c>, <c>issuer_mismatch</c>, <c>invalid_callback</c>, <c>invalid_response</c>.</summary>
    public string Code { get; }
    /// <summary>The HTTP status; null when the failure was not an HTTP answer.</summary>
    public int? Status { get; }
    /// <summary>The wait from the Retry-After header, when there was one in seconds.</summary>
    public TimeSpan? RetryAfter { get; }
}

/// <summary>The connection is over (<c>invalid_grant</c> on a refresh): send the person through the sign-in again.</summary>
public class SignInRequiredException(int? status = null)
    : OAuthException("invalid_grant", "The connection has ended: the person must sign in again.", status);
