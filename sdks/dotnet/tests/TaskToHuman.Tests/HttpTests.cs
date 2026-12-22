using System.Net;
using System.Text;

namespace TaskToHuman.Tests;

/// <summary>Retries, timeouts, errors, and leaving the caller's HttpClient alone.</summary>
public class HttpTests
{
    private const string TaskId = "01a1e3a7-6489-7106-aa3a-c976287f9999";
    private static readonly Func<Recorded, CancellationToken, Task<HttpResponseMessage>> Ok = Repo.Fixture("get").Answer;

    [Theory]
    [InlineData(429)]
    [InlineData(500)]
    [InlineData(502)]
    [InlineData(503)]
    [InlineData(504)]
    public async Task Reads_are_retried_with_backoff(int status)
    {
        var api = new FakeApi(FakeApi.Problem(status, "x"), FakeApi.Problem(status, "x"), Ok);
        Assert.Equal(TaskId, (await api.Client().GetTaskAsync(TaskId)).Id);
        Assert.Equal([0.5, 1], api.Time.Delays);
    }

    [Theory]
    [InlineData("7", new[] { 7.0 })]
    [InlineData("0", new double[0])]
    [InlineData("Wed, 21 Oct 2015 07:28:00 GMT", new[] { 0.5 })]
    public async Task Retry_After_in_seconds_is_waited_for(string header, double[] delays)
    {
        var api = new FakeApi(FakeApi.Problem(429, "rate_limited", ("Retry-After", header)), Ok);
        await api.Client().GetTaskAsync(TaskId);
        Assert.Equal(delays, api.Time.Delays);
        Assert.Equal(2, api.Requests.Count);
    }

    [Fact]
    public async Task A_long_Retry_After_and_the_last_attempt_throw_with_it()
    {
        var api = new FakeApi(FakeApi.Problem(429, "rate_limited", ("Retry-After", "61")));
        var error = await Assert.ThrowsAsync<RateLimitException>(() => api.Client().GetTaskAsync(TaskId));
        Assert.Equal(TimeSpan.FromSeconds(61), error.RetryAfter);
        Assert.Single(api.Requests);

        api = new FakeApi(FakeApi.Problem(429, "rate_limited", ("Retry-After", "1")));
        await Assert.ThrowsAsync<RateLimitException>(() => api.Client().GetTaskAsync(TaskId));
        Assert.Equal(3, api.Requests.Count);
    }

    [Fact]
    public async Task CreateTask_keeps_its_key_and_body_across_retries()
    {
        var api = new FakeApi(FakeApi.Problem(503, "x"), FakeApi.Drop, Repo.Fixture("create").Answer);
        await api.Client().CreateTaskAsync(new() { TaskType = "t" });
        Assert.Equal(3, api.Requests.Count);
        Assert.Single(api.Requests.Select(r => r.Header("Idempotency-Key")).Distinct());
        Assert.Single(api.Requests.Select(r => r.Text).Distinct());
    }

    [Fact]
    public async Task CancelTask_is_retried_only_on_429()
    {
        var api = new FakeApi(FakeApi.Problem(503, "x"), Ok);
        await Assert.ThrowsAsync<ServerException>(() => api.Client().CancelTaskAsync(TaskId));
        Assert.Single(api.Requests);

        api = new FakeApi(FakeApi.Drop, Ok);
        await Assert.ThrowsAsync<ApiConnectionException>(() => api.Client().CancelTaskAsync(TaskId));
        Assert.Single(api.Requests);

        api = new FakeApi(FakeApi.Problem(429, "rate_limited"), Ok);
        await api.Client().CancelTaskAsync(TaskId);
        Assert.Equal(2, api.Requests.Count);
    }

    [Fact]
    public async Task Retries_can_be_turned_off()
    {
        var api = new FakeApi(FakeApi.Problem(503, "x"), FakeApi.Drop);
        var client = api.Client(o => o.MaxRetries = 0);
        await Assert.ThrowsAsync<ServerException>(() => client.GetTaskAsync(TaskId));
        await Assert.ThrowsAsync<ApiConnectionException>(() => client.GetTaskAsync(TaskId));
        Assert.Equal(2, api.Requests.Count);
        Assert.Empty(api.Time.Delays);
    }

    [Fact]
    public async Task A_timeout_applies_to_each_attempt_and_can_be_turned_off()
    {
        var api = new FakeApi(FakeApi.Hang);
        api.Time.RequestTimeouts = true;
        var error = await Assert.ThrowsAsync<ApiConnectionException>(() => api.Client().GetTaskAsync(TaskId));
        Assert.Contains("did not answer within 30 s", error.Message);
        Assert.Equal(3, api.Requests.Count);

        api = new FakeApi(FakeApi.Hang);
        api.Time.RequestTimeouts = true;
        using var cancel = new CancellationTokenSource();
        var call = api.Client(o => o.Timeout = Timeout.InfiniteTimeSpan).GetTaskAsync(TaskId, cancel.Token);
        await Task.Delay(50);
        Assert.False(call.IsCompleted);
        cancel.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => call);
        Assert.Single(api.Requests);
    }

    [Fact]
    public async Task The_callers_own_HttpClient_timeout_is_a_connection_failure()
    {
        var api = new FakeApi(FakeApi.Hang);
        using var http = new HttpClient(api) { Timeout = TimeSpan.FromMilliseconds(50) };
        using var client = new TaskToHumanClient(http, new() { ApiKey = FakeApi.ApiKey, MaxRetries = 0, Timeout = Timeout.InfiniteTimeSpan });
        await Assert.ThrowsAsync<ApiConnectionException>(() => client.GetMeAsync());
    }

    [Fact]
    public async Task Cancellation_stops_a_request_and_a_wait_between_retries()
    {
        using var before = new CancellationTokenSource();
        before.Cancel();
        var api = new FakeApi(Ok);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => api.Client().GetTaskAsync(TaskId, before.Token));
        Assert.Empty(api.Requests);

        api = new FakeApi(FakeApi.Problem(429, "rate_limited", ("Retry-After", "20")));
        api.Time.StopDelays = true;
        using var during = new CancellationTokenSource();
        var call = api.Client().GetTaskAsync(TaskId, during.Token);
        during.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => call);
        Assert.Single(api.Requests);
    }

    [Fact]
    public async Task A_redirect_is_refused()
    {
        var api = new FakeApi(FakeApi.Text(302, "", headers: ("Location", "https://elsewhere.example.test/")));
        var error = await Assert.ThrowsAsync<ApiConnectionException>(() => api.Client().GetTaskAsync(TaskId));
        Assert.Contains("redirect (302)", error.Message);
        Assert.Single(api.Requests);
    }

    [Fact]
    public async Task An_exception_from_the_callers_pipeline_is_the_cause_and_is_not_retried()
    {
        var api = new FakeApi(FakeApi.Throw(() => new NotSupportedException("my handler")));
        var error = await Assert.ThrowsAsync<ApiConnectionException>(() => api.Client().CreateTaskAsync(new() { TaskType = "t" }, "key-1"));
        Assert.IsType<NotSupportedException>(error.InnerException);
        Assert.Equal("key-1", error.IdempotencyKey);
        Assert.Single(api.Requests);
    }

    [Fact]
    public async Task A_success_that_is_not_JSON_is_an_error()
    {
        foreach (var body in new[] { "<html>wrong host</html>", "", "null", "[]" })
        {
            await Assert.ThrowsAsync<TaskToHumanException>(() => new FakeApi(FakeApi.Text(200, body)).Client().GetTaskAsync(TaskId));
        }
    }

    [Theory]
    [InlineData(400, "attachment_type_not_allowed", typeof(ValidationException))]
    [InlineData(413, "attachment_too_large", typeof(ValidationException))]
    [InlineData(401, "unauthorized", typeof(AuthenticationException))]
    [InlineData(402, "task_limit_reached", typeof(LimitReachedException))]
    [InlineData(402, "not_enough_credits", typeof(NotEnoughCreditsException))]
    [InlineData(403, "feature_not_in_plan", typeof(PermissionDeniedException))]
    [InlineData(404, "not_found", typeof(NotFoundException))]
    [InlineData(409, "idempotency_conflict", typeof(ConflictException))]
    [InlineData(410, "attachment_removed", typeof(AttachmentRemovedException))]
    [InlineData(410, "gone", typeof(ApiException))]
    [InlineData(418, "teapot", typeof(ApiException))]
    [InlineData(422, "no_owner_available", typeof(UnprocessableException))]
    [InlineData(429, "rate_limited", typeof(RateLimitException))]
    [InlineData(500, "server_error", typeof(ServerException))]
    [InlineData(599, "server_error", typeof(ServerException))]
    public async Task Every_status_has_its_exception(int status, string code, Type type)
    {
        var api = new FakeApi(FakeApi.Problem(status, code));
        var error = await Assert.ThrowsAnyAsync<ApiException>(() => api.Client(o => o.MaxRetries = 0).GetMeAsync());
        Assert.Equal(type, error.GetType());
        Assert.Equal((status, code, "Refused."), (error.Status, error.Code, error.Title));
        Assert.StartsWith($"Refused. ({status} {code})", error.Message);
    }

    [Theory]
    [InlineData(502, "server_error")]
    [InlineData(429, "rate_limited")]
    [InlineData(401, "unauthorized")]
    [InlineData(404, "not_found")]
    [InlineData(418, "http_418")]
    public async Task An_error_without_a_problem_document_gets_the_documented_code(int status, string code)
    {
        foreach (var body in new[] { "<html>", "", "[1]", """{"error":"x"}""" })
        {
            var api = new FakeApi(FakeApi.Text(status, body));
            var error = await Assert.ThrowsAnyAsync<ApiException>(() => api.Client(o => o.MaxRetries = 0).GetMeAsync());
            Assert.Equal((status, code), (error.Status, error.Code));
        }
    }

    [Fact]
    public async Task Recorded_problems_keep_their_data()
    {
        var conflict = await Assert.ThrowsAsync<ConflictException>(() => new FakeApi(Repo.Fixture("conflict").Answer).Client().GetMeAsync());
        Assert.Equal(Repo.Fixture("conflict").Body["traceId"]!.ToString(), conflict.TraceId);
        await Assert.ThrowsAsync<AuthenticationException>(() => new FakeApi(Repo.Fixture("unauthorized").Answer).Client().GetMeAsync());
        var unknown = await Assert.ThrowsAsync<ValidationException>(() => new FakeApi(Repo.Fixture("unknown-property").Answer).Client().GetMeAsync());
        Assert.Equal("unknown_property", unknown.Errors!["data"][0].Code);

        var paused = await Assert.ThrowsAsync<PermissionDeniedException>(() =>
            new FakeApi(FakeApi.Json(403, """{"title":"Paused.","status":403,"code":"api_key_paused","until":"tomorrow"}""")).Client().GetMeAsync());
        Assert.Equal("tomorrow", paused.Problem.Extensions!["until"].GetString());
    }

    [Fact]
    public async Task Out_of_credits_has_its_numbers_and_is_not_retried()
    {
        var f = Repo.Fixture("not-enough-credits");
        var api = new FakeApi(f.Answer);
        var error = await Assert.ThrowsAsync<NotEnoughCreditsException>(() => api.Client().CreateTaskAsync(new() { TaskType = "t" }, "key-1"));
        Assert.IsAssignableFrom<LimitReachedException>(error);
        Assert.Equal(
            (f.Body["needed"]!.GetValue<int>(), f.Body["available"]!.GetValue<int>(), f.Body["held"]!.GetValue<int>(), f.Body["reason"]!.ToString(), f.Body["auto_buy"]!.GetValue<bool>()),
            (error.Needed!.Value, error.Available!.Value, error.Held!.Value, error.Reason, error.AutoBuy!.Value));
        Assert.Contains($"It needs {error.Needed} credits; {error.Available} are free", error.Message);
        Assert.Single(api.Requests);
    }

    [Fact]
    public async Task The_callers_HttpClient_is_left_untouched()
    {
        var api = new FakeApi(Repo.Fixture("me").Answer);
        using var http = new HttpClient(api) { DefaultRequestVersion = HttpVersion.Version20 };
        http.DefaultRequestHeaders.Add("X-Mine", "1");
        var timeout = http.Timeout;
        using (var client = new TaskToHumanClient(http, new() { ApiKey = FakeApi.ApiKey }))
        {
            await client.GetMeAsync();
        }

        Assert.Equal("X-Mine", Assert.Single(http.DefaultRequestHeaders).Key);
        Assert.Null(http.BaseAddress);
        Assert.Equal(timeout, http.Timeout);
        Assert.False(api.Disposed);
        Assert.Equal(("1", HttpVersion.Version20), (api.Requests[0].Header("X-Mine"), api.Requests[0].Version));
        await http.GetAsync("https://api.example.test/still-works");
    }

    [Fact]
    public async Task The_key_is_in_no_exception()
    {
        var api = new FakeApi(FakeApi.Problem(401, "unauthorized"), FakeApi.Problem(500, "x"), FakeApi.Drop, FakeApi.Text(200, "x"));
        var client = api.Client(o => o.MaxRetries = 0);
        for (var i = 0; i < 4; i++)
        {
            var error = await Assert.ThrowsAnyAsync<TaskToHumanException>(() => client.GetMeAsync());
            Assert.DoesNotContain(FakeApi.ApiKey, error.ToString());
        }
    }
}
