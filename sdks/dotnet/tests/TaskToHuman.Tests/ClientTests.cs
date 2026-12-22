using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace TaskToHuman.Tests;

/// <summary>Every operation: the request that is sent and the answer that is parsed, with the shared fixtures.</summary>
public class ClientTests
{
    private const string TaskId = "01a1e3a7-6489-7106-aa3a-c976287f9999";
    private const string OtherId = "0199c1a4-9a00-7b7a-9f43-2f1c6a1d8e55";

    private static CreateTaskRequest Request(JsonNode body) => new()
    {
        TaskType = body["task_type"]!.GetValue<string>(),
        Title = body["title"]?.GetValue<string>(),
        Payload = body["payload"]?.DeepClone(),
        CallbackUrl = body["callback_url"]?.GetValue<string>(),
        DeadlineMinutes = body["deadline_minutes"]?.GetValue<int>(),
        Owner = body["owner"]?.GetValue<string>(),
    };

    [Fact]
    public async Task CreateTask_sends_the_recorded_request_and_returns_the_task()
    {
        var f = Repo.Fixture("create");
        var api = new FakeApi(f.Answer);
        var task = await api.Client().CreateTaskAsync(Request(f.RequestBody!), f.IdempotencyKey);

        SameJson.Assert(f.Body, task);
        var request = Assert.Single(api.Requests);
        Assert.Equal(("POST", FakeApi.BaseUrl + "/v1/tasks"), (request.Method, request.Url));
        Assert.Equal(f.IdempotencyKey, request.Header("Idempotency-Key"));
        Assert.Equal($"Bearer {FakeApi.ApiKey}", request.Header("Authorization"));
        Assert.Equal("application/json", request.Header("Content-Type"));
        Assert.Equal("application/json", request.Header("Accept"));
        Assert.Equal("tasktohuman-dotnet/0.1.0", request.Header("User-Agent"));
        SameJson.Assert(f.RequestBody, JsonNode.Parse(request.Text));
    }

    [Theory]
    [InlineData("replay")]
    [InlineData("create-test")]
    public async Task CreateTask_parses_a_replay_and_a_test_task(string name)
    {
        var f = Repo.Fixture(name);
        SameJson.Assert(f.Body, await new FakeApi(f.Answer).Client().CreateTaskAsync(Request(f.RequestBody!), "k"));
    }

    [Fact]
    public async Task CreateTask_makes_an_idempotency_key_and_puts_it_on_exceptions()
    {
        var api = new FakeApi(Repo.Fixture("validation").Answer);
        var error = await Assert.ThrowsAsync<ValidationException>(() => api.Client().CreateTaskAsync(new() { TaskType = "t" }));
        Assert.True(Guid.TryParse(error.IdempotencyKey, out _));
        Assert.Equal(error.IdempotencyKey, api.Requests[0].Header("Idempotency-Key"));
        Assert.Equal("field_invalid", error.Errors!["payload.amount"][0].Code);
    }

    [Fact]
    public async Task CreateTask_refuses_a_key_the_API_would_not_take()
    {
        var api = new FakeApi(Repo.Fixture("create").Answer);
        foreach (var key in new[] { "", new string('x', 256), " padded", "naïve", "line\nbreak" })
        {
            await Assert.ThrowsAsync<ArgumentException>(() => api.Client().CreateTaskAsync(new() { TaskType = "t" }, key));
        }

        await api.Client().CreateTaskAsync(new() { TaskType = "t" }, new string('k', 255));
        Assert.Single(api.Requests);
    }

    [Fact]
    public async Task CreateTask_sends_approvers_chain_and_urgency_and_leaves_empty_lists_out()
    {
        var api = new FakeApi(Repo.Fixture("create").Answer);
        var client = api.Client();
        await client.CreateTaskAsync(new()
        {
            TaskType = "t",
            Urgency = "high",
            Approvers = [new() { Step = 1, Email = "marta@example.com" }, new() { Step = 3, Human = OtherId }],
        });
        await client.CreateTaskAsync(new()
        {
            TaskType = "t",
            Chain =
            [
                new() { Human = OtherId, WaitSeconds = 3600 },
                new() { Approvers = [new() { Email = "cfo@example.com", CanDecideAlone = true }, new() { Human = OtherId }], ApprovalsNeeded = 2, WaitSeconds = 86400, Remind = false },
            ],
        });
        await client.CreateTaskAsync(new() { TaskType = "t", Approvers = [], Chain = [], Files = [] });

        SameJson.Assert(
            JsonNode.Parse($$"""{"task_type":"t","urgency":"high","approvers":[{"step":1,"email":"marta@example.com"},{"step":3,"human":"{{OtherId}}"}]}"""),
            JsonNode.Parse(api.Requests[0].Text));
        SameJson.Assert(
            JsonNode.Parse($$"""{"task_type":"t","chain":[{"human":"{{OtherId}}","wait_seconds":3600},{"approvers":[{"email":"cfo@example.com","can_decide_alone":true},{"human":"{{OtherId}}"}],"approvals_needed":2,"wait_seconds":86400,"remind":false}]}"""),
            JsonNode.Parse(api.Requests[1].Text));
        Assert.Equal("""{"task_type":"t"}""", api.Requests[2].Text);
    }

    private sealed record Refund(string OrderId, decimal Amount);

    [Fact]
    public async Task Payloads_map_to_and_from_the_callers_types_with_their_options()
    {
        var mine = new JsonSerializerOptions { PropertyNamingPolicy = JsonNamingPolicy.SnakeCaseLower };
        var api = new FakeApi(Repo.Fixture("create").Answer, Repo.Fixture("get").Answer);
        await api.Client().CreateTaskAsync(new() { TaskType = "t", Payload = JsonSerializer.SerializeToNode(new Refund("4821", 249), mine) });
        Assert.Equal("""{"task_type":"t","payload":{"order_id":"4821","amount":249}}""", api.Requests[0].Text);

        var task = await api.Client().GetTaskAsync(TaskId);
        Assert.Equal(new Refund("4821", 249), task.GetPayload<Refund>(mine));
        Assert.Null(new Decision().GetPayload<Refund>());
        Assert.Null(new Decision().GetFields<Refund>(mine));
    }

    [Theory]
    [InlineData("get")]
    [InlineData("get-resolved")]
    [InlineData("get-resolved-test")]
    public async Task GetTask_returns_the_recorded_task(string name)
    {
        var f = Repo.Fixture(name);
        var api = new FakeApi(f.Answer);
        SameJson.Assert(f.Body, await api.Client().GetTaskAsync(TaskId));
        Assert.Equal(("GET", $"/v1/tasks/{TaskId}"), (api.Requests[0].Method, api.Requests[0].PathAndQuery));
        Assert.Null(api.Requests[0].Header("Content-Type"));
    }

    [Fact]
    public async Task ListTasks_encodes_the_recorded_queries_and_returns_the_recorded_pages()
    {
        var list = Repo.Fixture("list");
        var details = Repo.Fixture("list-finished-details");
        var api = new FakeApi(list.Answer, details.Answer, list.Answer);
        SameJson.Assert(list.Body, await api.Client().ListTasksAsync(new() { State = TaskStates.Notified, TaskType = "approve_refund", Limit = 2 }));
        SameJson.Assert(details.Body, await api.Client().ListTasksAsync(
            new() { FinishedAfter = new(2026, 11, 16, 9, 0, 0, TimeSpan.Zero), Expand = "details", Limit = 1 }));
        await api.Client().ListTasksAsync(new() { CreatedAfter = new(2026, 11, 1, 2, 0, 0, 120, TimeSpan.FromHours(2)), CreatedBefore = new(2026, 12, 1, 0, 0, 0, TimeSpan.Zero), Cursor = "c2 +/=" });

        Assert.Equal(list.Path, api.Requests[0].PathAndQuery);
        Assert.Equal(details.Path, Uri.UnescapeDataString(api.Requests[1].PathAndQuery));
        Assert.Equal("/v1/tasks?created_after=2026-11-01T00%3A00%3A00.12Z&created_before=2026-12-01T00%3A00%3A00Z&cursor=c2%20%2B%2F%3D", api.Requests[2].PathAndQuery);
    }

    [Fact]
    public async Task ListAllTasks_follows_the_cursor_with_the_same_filters_and_stops_with_the_caller()
    {
        static object Page(string? next, params string[] ids) => new { data = ids.Select(id => new { id }), next_cursor = next };
        var api = new FakeApi(FakeApi.Json(200, Page("page-2", "a", "b")), FakeApi.Json(200, Page("page-3", "c")), FakeApi.Json(200, Page(null, "d")));
        var all = api.Client().ListAllTasksAsync(new() { TaskType = "t" });
        Assert.Empty(api.Requests);
        var seen = new List<string>();
        await foreach (var task in all)
        {
            seen.Add(task.Id);
        }

        Assert.Equal(["a", "b", "c", "d"], seen);
        Assert.Equal(
            ["/v1/tasks?task_type=t&limit=100", "/v1/tasks?task_type=t&cursor=page-2&limit=100", "/v1/tasks?task_type=t&cursor=page-3&limit=100"],
            api.Requests.Select(r => r.PathAndQuery));

        var endless = new FakeApi(FakeApi.Json(200, Page("more", "a", "b")));
        await foreach (var _ in endless.Client().ListAllTasksAsync(new() { Cursor = "start", Limit = 2 }))
        {
            break;
        }

        Assert.Equal("/v1/tasks?cursor=start&limit=2", Assert.Single(endless.Requests).PathAndQuery);
    }

    [Fact]
    public async Task CancelTask_posts_and_a_finished_task_is_a_conflict()
    {
        var f = Repo.Fixture("cancel");
        var api = new FakeApi(f.Answer, Repo.Fixture("cancel-finished").Answer);
        var id = f.Path.Split('/')[3];
        SameJson.Assert(f.Body, await api.Client().CancelTaskAsync(id));
        Assert.Equal(("POST", f.Path), (api.Requests[0].Method, api.Requests[0].PathAndQuery));
        Assert.Null(api.Requests[0].Header("Idempotency-Key"));

        var error = await Assert.ThrowsAsync<ConflictException>(() => api.Client().CancelTaskAsync(id));
        Assert.Equal(("task_already_finished", "cancelled", "cancelled"), (error.Code, error.Problem.State, error.Problem.Action));
        Assert.Null(error.IdempotencyKey);
    }

    [Fact]
    public async Task Me_entitlements_and_task_types_return_the_recorded_answers()
    {
        var (me, plan, types, type) = (Repo.Fixture("me-test"), Repo.Fixture("entitlements"), Repo.Fixture("task-types"), Repo.Fixture("task-type"));
        var api = new FakeApi(me.Answer, plan.Answer, types.Answer, type.Answer);
        var client = api.Client();
        SameJson.Assert(me.Body, await client.GetMeAsync());
        var entitlements = await client.GetEntitlementsAsync();
        SameJson.Assert(plan.Body, entitlements);
        Assert.True(entitlements.HasFeature("intake.api"));
        Assert.False(entitlements.HasFeature("intake.mcp"));
        Assert.False(entitlements.HasFeature("unknown"));
        SameJson.Assert(types.Body, await client.ListTaskTypesAsync(new() { Limit = 1 }));
        SameJson.Assert(type.Body, await client.GetTaskTypeAsync("approve_refund"));
        Assert.Equal([me.Path, plan.Path, types.Path, type.Path], api.Requests.Select(r => r.PathAndQuery));
    }

    [Fact]
    public async Task ListHumans_filters_by_group_and_pages()
    {
        var api = new FakeApi(FakeApi.Json(200, new { data = new object[] { new { id = OtherId, name = "Marta" }, new { id = TaskId, name = (string?)null } }, next_cursor = "next" }));
        var page = await api.Client().ListHumansAsync(new() { Group = OtherId, Limit = 1, Cursor = "c" });
        Assert.Equal(["Marta", null], page.Data.Select(h => h.Name));
        Assert.Equal("next", page.NextCursor);
        await api.Client().ListHumansAsync();
        Assert.Equal([$"/v1/humans?group={OtherId}&limit=1&cursor=c", "/v1/humans"], api.Requests.Select(r => r.PathAndQuery));
    }

    [Fact]
    public async Task Wrong_ids_and_keys_are_refused_before_anything_is_sent()
    {
        var api = new FakeApi(FakeApi.Json(200, "{}"));
        var client = api.Client();
        foreach (var id in new[] { "../me", TaskId + "?x=1", "", TaskId + "/cancel", " " + TaskId[1..], null! })
        {
            await Assert.ThrowsAnyAsync<ArgumentException>(() => client.GetTaskAsync(id));
            await Assert.ThrowsAnyAsync<ArgumentException>(() => client.CancelTaskAsync(id));
            await Assert.ThrowsAnyAsync<ArgumentException>(() => client.DownloadTaskAttachmentAsync(TaskId, id));
        }

        foreach (var key in new[] { "", "..", "a/b", "a?x=1", "a b", "a%2Fb", "é", new string('x', 256), null! })
        {
            await Assert.ThrowsAnyAsync<ArgumentException>(() => client.GetTaskTypeAsync(key));
        }

        Assert.Empty(api.Requests);
    }

    [Fact]
    public async Task Unknown_properties_and_values_never_break_an_answer()
    {
        var api = new FakeApi(FakeApi.Json(200, """{"id":"x","state":"brand_new","added_later":{"deep":[1]},"decision":{"action":"new_action","new":1}}"""));
        var task = await api.Client().GetTaskAsync(TaskId);
        Assert.Equal(("brand_new", "new_action"), (task.State, task.Decision!.Action));
    }

    // Files

    [Fact]
    public async Task Upload_sends_one_multipart_part_and_returns_the_staged_file()
    {
        var f = Repo.Fixture("upload-file");
        var api = new FakeApi(FakeApi.Problem(503, "server_error"), f.Answer);
        SameJson.Assert(f.Body, await api.Client().UploadAttachmentAsync(new("contract \"€\".pdf", "%PDF-1.7 x"u8.ToArray())));
        Assert.Equal(2, api.Requests.Count);
        foreach (var request in api.Requests)
        {
            Assert.Equal(("POST", "/v1/attachments"), (request.Method, request.PathAndQuery));
            Assert.StartsWith("multipart/form-data; boundary=", request.Header("Content-Type"));
            Assert.Contains("form-data; name=\"file\"; filename=", request.Text);
            Assert.Contains("filename*=utf-8''contract%20%22%E2%82%AC%22.pdf", request.Text);
            Assert.Contains("%PDF-1.7 x", request.Text);
            Assert.Null(request.Header("Idempotency-Key"));
        }

        await Assert.ThrowsAsync<ArgumentException>(() => api.Client().UploadAttachmentAsync(new(" ", new byte[1])));
    }

    [Fact]
    public async Task CreateTask_uploads_files_first_and_sends_their_ids_in_order()
    {
        var upload = Repo.Fixture("upload-file");
        var api = new FakeApi(upload.Answer, Repo.Fixture("create").Answer);
        await api.Client().CreateTaskAsync(new() { TaskType = "t", Files = [new FileUpload("a.pdf", new byte[] { 1 }), OtherId] }, "contract-7");
        Assert.Equal(["/v1/attachments", "/v1/tasks"], api.Requests.Select(r => r.PathAndQuery));
        Assert.Equal("contract-7", api.Requests[1].Header("Idempotency-Key"));
        Assert.Equal($$"""{"task_type":"t","files":["{{upload.Body["id"]}}","{{OtherId}}"]}""", api.Requests[1].Text);
    }

    [Fact]
    public async Task A_failed_upload_carries_the_idempotency_key()
    {
        var api = new FakeApi(FakeApi.Problem(429, "rate_limited", ("Retry-After", "3600")));
        var error = await Assert.ThrowsAsync<RateLimitException>(() => api.Client().CreateTaskAsync(new() { TaskType = "t", Files = [new FileUpload("a.pdf", new byte[1])] }, "key-1"));
        Assert.Equal("key-1", error.IdempotencyKey);
        Assert.Single(api.Requests);
    }

    [Theory]
    [InlineData("attachment; filename=\"receipt _.pdf\"; filename*=UTF-8''receipt%20%E2%82%AC.pdf", "receipt €.pdf")]
    [InlineData("attachment; filename=\"a \\\"b\\\".txt\"", "a \"b\".txt")]
    [InlineData("attachment; filename=scan.png", "scan.png")]
    [InlineData(null, null)]
    public async Task Download_returns_the_bytes_and_the_file_name(string? disposition, string? name)
    {
        byte[] bytes = [0x25, 0x50, 0x00, 0xff];
        var api = new FakeApi(FakeApi.Bytes(200, bytes, "application/octet-stream", disposition is null ? [] : [("Content-Disposition", disposition)]));
        var file = await api.Client().DownloadTaskAttachmentAsync(TaskId, OtherId);
        Assert.Equal(bytes, file.Content);
        Assert.Equal(name, file.FileName);
        Assert.Equal($"/v1/tasks/{TaskId}/attachments/{OtherId}", api.Requests[0].PathAndQuery);
        Assert.Equal("application/octet-stream, application/problem+json", api.Requests[0].Header("Accept"));
    }

    // WaitForDecision

    [Fact]
    public async Task WaitForDecision_checks_with_growing_waits_until_the_task_is_finished()
    {
        var open = Repo.Fixture("get").Answer;
        var api = new FakeApi(open, open, open, open, open, open, Repo.Fixture("get-resolved").Answer);
        var task = await api.Client().WaitForDecisionAsync(TaskId);
        Assert.Equal(TaskStates.Resolved, task.State);
        Assert.Equal([5, 10, 20, 40, 60, 60], api.Time.Delays);
    }

    [Theory]
    [InlineData("resolved")]
    [InlineData("expired")]
    [InlineData("cancelled")]
    public async Task WaitForDecision_returns_at_once_when_finished(string state)
    {
        var api = new FakeApi(FakeApi.Json(200, new { id = TaskId, state }));
        Assert.Equal(state, (await api.Client().WaitForDecisionAsync(TaskId)).State);
        Assert.Empty(api.Time.Delays);
    }

    [Fact]
    public async Task WaitForDecision_gives_up_with_the_last_task()
    {
        var api = new FakeApi(Repo.Fixture("get").Answer);
        var error = await Assert.ThrowsAsync<WaitTimeoutException>(
            () => api.Client().WaitForDecisionAsync(TaskId, new() { Timeout = TimeSpan.FromSeconds(12) }));
        Assert.Equal(TaskStates.Notified, error.Task.State);
        Assert.Equal([5, 7], api.Time.Delays);
    }

    [Fact]
    public async Task WaitForDecision_stops_when_cancelled()
    {
        var api = new FakeApi(Repo.Fixture("get").Answer);
        api.Time.StopDelays = true;
        using var cancel = new CancellationTokenSource();
        var wait = api.Client().WaitForDecisionAsync(TaskId, cancellationToken: cancel.Token);
        cancel.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => wait);
    }

    // Settings

    [Fact]
    public void The_client_takes_exactly_one_credential_and_never_echoes_it()
    {
        Assert.Throws<ArgumentException>(() => new TaskToHumanClient(new TaskToHumanOptions()));
        Assert.Throws<ArgumentException>(() => new TaskToHumanClient(new TaskToHumanOptions { ApiKey = FakeApi.ApiKey, AccessToken = "x" }));
        foreach (var bad in new[] { "", FakeApi.ApiKey + "\nextra", FakeApi.ApiKey + "é", FakeApi.ApiKey + " x" })
        {
            var error = Assert.Throws<ArgumentException>(() => new TaskToHumanClient(new TaskToHumanOptions { ApiKey = bad }));
            Assert.DoesNotContain(FakeApi.ApiKey, error.ToString());
        }
    }

    [Fact]
    public async Task A_key_is_trimmed_and_a_fixed_access_token_is_sent_as_it_is()
    {
        var api = new FakeApi(Repo.Fixture("me").Answer);
        await api.Client(o => o.ApiKey = $" {FakeApi.ApiKey}\n").GetMeAsync();
        await api.Client(o => (o.ApiKey, o.AccessToken) = (null, "fixed-token")).GetMeAsync();
        Assert.Equal([$"Bearer {FakeApi.ApiKey}", "Bearer fixed-token"], api.Requests.Select(r => r.Header("Authorization")));
    }

    [Theory]
    [InlineData("https://api.example.test/", true)]
    [InlineData("https://api.example.test/prefix/", true)]
    [InlineData("http://localhost:8080", true)]
    [InlineData("http://api.localhost:8080", true)]
    [InlineData("http://127.0.0.1:1", true)]
    [InlineData("http://[::1]:8080", true)]
    [InlineData("http://api.example.test", false)]
    [InlineData("http://localhost.example.test", false)]
    [InlineData("ftp://localhost", false)]
    [InlineData("https://u:p@api.example.test", false)]
    [InlineData("https://api.example.test?x=1", false)]
    [InlineData("https://api.example.test#x", false)]
    public async Task The_base_URL_is_https_or_localhost(string url, bool accepted)
    {
        var api = new FakeApi(Repo.Fixture("me").Answer);
        if (accepted)
        {
            await api.Client(o => o.BaseUrl = new(url)).GetMeAsync();
            Assert.Equal(url.TrimEnd('/') + "/v1/me", api.Requests[0].Url);
        }
        else
        {
            Assert.Throws<ArgumentException>(() => api.Client(o => o.BaseUrl = new(url)));
        }
    }

    [Fact]
    public void Wrong_retry_and_timeout_settings_are_refused()
    {
        var api = new FakeApi(FakeApi.Hang);
        Assert.Throws<ArgumentOutOfRangeException>(() => api.Client(o => o.MaxRetries = -1));
        Assert.Throws<ArgumentOutOfRangeException>(() => api.Client(o => o.Timeout = TimeSpan.Zero));
        Assert.Throws<ArgumentOutOfRangeException>(() => api.Client(o => o.Timeout = TimeSpan.MaxValue));
    }
}
