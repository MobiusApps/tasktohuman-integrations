# TaskToHuman SDK for Java

The official Java SDK for the [TaskToHuman API](https://docs.tasktohuman.com): create a task for a person, wait for (or
receive) their decision, and verify the signed callback. It also signs people in with OAuth.

- Java 17 or later. One runtime dependency: Jackson (`jackson-databind`).
- You own the HTTP layer: pass your own `HttpClient`, or send every request through your own client, circuit breaker or
  test fake ([Your own HTTP](#your-own-http)).
- **Server-side only.** The client holds your credentials: never ship it in an app.
- Module name: `com.tasktohuman` (an `Automatic-Module-Name`).

```xml
<dependency>
  <groupId>com.tasktohuman</groupId>
  <artifactId>tasktohuman</artifactId>
  <version>0.1.0</version>
</dependency>
```

## Quick start

```java
import com.tasktohuman.*;

TaskToHuman tth = TaskToHuman.create(System.getenv("TTH_API_KEY")); // tth_live_… or tth_test_…

Task task = tth.createTask(
        CreateTaskRequest.builder("approve_refund")
                .title("Refund €249 to order #4821?")
                .payload(Map.of("order_id", "4821", "amount", 249, "reason", "Arrived damaged"))
                .deadlineMinutes(120)
                .build(),
        // Identifies the real-world request: sending it again returns the same task instead of asking twice.
        "refund-4821");

Task done = tth.waitForDecision(task.id(), WaitOptions.timeout(Duration.ofMinutes(15)));
Decision decision = done.decision();
if (!decision.automatic() && List.of(Decision.APPROVED, Decision.EDITED).contains(decision.action())) {
    // A person approved. For "edited", the changed values are in decision.payload().
}
```

Act on a decision only when `automatic()` is false. A task type's default action can finish an unanswered task as
`approved`; nobody decided then.

`waitForDecision` checks at once, then after 5 s, doubling up to 60 s, and throws `WaitTimeoutException` (with the last
`task()`) when its time is up. It is meant for scripts, tests and short agent turns. **In production, give the task a
`callbackUrl` and [verify the callback](#callbacks)**.

## The client

Create one `TaskToHuman` and share it: it is safe to use from any number of threads. Every method **blocks** until the
answer is there. There is no separate asynchronous client in this version: call it from a virtual thread, or from any
executor you have. Interrupting the thread stops a call, also while it waits between retries.

| Method | What it does |
| --- | --- |
| `createTask(request, idempotencyKey)` | Creates a task. Without a key, the SDK generates one |
| `getTask(id)` | One task, with its payload and decision |
| `listTasks(request)` | One page of tasks |
| `listAllTasks(request)` | Every task that matches, fetched while you iterate |
| `cancelTask(id)` | Cancels an open task |
| `waitForDecision(id, options)` | Checks until the task is finished |
| `uploadAttachment(file)` | Uploads a file for a task you create next |
| `downloadTaskAttachment(taskId, id)` | A file the person sent, or one the task was created with |
| `listTaskTypes(request)`, `getTaskType(key)` | Task types with their fields and steps |
| `listHumans(request)` | The humans of the workspace or of a group |
| `getMe()`, `getEntitlements()` | Which workspace the credentials belong to; the plan's features and limits |

**What can be null.** Answers are records. A value that the API leaves out or sends as null is `null`, and the Javadoc of
each record says which ones can be. Lists are never null, only empty. States, actions and codes are strings, with
constants for the known ones (`Task.RESOLVED`, `Decision.APPROVED`), so a value the API adds later breaks nothing.
Unknown properties are ignored.

**Your own classes.** A payload can be a `Map`, a Jackson `JsonNode` or any object Jackson can write. `Payloads.convert`
reads one back. Both take your own `ObjectMapper` as a last argument when you need its settings; the SDK's own types never
use it.

```java
record Refund(String order_id, BigDecimal amount) {}

Refund refund = Payloads.convert(task.payload(), Refund.class);
Refund withMyMapper = Payloads.convert(task.payload(), Refund.class, objectMapper);
```

**Listing.**

```java
for (Task t : tth.listAllTasks(ListTasksRequest.builder().state(Task.RESOLVED).build())) {
    System.out.println(t.id());
}
```

If you cannot receive callbacks, poll with `finishedAfter(since)`: only finished tasks, oldest finished first. For the
next poll use the latest `finishedAt` you have seen minus a minute, and skip the ids you already handled. Add
`withDetails()` to get payloads, comments and response fields too (at most 25 tasks per page).

**Open steps and chains.** Some task types leave a step's human open (`step.open()` in `listTaskTypes`): name one with
`approvers(List.of(Approver.human(1, humanId)))` or `Approver.email(1, address)`. A task type with `chainOverride` also
takes a whole chain:

```java
CreateTaskRequest.builder("approve_refund")
        .chain(List.of(
                ChainStep.human(humanId, Duration.ofHours(1)),
                ChainStep.consensus(
                        List.of(ChainApprover.email("cfo@example.com").decidingAlone(), ChainApprover.human(otherId)),
                        2,
                        Duration.ofDays(1))))
        .build();
```

**Files.** `file(FileUpload.of(path))` adds a file for the people answering; createTask uploads it first (streamed from
disk). Files that people send are in `decision().attachments()`: download them with `downloadTaskAttachment`. They are
not virus-scanned, and their names are written by people: never use a name as a path.

## Callbacks

TaskToHuman posts the finished task to your callback URL, signed with your workspace's signing secret. Check the **raw
body**, before any JSON parsing:

```java
CallbackVerifier verifier = new CallbackVerifier(System.getenv("TTH_SIGNING_SECRET")); // build once

// Spring MVC; any framework that gives you the bytes and the header works the same.
@PostMapping("/hooks/tasktohuman")
ResponseEntity<Void> decided(
        @RequestBody byte[] body, @RequestHeader(name = "TTH-Signature", required = false) String signature) {
    CallbackTask task;
    try {
        task = verifier.verify(body, signature);
    } catch (SignatureVerificationException e) {
        return ResponseEntity.badRequest().build();
    }
    // Skip a TTH-Event-Id you already handled, and act only when task.decision().automatic() is false.
    return ResponseEntity.noContent().build();
}
```

While you deploy a rotated secret, give both: `new CallbackVerifier(newSecret, oldSecret)`. Never log a full callback
body: comments and payloads can hold personal data.

## Sign in with OAuth

With OAuth, people connect your app to their workspace without giving you an API key: they sign in and choose a workspace
and Test or Live. One connection is for one workspace and one mode. Your app is a public client: there is no client secret.

**1. Register once** and keep the client id (or use the https URL of a client ID metadata document as the id):

```java
ClientRegistration app = OAuthClient.registerClient("My app", List.of("https://app.example.com/callback"));
```

A registered client that is not used for 30 days is deleted, unless a connection made with it can still refresh.

**2. Send the person to the sign-in page.** Keep `state` and `codeVerifier` in their server-side session:

```java
HttpOptions http = HttpOptions.defaults(); // one for the whole app, see "Your own HTTP"

OAuthClient oauth = OAuthClient.builder()
        .clientId(app.clientId())
        .redirectUri("https://app.example.com/callback")
        .http(http)
        .build(); // one for the whole app

Authorization authorization = oauth.createAuthorization();
session.setAttribute("state", authorization.state());
session.setAttribute("verifier", authorization.codeVerifier());
response.sendRedirect(authorization.url());
```

You can give `createAuthorization` your own `state`: unguessable, 1 to 1,024 printable ASCII characters.

**3. Handle the callback.** `parseCallback` throws an `OAuthException` when the person refused (`access_denied`) or the
callback does not belong to this sign-in (or has no parameters at all: `invalid_callback`). A code lasts 2 minutes and works once.

```java
String code = oauth.parseCallback(request.getQueryString(), state);
TokenSet tokens = oauth.exchangeCode(code, codeVerifier);
store.save(personId, tokens.toJson()); // a secret: encrypt it
```

**4. Use the connection.** An access token lasts 15 minutes. `OAuthSession` renews it by itself when 60 seconds or less are
left, or when the API refuses it with 401 `invalid_token` (the request is then sent once more):

```java
OAuthSession connection = new OAuthSession(
        oauth,
        TokenSet.fromJson(store.load(personId)),
        newTokens -> store.save(personId, newTokens.toJson()));

TaskToHuman tth = TaskToHuman.builder().accessTokenSource(connection).http(http).build();
```

You need one session and one client per connected person. They are light: give all of them the same `HttpOptions`, so that
they share one HTTP client.

- **Store the new tokens every time.** The server replaces the refresh token on each use. The session calls your function
  before it uses the new access token; if you lose the new set, the person must sign in again. If your function throws,
  the call fails and the next one tries to store the same set again. It runs on a thread of the SDK, so your transaction
  and thread-locals are not there.
- **Interrupting a caller is safe**: it stops waiting, but the refresh goes on and the new tokens are stored.
- **Share one session per connection** between threads: it never sends two refreshes at once.
- **Several processes** that use the same connection must share the stored tokens, and only one may refresh at a time: lock and
  reload the stored tokens around it. A replaced refresh token works for 60 more seconds, which covers a race, not
  separate copies: used later, it ends the connection for everyone.
- **`SignInRequiredException`** (`invalid_grant` from a refresh) means the connection is over: it was revoked, not
  refreshed for 60 days, or ended as above. Ask the person to sign in again and make a new session; this one stays ended
  and sends nothing more. Any other failure of a refresh (a network error, a 429) leaves the tokens as they were.
- When the same person connects the same app, workspace and mode again, the new connection replaces the earlier one.
- `oauth.revoke(tokens.refreshToken())` ends a connection.

You renew tokens elsewhere? Use `accessToken(token)` for a fixed one, or `accessTokenSource(() -> currentToken())`: any
`AccessTokenSource` is asked before every request. When the API refuses a token with 401 `invalid_token`, the client calls
`refreshAccessToken(refusedToken)` with that token and sends the request once more. By default that method asks
`accessToken()` again; override it to renew the token.

## Your own HTTP

Everything the SDK sends, sign-in included, goes through one small interface:

```java
public interface HttpTransport {
    TransportResponse send(TransportRequest request) throws IOException, InterruptedException;
}
```

A request has a method, a URI, headers, a body (`toBytes()`, or `openStream()` with its length) and a timeout. An answer
has a status, headers and the body's bytes. `HttpOptions` carries the transport with the timeout and the retries; give the
same options to `TaskToHuman.builder().http(…)` and `OAuthClient.builder().http(…)`.

**Your own `java.net.http.HttpClient`** (executor, proxy, SSL context, connect timeout, HTTP version):
`HttpOptions.builder().httpClient(httpClient).build()`. It must not follow redirects (the JDK's default).

**A circuit breaker**, here with [Resilience4j](https://resilience4j.readme.io) (not a dependency of the SDK):

```java
/** Sends every request through a Resilience4j circuit breaker. */
public final class CircuitBreakerTransport implements HttpTransport {
    private final HttpTransport next;
    private final CircuitBreaker breaker;

    public CircuitBreakerTransport(HttpTransport next, CircuitBreaker breaker) {
        this.next = next;
        this.breaker = breaker;
    }

    @Override
    public TransportResponse send(TransportRequest request) throws IOException, InterruptedException {
        try {
            return breaker.executeCallable(() -> next.send(request));
        } catch (IOException | InterruptedException | RuntimeException e) {
            throw e; // CallNotPermittedException (the circuit is open) reaches your code as it is.
        } catch (Exception e) {
            throw new IOException(e);
        }
    }
}
```

```java
HttpClient httpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .proxy(ProxySelector.of(new InetSocketAddress("proxy.internal", 3128)))
        .build(); // also: executor, sslContext, version

CircuitBreaker breaker = CircuitBreaker.of("tasktohuman", CircuitBreakerConfig.custom()
        // An HTTP answer is not an exception, so say which answers are failures.
        .recordResult(answer -> answer instanceof TransportResponse response && response.status() >= 500)
        .ignoreExceptions(InterruptedException.class)
        .build());

HttpOptions http = HttpOptions.builder()
        .transport(new CircuitBreakerTransport(new JdkHttpTransport(httpClient), breaker))
        .timeout(Duration.ofSeconds(10))
        .maxRetries(0) // only if your own policy retries
        .build();

TaskToHuman tth = TaskToHuman.builder().apiKey(apiKey).http(http).build();
```

**Another HTTP client**, here OkHttp:

```java
/** Sends every request with OkHttp. */
public final class OkHttpTransport implements HttpTransport {
    private final OkHttpClient client;

    public OkHttpTransport(OkHttpClient client) {
        // The SDK refuses redirects and does its own retries; share the pool and the dispatcher of your client.
        this.client = client.newBuilder().followRedirects(false).retryOnConnectionFailure(false).build();
    }

    @Override
    public TransportResponse send(TransportRequest request) throws IOException {
        Request.Builder builder = new Request.Builder().url(request.uri().toString());
        request.headers().forEach(builder::header);
        builder.method(request.method(), request.method().equals("GET") ? null : body(request.body()));

        var call = client.newCall(builder.build());
        call.timeout().timeout(request.timeout().toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
        try (Response response = call.execute()) {
            return new TransportResponse(response.code(), response.headers().toMultimap(), response.body().bytes());
        }
    }

    private static okhttp3.RequestBody body(RequestBody body) {
        if (body == null) {
            return okhttp3.RequestBody.create(new byte[0]);
        }
        return new okhttp3.RequestBody() {
            @Override
            public okhttp3.MediaType contentType() {
                return null; // Already in the request's headers.
            }

            @Override
            public long contentLength() throws IOException {
                return body.contentLength();
            }

            @Override
            public void writeTo(BufferedSink sink) throws IOException {
                try (Source source = Okio.source(body.openStream())) {
                    sink.writeAll(source);
                }
            }
        };
    }
}
```

What a transport must do: return every answer whatever its status, follow no redirects, and throw an `IOException` when no
answer arrived. A `RuntimeException` (such as an open circuit) is never retried or wrapped: it reaches your code.

### Retries, and combining them with yours

- **Retried by default** (2 times): 429, 500, 502, 503, 504, network errors and timeouts. The SDK waits the seconds in
  `Retry-After`; when it is more than 60, the exception is thrown at once with `retryAfter()`. Without the header it waits
  0.5 s, then 1 s.
- **Safe for creates**: every `createTask` carries an `Idempotency-Key`, the same on each retry, so a person is never
  asked twice.
- **Not repeated**: `cancelTask`, the exchange of a sign-in code and `registerClient` are retried only on 429, because
  repeating a lost success would do harm.
- **`timeout`** (30 seconds) counts per attempt, so a retried call can take longer.
- **A token refresh** has tighter limits, because the server takes a replaced refresh token for only 60 more seconds: an
  attempt takes at most 15 seconds, and none starts later than 45 seconds after the first. A `Retry-After` past that is
  not waited for: the exception is thrown and the tokens are kept.
- **`maxRetries(0)`** turns the SDK's retries off, so that your policy is the only one. One request is still sent again
  when an `OAuthSession` had to renew a refused token.

With your own policy:

- **Circuit breaker**: put it in the transport, as above. It then counts every attempt, and an open circuit also stops the
  SDK's retries, so you can keep them on. Count 5xx answers as failures, but not 4xx.
- **Your own retry**: set `maxRetries(0)` and put the retry around the SDK call, not in the transport. Give `createTask`
  your own idempotency key, outside the retry. Retry `RateLimitException`, `ServerException` and
  `ApiConnectionException`, honour `retryAfter()`, and do not retry `cancelTask` or `exchangeCode` after a lost answer.

### Tests

`TaskToHuman` is an interface: mock it. Or keep the real client and give it a fake `HttpTransport`, a fixed `Clock` and a
`Sleeper` that does not wait (all on `HttpOptions.builder()`). To make a mock fail, `ApiException.of(429, "rate_limited",
"Slow down.", Duration.ofSeconds(5))` gives the class the SDK would throw; the other exceptions have public constructors.

## Errors

Exceptions are unchecked and extend `TaskToHumanException`. When the API answered, it is an `ApiException` with
`status()`, `code()`, `title()`, `errors()` (by field), `traceId()`, `retryAfter()`, `problem()` and the raw
`document()`. **Branch on `code()`**, see the [errors page](https://docs.tasktohuman.com/errors). A wrong argument is an
`IllegalArgumentException`, before anything is sent.

| Exception | Status | Examples of `code()` |
| --- | --- | --- |
| `ValidationException` | 400, 413 | `validation_failed` (see `errors()`), `attachment_too_large` |
| `AuthenticationException` | 401 | `unauthorized` |
| `LimitReachedException` | 402 | `task_limit_reached` |
| `NotEnoughCreditsException` (a `LimitReachedException`) | 402 | `not_enough_credits`, with `needed()`, `available()`, `held()`, `reason()`, `autoBuy()` |
| `PermissionDeniedException` | 403 | `feature_not_in_plan` (with `problem().feature()`), `api_key_paused` |
| `NotFoundException` | 404 | `not_found` |
| `ConflictException` | 409 | `idempotency_conflict`, `task_already_finished` |
| `AttachmentRemovedException` | 410 | `attachment_removed` |
| `UnprocessableException` | 422 | `no_owner_available` |
| `RateLimitException` | 429 | `rate_limited` |
| `ServerException` | 5xx | `server_error` |
| `ApiConnectionException` | none | a network failure, a timeout, a refused redirect or an interrupted thread |
| `WaitTimeoutException` | none | `waitForDecision` ran out of time; see `task()` |
| `SignatureVerificationException` | none | a refused callback; see `reason()` |
| `OAuthException` | any | the sign-in server's `code()`, such as `access_denied` or `invalid_client` |
| `SignInRequiredException` (an `OAuthException`) | 400 | `invalid_grant`: the person must sign in again |

When `createTask` fails, `idempotencyKey()` on the exception is the key it used: try again with it and the person is still
asked only once. No exception, and no `toString()` of the SDK, holds a key, a token or a sign-in code. The `toString()` of a
task, a decision or a person shows ids and states only, never payloads, comments, names or addresses.

## Not in this version

- An asynchronous client (see [The client](#the-client)).
- Task-type webhook URLs (`POST /v1/hooks/{token}`), which are for no-code tools and take no API key.
- A web server or browser for the sign-in, and storage for tokens: those are your app's.

## Licence

Licensed under the Apache License, Version 2.0; see [LICENSE](./LICENSE) and [NOTICE](./NOTICE). You may use it freely in
free or commercial projects without publishing your own source code.

No warranty: the software is provided "AS IS", without warranties or conditions of any kind and without liability; see
sections 7 and 8 of the licence.

The licence covers the code only: the TaskToHuman name and logo are not licensed (see section 6).
