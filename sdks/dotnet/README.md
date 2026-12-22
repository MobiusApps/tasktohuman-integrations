# TaskToHuman SDK for .NET

The official .NET SDK for the [TaskToHuman API](https://docs.tasktohuman.com): create a task for a person, wait for (or
receive) their decision, and verify the signed callback.

- For .NET 8 and later. **No package dependencies.** Trimming and AOT compatible.
- **Your HTTP, your rules**: give it your own `HttpClient` with your handlers, proxy, retries and circuit breaker.
- **Server-side only.** The client holds your credentials: never ship it in an app.

```sh
dotnet add package TaskToHuman
```

## Quick start

```csharp
using System.Text.Json.Nodes;
using TaskToHuman;

using var tth = new TaskToHumanClient(new TaskToHumanOptions
{
    ApiKey = Environment.GetEnvironmentVariable("TTH_API_KEY"), // tth_live_… or tth_test_…
});

var task = await tth.CreateTaskAsync(
    new CreateTaskRequest
    {
        TaskType = "approve_refund",
        Title = "Refund €249 to order #4821?",
        Payload = new JsonObject { ["order_id"] = "4821", ["amount"] = 249, ["reason"] = "Arrived damaged" },
        DeadlineMinutes = 120,
    },
    // Identifies the real-world request: sending it again returns the same task instead of asking twice.
    idempotencyKey: "refund-4821");

var done = await tth.WaitForDecisionAsync(task.Id, new WaitOptions { Timeout = TimeSpan.FromMinutes(15) });
if (done.Decision is { Automatic: false, Action: DecisionActions.Approved or DecisionActions.Edited })
{
    // A person approved. For "edited", the changed values are in done.Decision.Payload.
}
```

Act on a decision only when `Automatic` is `false`. A task type's default action can finish an unanswered task as
`approved`; its state is then `expired` and `Automatic` is `true`.

`WaitForDecisionAsync` is for scripts, tests and short agent turns. **In production, give the task a `CallbackUrl` and
[verify the callback](#callbacks)**: it survives restarts and does not spend your request allowance.

## The client

Create one client and share it: it is thread-safe. Every method takes a `CancellationToken`, which also stops a wait
between retries. Mock `ITaskToHumanClient` in your tests.

| Method | What it does |
| --- | --- |
| `CreateTaskAsync(request, idempotencyKey?)` | Creates a task |
| `GetTaskAsync(id)` | Reads a task with its payload and decision |
| `ListTasksAsync(parameters?)` | One page of tasks; pass `NextCursor` as `Cursor` for the next |
| `ListAllTasksAsync(parameters?)` | Every task, page after page, for `await foreach` |
| `CancelTaskAsync(id)` | Cancels an open task |
| `UploadAttachmentAsync(file)` | Uploads a file for a task you create next |
| `DownloadTaskAttachmentAsync(id, attachmentId)` | Downloads a file of a decision or a task |
| `ListTaskTypesAsync(parameters?)`, `GetTaskTypeAsync(key)` | Task types with their fields and steps |
| `ListHumansAsync(parameters?)` | The workspace's humans, id and name |
| `GetMeAsync()` | Organization, workspace and mode; a good health check |
| `GetEntitlementsAsync()` | The plan's features and limits |
| `WaitForDecisionAsync(id, options?)` | Checks until the task is finished |

`TaskToHumanOptions`:

| Option | Default | |
| --- | --- | --- |
| `ApiKey`, `AccessToken` or `AccessTokenSource` | | Exactly one. The last two are for [OAuth](#sign-in-with-oauth) |
| `BaseUrl` | `https://api.tasktohuman.com` | Plain http only for localhost |
| `Timeout` | 30 seconds | For each attempt; `Timeout.InfiniteTimeSpan` turns it off |
| `MaxRetries` | 2 | 0 turns the SDK's retries off |
| `TimeProvider` | the system's | For tests |

### Your own types

`Payload` and `Fields` are free-form JSON. Map them to your types with your own serializer options:

```csharp
var json = new JsonSerializerOptions { PropertyNamingPolicy = JsonNamingPolicy.SnakeCaseLower };

var request = new CreateTaskRequest
{
    TaskType = "approve_refund",
    Payload = JsonSerializer.SerializeToNode(new Refund("4821", 249), json),
};

Refund? edited = done.Decision?.GetPayload<Refund>(json); // the values as the person changed them
```

In a trimmed or AOT app, pass your generated `JsonTypeInfo` instead of the options.

### Files

```csharp
var task = await tth.CreateTaskAsync(new CreateTaskRequest
{
    TaskType = "approve_contract",
    Files = [new FileUpload("contract.pdf", await File.ReadAllBytesAsync("contract.pdf"))], // or ids from UploadAttachmentAsync
}, idempotencyKey: "contract-acme-2026");

foreach (var attachment in done.Decision?.Attachments ?? [])
{
    if (attachment.Removed) continue; // removed to fit the storage allowance
    var file = await tth.DownloadTaskAttachmentAsync(done.Id, attachment.Id);
    await SaveAsync(attachment.Sha256, file.Content); // your code
}
```

Files are not virus-scanned, and a file's name is written by a person: never use it as a path as it is.

### Finished tasks, when you can't receive callbacks

```csharp
var finished = new ListTasksParams { FinishedAfter = since, Expand = "details" };
await foreach (var task in tth.ListAllTasksAsync(finished))
{
    // Skip the ids you already handled.
}
```

For the next poll, set `since` to the latest `FinishedAt` you have seen minus a margin, for example one minute.

Open steps (`Approvers`), your own chain (`Chain`) and consensus steps (`Quorum`) work as the
[API documentation](https://docs.tasktohuman.com/tasks) describes them.

## Bring your own HTTP

`new TaskToHumanClient(httpClient, options)` sends everything through your `HttpClient`. The SDK never sets its base
address, default headers or timeout, and never disposes it: the credentials and other headers go on each request.
`OAuthClient` has the same constructor.

**Set `AllowAutoRedirect = false` on the primary handler**, as in every sample here. .NET follows redirects by default, and
the SDK can only refuse those that your handler does not follow. It matters most for `OAuthClient`: its requests carry the
code or the refresh token in the body, and a followed 307 or 308 sends that body on to the other address.

```csharp
var http = new HttpClient(new SocketsHttpHandler { AllowAutoRedirect = false });
var tth = new TaskToHumanClient(http, new TaskToHumanOptions { ApiKey = apiKey });
var oauth = new OAuthClient(http, new OAuthClientOptions { ClientId = clientId, RedirectUri = "https://myapp.example/callback" });
```

### Dependency injection

With the [`Microsoft.Extensions.Http`](https://www.nuget.org/packages/Microsoft.Extensions.Http) package, register a typed
client:

```csharp
services.AddSingleton(new TaskToHumanOptions { ApiKey = configuration["TaskToHuman:ApiKey"] });
services.AddHttpClient<ITaskToHumanClient, TaskToHumanClient>()
    .AddHttpMessageHandler<MyHandler>() // optional: logging, metrics, …
    .ConfigurePrimaryHttpMessageHandler(() => new SocketsHttpHandler { AllowAutoRedirect = false });
```

Then ask for `ITaskToHumanClient` in your constructors. If your handlers log requests, leave out the `Authorization`
header and the bodies.

### Add a circuit breaker

With [`Microsoft.Extensions.Http.Resilience`](https://www.nuget.org/packages/Microsoft.Extensions.Http.Resilience) (Polly),
keep the SDK's retries and put a circuit breaker under them:

```csharp
services.AddHttpClient<ITaskToHumanClient, TaskToHumanClient>()
    .ConfigurePrimaryHttpMessageHandler(() => new SocketsHttpHandler { AllowAutoRedirect = false })
    .AddResilienceHandler("tasktohuman", pipeline => pipeline.AddCircuitBreaker(new HttpCircuitBreakerStrategyOptions
    {
        MinimumThroughput = 10,
        FailureRatio = 0.5,
        SamplingDuration = TimeSpan.FromSeconds(30),
        BreakDuration = TimeSpan.FromSeconds(15),
    }));
```

While the circuit is open, calls throw `ApiConnectionException` at once, with Polly's `BrokenCircuitException` as the
`InnerException`. The SDK does not retry an exception that comes from your pipeline.

### Use only your own resilience pipeline

Turn the SDK's retries and timeout off, so that they do not multiply yours:

```csharp
services.AddSingleton(new TaskToHumanOptions
{
    ApiKey = configuration["TaskToHuman:ApiKey"],
    MaxRetries = 0,
    Timeout = Timeout.InfiniteTimeSpan,
});
services.AddHttpClient<ITaskToHumanClient, TaskToHumanClient>()
    .ConfigurePrimaryHttpMessageHandler(() => new SocketsHttpHandler { AllowAutoRedirect = false })
    .AddStandardResilienceHandler(options =>
    {
        // Retry what the SDK would: a cancel only on 429, everything else on any transient failure.
        options.Retry.ShouldHandle = args => ValueTask.FromResult(
            args.Outcome.Result?.StatusCode == HttpStatusCode.TooManyRequests ||
            (HttpClientResiliencePredicates.IsTransient(args.Outcome) &&
                args.Context.GetRequestMessage()?.RequestUri?.AbsolutePath.EndsWith("/cancel", StringComparison.Ordinal) != true));
    });
```

Retrying a create is safe because every create carries an `Idempotency-Key`. The SDK makes the key once for each call, so
a retry in your pipeline sends the same one. If you retry *around* the SDK (you call `CreateTaskAsync` again), pass the
same key yourself. A cancel is different: when it worked but its answer was lost, a retry comes back as a confusing
`409 task_already_finished`.

For an `OAuthClient`, keep the SDK's own retries and timeout, and do not add a pipeline that repeats requests: an
authorization code works once, and a refresh that is repeated too late [ends the connection](#sign-in-with-oauth).

## Sign in with OAuth

Use this when your app acts for other people's workspaces: each person signs in, chooses a workspace and Test or Live, and
you get tokens instead of an API key. One connection is for one workspace and one mode. There is no client secret.

```csharp
// Once: register your app and keep the client id (it is not a secret).
var registration = await OAuthClient.RegisterClientAsync("My app", ["https://myapp.example/callback"]);

var oauth = new OAuthClient(new OAuthClientOptions
{
    ClientId = registration.ClientId,
    RedirectUri = "https://myapp.example/callback",
});
```

A registered client that is not used for 30 days is deleted, unless a connection made with it can still refresh. Instead of
registering, `ClientId` may be the https URL of your client ID metadata document.

**1. Send the person to the sign-in.** Keep `State` and `CodeVerifier` on the server, with the person's session:

```csharp
app.MapGet("/connect", async (HttpContext http) =>
{
    var authorization = await oauth.CreateAuthorizationAsync(cancellationToken: http.RequestAborted);
    http.Session.SetString("tth_state", authorization.State);
    http.Session.SetString("tth_verifier", authorization.CodeVerifier);
    return Results.Redirect(authorization.Url.AbsoluteUri);
});
```

**2. Handle the callback.** `ParseCallback` checks the state and the issuer. The code lasts 2 minutes and works once:

```csharp
app.MapGet("/callback", async (HttpContext http) =>
{
    if (http.Session.GetString("tth_state") is not { } state || http.Session.GetString("tth_verifier") is not { } verifier)
    {
        return Results.BadRequest(); // this browser did not start a sign-in
    }

    try
    {
        var code = oauth.ParseCallback(http.Request.QueryString.Value ?? "", state);
        var tokens = await oauth.ExchangeCodeAsync(code, verifier, http.RequestAborted);
        await store.SaveAsync(customerId, JsonSerializer.Serialize(tokens)); // your store, encrypted
        return Results.Redirect("/connected");
    }
    catch (OAuthException error) when (error.Code == "access_denied")
    {
        return Results.Redirect("/not-connected"); // the person cancelled
    }
});
```

**3. Call the API.** An access token lasts 15 minutes. `OAuthSession` renews it by itself when 60 seconds or less are left,
or when the API refuses it with 401 `invalid_token` (the request is then sent once more):

```csharp
// At startup:
services.AddHttpClient("tasktohuman")
    .ConfigurePrimaryHttpMessageHandler(() => new SocketsHttpHandler { AllowAutoRedirect = false });

// For each connection:
var tokens = JsonSerializer.Deserialize<TokenSet>(await store.LoadAsync(customerId))!;
var session = new OAuthSession(oauth, tokens, onTokens: t => store.SaveAsync(customerId, JsonSerializer.Serialize(t)));

var tth = new TaskToHumanClient(httpClientFactory.CreateClient("tasktohuman"), new TaskToHumanOptions { AccessTokenSource = session });
var me = await tth.GetMeAsync(); // the workspace and mode the person chose
```

- **Store the new tokens every time.** Each refresh replaces the refresh token. `onTokens` runs before the new access
  token is used; when it throws, the call fails and the next one stores the tokens again. If they are lost, the person
  must sign in again.
- **Keep one session per connection** and share it. Concurrent calls wait for the same refresh.
- **Several processes** that use one connection must share the stored tokens and take turns to refresh (a lock around it).
  A replaced refresh token works for 60 more seconds, which covers a race, not separate copies: used later, it ends the
  connection for everyone.
- **`SignInRequiredException`** (`invalid_grant` from a refresh) means that the connection is over: it was revoked, not
  refreshed for 60 days, or ended as above. Send the person through the sign-in again and make a new session; this one
  stays ended. Any other failure of a refresh (a network error, a 429) leaves the tokens as they were, and the next call
  tries again.
- **Refresh in time.** For a refresh, an attempt takes at most 15 seconds (or your shorter `Timeout`), and no attempt starts
  more than 45 seconds after the first, whatever `Retry-After` says: the token of a lost answer must not be used again after
  its 60 seconds. If you set `OAuthClientOptions.Timeout` to infinite, the 15 seconds do not apply: a refresh that hangs
  longer and then loses its answer can end the connection.
- When the same person connects the same app, workspace and mode again, the new connection replaces the earlier one.
- `await oauth.RevokeAsync(tokens.RefreshToken)` ends a connection.
- `TokenSet` and `CodeVerifier` are secrets: never log them.

If you renew tokens elsewhere, set `AccessToken`, or implement `IAccessTokenSource`: one method,
`GetAccessTokenAsync(refusedToken, cancellationToken)`, that is asked before every request. `refusedToken` is normally
`null`. After a 401 `invalid_token` the client asks once more with the token that was refused, and sends the request again:
return a newer token then.

## Callbacks

When a task finishes, TaskToHuman posts it to your callback URL, signed with your workspace's signing secret
(`whsec_…`). Check the signature against the **raw body**, before any JSON parsing:

```csharp
app.MapPost("/hooks/tasktohuman", async (HttpRequest request) =>
{
    using var body = new MemoryStream();
    await request.Body.CopyToAsync(body);
    try
    {
        var task = CallbackVerifier.Verify(body.ToArray(), request.Headers[CallbackVerifier.SignatureHeader], signingSecret);
        // Skip a TTH-Event-Id you already handled, answer within 10 seconds,
        // and act only on a person's decision: task.Decision is { Automatic: false }.
        return Results.NoContent();
    }
    catch (SignatureVerificationException)
    {
        return Results.BadRequest();
    }
});
```

While you deploy a rotated secret, pass both: `[newSecret, oldSecret]`. Never log a whole callback or task: comments and
payloads can hold personal data.

## Exceptions

Every failed call throws a `TaskToHumanException`. A wrong argument throws an `ArgumentException` before anything is sent,
and a cancelled call an `OperationCanceledException`. An `ApiException` has `Status`, `Code`, `Title`, `Errors` (per
field), `TraceId`, `RetryAfter` and the whole `Problem`. **Branch on `Code`**, as the
[errors page](https://docs.tasktohuman.com/errors) lists them.

| Class | When |
| --- | --- |
| `ValidationException` | 400, 413: see `Errors["payload.order_id"]` |
| `AuthenticationException` | 401 |
| `LimitReachedException` | 402: a monthly allowance or a cap |
| `NotEnoughCreditsException` (a `LimitReachedException`) | 402 `not_enough_credits`, with `Needed`, `Available`, `Held`, `Reason`, `AutoBuy` |
| `PermissionDeniedException` | 403: for example `feature_not_in_plan`, with `Problem.Feature` |
| `NotFoundException` | 404 |
| `ConflictException` | 409: `idempotency_conflict`, `task_already_finished` |
| `AttachmentRemovedException` | 410 `attachment_removed` |
| `UnprocessableException` | 422 `no_owner_available` |
| `RateLimitException` | 429, with `RetryAfter` |
| `ServerException` | 5xx |
| `ApiConnectionException` | No answer: network, timeout, redirect, or your pipeline; see `InnerException` |
| `WaitTimeoutException` | `WaitForDecisionAsync` ran out of time; `Task` is the last state |
| `SignatureVerificationException` | A refused callback; see `Reason` |
| `OAuthException` | A sign-in step failed; see `Code` and `Status` |
| `SignInRequiredException` (an `OAuthException`) | The connection is over |

`ValidationException` and `AuthenticationException` have the same names as classes in
`System.ComponentModel.DataAnnotations` and `System.Security.Authentication`: in a file that uses both, write
`TaskToHuman.ValidationException`.

The SDK's exceptions never contain an API key, token, code or verifier.

## Retries and timeouts

- Reads, `CreateTaskAsync` and `UploadAttachmentAsync` are retried on 429, 500, 502, 503, 504, network failures and
  timeouts. `CancelTaskAsync` is retried only on 429. Other errors are never retried.
- The SDK waits the seconds in `Retry-After`; if it is more than 60, it throws at once. Otherwise it waits 0.5 s, then 1 s.
- `Timeout` applies to each attempt. Pass a `CancellationToken` to bound the whole call.
- If `CreateTaskAsync` fails and you call it again, reuse the key: it is on the exception as `IdempotencyKey`. Better:
  always pass a key that names the real-world request, such as `refund-4821`.

## Licence

Licensed under the Apache License, Version 2.0; see [LICENSE](./LICENSE) and [NOTICE](./NOTICE). You may use it freely in
free or commercial projects without publishing your own source code.

No warranty: the software is provided "AS IS", without warranties or conditions of any kind and without liability; see
sections 7 and 8 of the licence.

The licence covers the code only: the TaskToHuman name and logo are not licensed (see section 6).
