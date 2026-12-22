// The OAuth sign-in, the session that renews its tokens and the client's token credentials, against a local fake server.
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { after, describe, mock, test } from "node:test";
import { inspect } from "node:util";
import {
  APIConnectionError,
  AuthenticationError,
  ConflictError,
  OAuthClient,
  OAuthError,
  OAuthSession,
  SignInRequiredError,
  TaskToHuman,
  TaskToHumanError,
  type Me,
  type OAuthClientOptions,
  type TokenSet,
  type TokenSource,
} from "../src/index.js";
import { API_KEY, fakeApi, fixture, type FakeApi, type Handler, type Recorded, type Reply } from "./helpers.js";

// Built from parts, so the repository's secret scan does not take them for real tokens.
const access = (n: number | string) => ["tth", "oat", `ACCESSSECRET${n}`].join("_");
const refresh = (n: number | string) => ["tth", "ort", `REFRESHSECRET${n}`].join("_");
const CODE = "CODESECRET-0123456789";
const VERIFIER = `VERIFIERSECRET${"x".repeat(40)}`;
const CLIENT_ID = "tth_oac_client";
const REDIRECT = "https://app.example.com/tasktohuman/callback";
const FORM = "application/x-www-form-urlencoded";
const TOKEN = "/api/auth/oauth/token";
const METADATA = "/.well-known/oauth-authorization-server";

const me = fixture("me").response.body as Me;
const ok: Reply = { status: 200, body: me };
const invalidToken: Reply = {
  status: 401,
  headers: {
    "WWW-Authenticate": 'Bearer error="invalid_token", resource_metadata="https://api.example.com/x"',
    "Content-Type": "application/problem+json",
  },
  body: { title: "Sign in.", status: 401, code: "unauthorized" },
};
const invalidGrant: Reply = { status: 400, body: { error: "invalid_grant" } };
const answer = (n: number, extra: object = {}): Reply => ({
  status: 200,
  body: { access_token: access(n), token_type: "Bearer", expires_in: 900, refresh_token: refresh(n), scope: "tasks", ...extra },
});
const tokens = (secondsLeft = 900): TokenSet => ({
  accessToken: access(1),
  refreshToken: refresh(1),
  expiresAt: new Date(Date.now() + secondsLeft * 1000).toISOString(),
  scope: "tasks",
});

const servers: FakeApi[] = [];
after(async () => {
  await Promise.all(servers.map((s) => s.close()));
});

interface Fake extends FakeApi {
  oauth(options?: Partial<OAuthClientOptions>): OAuthClient;
  /** The requests to one path. */
  to(path: string): Recorded[];
}

/** A fake API and authorization server: `routes` answers by path, a list in order and its last entry from then on. */
async function server(routes: Record<string, Reply | "drop" | Handler | (Reply | "drop" | Handler)[]> = {}): Promise<Fake> {
  const counts = new Map<string, number>();
  const api = await fakeApi((req, index) => {
    const path = req.url.split("?")[0] ?? "";
    const n = counts.get(path) ?? 0;
    counts.set(path, n + 1);
    const route = routes[path] ?? (path === METADATA ? metadata() : { status: 404 });
    const reply = Array.isArray(route) ? route[Math.min(n, route.length - 1)]! : route;
    return typeof reply === "function" ? reply(req, index) : reply;
  });
  const metadata = (): Reply => ({
    status: 200,
    body: {
      issuer: api.url,
      authorization_endpoint: "https://app.example.com/oauth/authorize",
      token_endpoint: `${api.url}${TOKEN}`,
      registration_endpoint: `${api.url}/api/auth/oauth/register`,
      revocation_endpoint: `${api.url}/api/auth/oauth/revoke`,
    },
  });
  servers.push(api);
  return Object.assign(api, {
    oauth: (options = {}) => new OAuthClient({ clientId: CLIENT_ID, redirectUri: REDIRECT, issuer: api.url, ...options }),
    to: (path: string) => api.requests.filter((r) => r.url.split("?")[0] === path),
  });
}

const formOf = (req: Recorded | undefined) => Object.fromEntries(new URLSearchParams(req?.body));
const failure = (promise: Promise<unknown>) =>
  promise.then(
    () => assert.fail("it did not fail"),
    (error: unknown) => error,
  );
function noSecrets(...values: unknown[]): void {
  for (const value of values) {
    for (const text of [String(value), JSON.stringify(value) ?? "", inspect(value, { depth: 10, showHidden: true })]) {
      assert.doesNotMatch(text, /SECRET/);
    }
  }
}

describe("OAuthClient: starting the sign-in", () => {
  test("the authorization URL has every parameter, and the challenge is the verifier's SHA-256", async () => {
    const api = await server();
    const { url, state, codeVerifier } = await api.oauth().createAuthorization();
    const parsed = new URL(url);
    assert.equal(parsed.origin + parsed.pathname, "https://app.example.com/oauth/authorize");
    assert.deepEqual(Object.fromEntries(parsed.searchParams), {
      response_type: "code",
      client_id: CLIENT_ID,
      redirect_uri: REDIRECT,
      state,
      scope: "tasks",
      resource: `${api.url}/v1`,
      code_challenge: createHash("sha256").update(codeVerifier).digest("base64url"),
      code_challenge_method: "S256",
    });
    assert.match(codeVerifier, /^[A-Za-z0-9_-]{43,128}$/);
    assert.match(state, /^[A-Za-z0-9_-]{43}$/);
    assert.ok(!url.includes(codeVerifier));
  });

  test("every sign-in has its own state and verifier; a given state is used; the metadata is read once", async () => {
    const api = await server();
    const oauth = api.oauth();
    const [a, b] = await Promise.all([oauth.createAuthorization(), oauth.createAuthorization()]);
    assert.notEqual(a.state, b.state);
    assert.notEqual(a.codeVerifier, b.codeVerifier);
    const c = await oauth.createAuthorization("my state&1");
    assert.equal(c.state, "my state&1");
    assert.equal(new URL(c.url).searchParams.get("state"), "my state&1");
    assert.equal(api.to(METADATA).length, 1);
    assert.equal(api.requests[0]?.headers.authorization, undefined);
  });

  test("a bad state is refused before anything is sent", async () => {
    const api = await server();
    for (const state of ["", "é", "a\nb", "x".repeat(1025)]) {
      await assert.rejects(api.oauth().createAuthorization(state), TypeError);
    }
    assert.equal(api.requests.length, 0);
  });

  test("metadata of another issuer is refused, and the next call reads it again", async () => {
    const body = { issuer: "https://evil.example" };
    const api = await server({ [METADATA]: { status: 200, body } });
    const oauth = api.oauth();
    for (let i = 0; i < 2; i++) {
      await assert.rejects(oauth.createAuthorization(), { name: "OAuthError", code: "issuer_mismatch" });
    }
    assert.equal(api.to(METADATA).length, 2);
  });

  test("the token, registration and revocation endpoints must be on the issuer's origin, the authorize page on https", async () => {
    const attempt = (issuer: string, changes: object) => {
      const document = {
        issuer,
        authorization_endpoint: "https://app.example.com/authorize",
        token_endpoint: `${issuer}/token`,
        registration_endpoint: `${issuer}/register`,
        revocation_endpoint: `${issuer}/revoke`,
        ...changes,
      };
      const oauth = new OAuthClient({
        clientId: CLIENT_ID,
        redirectUri: REDIRECT,
        issuer,
        fetch: async () => Response.json(document),
      });
      return oauth.createAuthorization();
    };
    const https = "https://api.example.com";
    await attempt(https, { token_endpoint: `${https}:443/token` });
    await attempt("http://localhost:8080", { authorization_endpoint: "http://localhost:3000/authorize" });
    const refused: [string, object][] = [
      [https, { authorization_endpoint: undefined }],
      [https, { authorization_endpoint: "http://app.example.com/authorize" }],
      [https, { authorization_endpoint: "http://localhost/authorize" }],
      ["http://localhost:8080", { token_endpoint: "http://localhost:9090/token" }],
    ];
    for (const name of ["token_endpoint", "registration_endpoint", "revocation_endpoint"]) {
      for (const bad of [
        undefined,
        "nonsense",
        "http://api.example.com/x",
        "https://api.example.com:8443/x",
        "https://app.example.com/x",
        "https://api.example.com.evil.example/x",
        "https://api.example.com@evil.example/x",
      ]) {
        refused.push([https, { [name]: bad }]);
      }
    }
    for (const [issuer, changes] of refused) {
      const expected = { name: "OAuthError", code: "invalid_response" };
      await assert.rejects(attempt(issuer, changes), expected, JSON.stringify(changes));
    }
  });

  test("aborting one caller does not stop another's metadata request", async () => {
    let release = () => {};
    const gate = new Promise<void>((resolve) => (release = resolve));
    const api = await server({
      [METADATA]: async () => {
        await gate;
        return {
          status: 200,
          body: Object.fromEntries([
            ["issuer", api.url],
            ...["authorization", "token", "registration", "revocation"].map((n) => [`${n}_endpoint`, `${api.url}/${n}`]),
          ]),
        };
      },
    });
    const oauth = api.oauth();
    const controller = new AbortController();
    const aborted = failure(oauth.createAuthorization(undefined, { signal: controller.signal }));
    const other = oauth.createAuthorization();
    controller.abort(new Error("cancelled by caller"));
    assert.match(String(await aborted), /cancelled by caller/);
    release();
    assert.ok((await other).url.startsWith(`${api.url}/authorization?`));
  });

  test("the options are checked", () => {
    const good = { clientId: CLIENT_ID, redirectUri: REDIRECT };
    assert.equal(new OAuthClient(good).issuer, "https://api.tasktohuman.com");
    assert.equal(new OAuthClient(good).resource, "https://api.tasktohuman.com/v1");
    for (const bad of [
      { clientId: "" },
      { redirectUri: "/callback" },
      { issuer: "http://api.example.com" },
      { timeoutMs: 0 },
      { maxRetries: -1 },
    ]) {
      assert.throws(() => new OAuthClient({ ...good, ...bad }), TypeError, JSON.stringify(bad));
    }
  });
});

describe("OAuthClient: the callback", () => {
  const oauth = new OAuthClient({ clientId: CLIENT_ID, redirectUri: REDIRECT });
  const iss = "https://api.tasktohuman.com";
  const query = (values: Record<string, string>) => new URLSearchParams(values).toString();
  const good = query({ code: CODE, state: "s-1", iss });

  test("the code comes from a URL, a path, a query string or its parameters", () => {
    for (const callback of [
      `${REDIRECT}?${good}`,
      `${REDIRECT}?${good}#_`,
      new URL(`${REDIRECT}?${good}`),
      `/tasktohuman/callback?${good}`,
      `?${good}`,
      good,
      `code=${CODE}&state=s-1&iss=${iss}`, // the iss not percent-encoded
      new URLSearchParams(good),
    ]) {
      assert.equal(oauth.parseCallback(callback, "s-1"), CODE);
    }
  });

  test("a refusal, a wrong state, a wrong issuer and a missing code each have their own code", () => {
    const cases: [string, string][] = [
      [query({ error: "access_denied", state: "s-1", iss }), "access_denied"],
      [query({ error: "SECRET text", state: "s-1", iss }), "invalid_callback"],
      [query({ code: CODE, state: "s-2-SECRET", iss }), "state_mismatch"],
      [query({ code: CODE, iss }), "state_mismatch"],
      [query({ error: "access_denied", state: "s-2", iss }), "state_mismatch"],
      [query({ code: CODE, state: "s-1", iss: "https://evil.example" }), "issuer_mismatch"],
      [query({ code: CODE, state: "s-1" }), "issuer_mismatch"],
      [query({ state: "s-1", iss }), "invalid_callback"],
      [`${good}&code=${CODE}`, "invalid_callback"],
      [`${good}&state=s-1`, "state_mismatch"],
      [REDIRECT, "state_mismatch"],
    ];
    for (const [callback, code] of cases) {
      assert.throws(
        () => oauth.parseCallback(callback, "s-1"),
        (error: unknown) => {
          assert.ok(error instanceof OAuthError && error instanceof TaskToHumanError);
          assert.equal(error.code, code, callback);
          assert.equal(error.status, null);
          noSecrets(error);
          return true;
        },
      );
    }
  });

  test("a missing expected state is a TypeError, never a pass", () => {
    const noState = query({ code: CODE, iss });
    assert.throws(() => oauth.parseCallback(noState, ""), TypeError);
    assert.throws(() => oauth.parseCallback(noState, undefined as never), TypeError);
    assert.throws(() => oauth.parseCallback(noState, null as never), TypeError);
  });
});

describe("OAuthClient: tokens", () => {
  test("exchangeCode sends exactly the form fields and returns plain JSON", async () => {
    const api = await server({ [TOKEN]: answer(1) });
    const before = Date.now();
    const set = await api.oauth().exchangeCode(CODE, VERIFIER);
    const [req] = api.to(TOKEN);
    assert.equal(req?.method, "POST");
    assert.equal(req?.headers["content-type"], FORM);
    assert.equal(req?.headers.authorization, undefined);
    assert.deepEqual(formOf(req), {
      grant_type: "authorization_code",
      code: CODE,
      code_verifier: VERIFIER,
      client_id: CLIENT_ID,
      redirect_uri: REDIRECT,
      resource: `${api.url}/v1`,
    });
    assert.deepEqual([set.accessToken, set.refreshToken, set.scope], [access(1), refresh(1), "tasks"]);
    const expires = Date.parse(set.expiresAt);
    assert.ok(expires >= before + 900_000 && expires <= Date.now() + 900_000);
    assert.deepEqual(JSON.parse(JSON.stringify(set)), set);
  });

  test("exchangeCode is retried after a 429, never after a 5xx or a lost answer: a code works once", async () => {
    const slow: Reply = { status: 429, headers: { "Retry-After": "0" }, body: { error: "temporarily_unavailable" } };
    const limited = await server({ [TOKEN]: [slow, answer(1)] });
    assert.equal((await limited.oauth().exchangeCode(CODE, VERIFIER)).accessToken, access(1));

    const down = await server({ [TOKEN]: [{ status: 503, body: "down" }, answer(1)] });
    const error = await failure(down.oauth().exchangeCode(CODE, VERIFIER));
    assert.ok(error instanceof OAuthError);
    assert.deepEqual([error.status, error.code], [503, "server_error"]);
    const lost = await server({ [TOKEN]: ["drop", answer(1)] });
    await assert.rejects(lost.oauth().exchangeCode(CODE, VERIFIER), APIConnectionError);
    assert.deepEqual([limited, down, lost].map((s) => s.to(TOKEN).length), [2, 1, 1]);
  });

  test("a refused code is an OAuthError with the server's code, not SignInRequiredError", async () => {
    const api = await server({ [TOKEN]: invalidGrant });
    const error = await failure(api.oauth().exchangeCode(CODE, VERIFIER));
    assert.ok(error instanceof OAuthError && !(error instanceof SignInRequiredError));
    assert.deepEqual([error.name, error.status, error.code], ["OAuthError", 400, "invalid_grant"]);
    noSecrets(error);
  });

  test("an answer without tokens is invalid_response and shows nothing of it", async () => {
    const bodies = [{}, "<html>SECRET</html>", { access_token: access(1) }, { access_token: access(1), refresh_token: refresh(1), expires_in: "900" }];
    for (const body of bodies) {
      const api = await server({ [TOKEN]: { status: 200, body } });
      const error = await failure(api.oauth().exchangeCode(CODE, VERIFIER));
      assert.ok(error instanceof OAuthError);
      assert.equal(error.code, "invalid_response");
      noSecrets(error);
    }
  });

  test("refresh sends exactly the form fields and is retried after a lost answer", async () => {
    const api = await server({ [TOKEN]: ["drop", answer(2)] });
    const set = await api.oauth().refresh(refresh(1));
    assert.deepEqual([set.accessToken, set.refreshToken], [access(2), refresh(2)]);
    assert.equal(api.to(TOKEN).length, 2);
    for (const req of api.to(TOKEN)) {
      assert.equal(req.headers["content-type"], FORM);
      assert.deepEqual(formOf(req), { grant_type: "refresh_token", refresh_token: refresh(1), client_id: CLIENT_ID });
    }
  });

  test("revoke sends the token and the client", async () => {
    const api = await server({ "/api/auth/oauth/revoke": { status: 200 } });
    await api.oauth().revoke(refresh(1));
    const [req] = api.to("/api/auth/oauth/revoke");
    assert.equal(req?.headers["content-type"], FORM);
    assert.deepEqual(formOf(req), { token: refresh(1), client_id: CLIENT_ID });
  });

  test("a custom fetch sends every request", async () => {
    const api = await server({ [TOKEN]: answer(1) });
    const urls: string[] = [];
    const custom: typeof fetch = (input, init) => {
      urls.push(String(input));
      return fetch(input, init);
    };
    await api.oauth({ fetch: custom }).exchangeCode(CODE, VERIFIER);
    assert.deepEqual(urls, [`${api.url}${METADATA}`, `${api.url}${TOKEN}`]);
  });
});

describe("OAuthClient.registerClient", () => {
  const REGISTER = "/api/auth/oauth/register";

  test("sends the name and redirect URIs as JSON and returns the client", async () => {
    const api = await server({
      [REGISTER]: {
        status: 201,
        body: { client_id: CLIENT_ID, client_id_issued_at: 1_790_000_000, client_name: "Acme", redirect_uris: [REDIRECT] },
      },
    });
    const client = await OAuthClient.registerClient("Acme", [REDIRECT], { issuer: api.url });
    assert.deepEqual(client, {
      clientId: CLIENT_ID,
      clientName: "Acme",
      redirectUris: [REDIRECT],
      clientIdIssuedAt: 1_790_000_000,
    });
    const [req] = api.to(REGISTER);
    assert.equal(req?.headers["content-type"], "application/json");
    assert.deepEqual(JSON.parse(req?.body ?? ""), { client_name: "Acme", redirect_uris: [REDIRECT] });
  });

  test("a refusal has the server's code, also from a problem document", async () => {
    for (const [status, body, code] of [
      [400, { error: "invalid_redirect_uri" }, "invalid_redirect_uri"],
      [404, { title: "Off.", status: 404, code: "oauth_disabled" }, "oauth_disabled"],
    ] as const) {
      const api = await server({ [REGISTER]: { status, body } });
      const error = await failure(OAuthClient.registerClient("Acme", ["http://example.com"], { issuer: api.url }));
      assert.ok(error instanceof OAuthError);
      assert.deepEqual([error.status, error.code], [status, code]);
    }
  });
});

describe("OAuthSession", () => {
  test("the stored token is used while it has more than 60 seconds left, then renewed first", async (t) => {
    t.after(() => mock.timers.reset());
    mock.timers.enable({ apis: ["Date"], now: Date.parse("2026-12-22T10:00:00Z") });
    const api = await server({ [TOKEN]: [answer(2), answer(3)] });
    const session = new OAuthSession(api.oauth(), tokens(900));
    mock.timers.setTime(Date.parse("2026-12-22T10:13:59Z")); // 61 s left
    assert.equal(await session.accessToken(), access(1));
    assert.equal(api.requests.length, 0);
    mock.timers.setTime(Date.parse("2026-12-22T10:14:00Z")); // 60 s left
    assert.equal(await session.accessToken(), access(2));
    assert.equal(await session.accessToken(), access(2));
    mock.timers.setTime(Date.parse("2026-12-22T10:28:00Z")); // 60 s left of the second one
    assert.equal(await session.accessToken(), access(3));
    assert.deepEqual(api.to(TOKEN).map((r) => formOf(r)["refresh_token"]), [refresh(1), refresh(2)]);
  });

  test("onTokens has stored the new tokens before anyone gets the access token", async () => {
    const api = await server({ [TOKEN]: answer(2) });
    const events: string[] = [];
    const session = new OAuthSession(api.oauth(), tokens(0), async (set) => {
      events.push("storing");
      await new Promise((resolve) => setTimeout(resolve, 20));
      assert.deepEqual([set.accessToken, set.refreshToken], [access(2), refresh(2)]);
      events.push("stored");
    });
    await Promise.all([1, 2].map(async () => events.push(await session.accessToken())));
    assert.deepEqual(events, ["storing", "stored", access(2), access(2)]);
  });

  test("when onTokens fails, the tokens are offered to it again and not refreshed twice", async () => {
    const api = await server({ [TOKEN]: answer(2) });
    const seen: string[] = [];
    const session = new OAuthSession(api.oauth(), tokens(0), (set) => {
      seen.push(set.refreshToken);
      if (seen.length === 1) throw new Error("the database is down");
    });
    await assert.rejects(session.accessToken(), /the database is down/);
    assert.equal(await session.accessToken(), access(2));
    assert.deepEqual(seen, [refresh(2), refresh(2)]);
    assert.equal(api.to(TOKEN).length, 1);
  });

  test("callers at the same time share one refresh", async () => {
    const api = await server({ [TOKEN]: answer(2), "/v1/me": ok });
    const session = new OAuthSession(api.oauth(), tokens(30));
    const client = new TaskToHuman({ tokenSource: session, baseUrl: api.url });
    const results = await Promise.all([...Array(10)].map((_, i) => (i % 2 ? session.accessToken() : client.getMe())));
    assert.equal(results.length, 10);
    assert.equal(api.to(TOKEN).length, 1);
    assert.ok(api.to("/v1/me").every((r) => r.headers.authorization === `Bearer ${access(2)}`));
  });

  test("invalid_grant is a SignInRequiredError, and the session stays failed without asking again", async () => {
    const api = await server({ [TOKEN]: [invalidGrant, answer(2)] });
    const session = new OAuthSession(api.oauth(), tokens(0));
    for (let i = 0; i < 3; i++) {
      const error = await failure(session.accessToken(i === 2 ? { refusedToken: access(1) } : {}));
      assert.ok(error instanceof SignInRequiredError && error instanceof OAuthError);
      assert.deepEqual([error.name, error.code, error.status], ["SignInRequiredError", "invalid_grant", 400]);
      noSecrets(error);
    }
    assert.equal(api.to(TOKEN).length, 1);
  });

  test("a 429, a network error or invalid_target during the refresh keeps the tokens", async () => {
    const slow: Reply = { status: 429, headers: { "Retry-After": "120" }, body: { error: "temporarily_unavailable" } };
    const off: Reply = { status: 400, body: { error: "invalid_target" } };
    const api = await server({ [TOKEN]: [slow, "drop", off, answer(2)] });
    const session = new OAuthSession(api.oauth({ maxRetries: 0 }), tokens(0));
    const limited = await failure(session.accessToken());
    assert.ok(limited instanceof OAuthError && !(limited instanceof SignInRequiredError));
    assert.deepEqual([limited.code, limited.retryAfter], ["temporarily_unavailable", 120]);
    await assert.rejects(session.accessToken(), APIConnectionError);
    await assert.rejects(session.accessToken(), { code: "invalid_target" });
    assert.equal(await session.accessToken(), access(2));
    assert.ok(api.to(TOKEN).every((r) => formOf(r)["refresh_token"] === refresh(1)));
  });

  test("a 429 with a short Retry-After is retried like any request", async () => {
    const slow: Reply = { status: 429, headers: { "Retry-After": "0" }, body: { error: "temporarily_unavailable" } };
    const api = await server({ [TOKEN]: [slow, answer(2)] });
    assert.equal(await new OAuthSession(api.oauth(), tokens(0)).accessToken(), access(2));
  });

  test("a refused token is renewed only while it is the current one", async () => {
    const api = await server({ [TOKEN]: [answer(2), answer(3)] });
    const session = new OAuthSession(api.oauth(), tokens());
    assert.equal(await session.accessToken({ refusedToken: "another" }), access(1));
    assert.equal(api.requests.length, 0);
    assert.equal(await session.accessToken({ refusedToken: access(1) }), access(2));
    assert.equal(await session.accessToken({ refusedToken: access(1) }), access(2));
    assert.equal(api.to(TOKEN).length, 1);
  });

  describe("no attempt comes too late for a replaced refresh token (60 seconds)", () => {
    /** A session on a fake clock: every attempt takes `takesMs`, and every wait is over at once on that clock. */
    function onFakeClock(attempt: () => Response | "lost", takesMs: number, options: { timeoutMs?: number; oversleepMs?: number } = {}) {
      let now = Date.parse("2026-12-22T10:00:00Z");
      const first = now;
      const starts: number[] = [];
      const forms: string[] = [];
      const timeouts: number[] = [];
      const issuer = "https://api.example.com";
      mock.method(Date, "now", () => now);
      mock.method(globalThis, "setTimeout", (done: () => void, ms: number) => {
        now += ms + (options.oversleepMs ?? 0);
        queueMicrotask(done);
      });
      mock.method(AbortSignal, "timeout", (ms: number) => {
        timeouts.push(ms);
        return new AbortController().signal;
      });
      const fake: typeof fetch = async (input, init) => {
        if (String(input).endsWith(METADATA)) {
          const endpoints = ["authorization", "token", "registration", "revocation"].map((n) => [`${n}_endpoint`, `${issuer}/${n}`]);
          return Response.json({ issuer, ...Object.fromEntries(endpoints) });
        }
        starts.push((now - first) / 1000);
        forms.push(new URLSearchParams(String(init?.body)).get("refresh_token") ?? "");
        now += takesMs;
        const reply = attempt();
        if (reply === "lost") throw new TypeError("fetch failed");
        return reply;
      };
      const { timeoutMs = 30_000 } = options;
      const oauth = new OAuthClient({ clientId: CLIENT_ID, redirectUri: REDIRECT, issuer, fetch: fake, maxRetries: 9, timeoutMs });
      const session = new OAuthSession(oauth, { ...tokens(), expiresAt: new Date(first).toISOString() });
      return { session, starts, forms, timeouts };
    }
    const limited = (seconds: number) =>
      Response.json({ error: "temporarily_unavailable" }, { status: 429, headers: { "Retry-After": String(seconds) } });

    test("lost answers: 15 seconds an attempt, and none starts after 45 seconds", async (t) => {
      t.after(() => mock.restoreAll());
      const slow = onFakeClock(() => "lost", 15_000);
      await assert.rejects(slow.session.accessToken(), APIConnectionError);
      assert.deepEqual(slow.starts, [0, 15.5, 31.5]);
      assert.deepEqual(slow.timeouts, [30_000, 15_000, 15_000, 15_000]); // the metadata first
      mock.restoreAll();
      const quick = onFakeClock(() => "lost", 5_000, { timeoutMs: 5_000 });
      await assert.rejects(quick.session.accessToken(), APIConnectionError);
      assert.deepEqual(quick.starts, [0, 5.5, 11.5, 18.5, 27.5, 40.5]);
      assert.ok(quick.timeouts.every((ms) => ms === 5_000));
    });

    test("a Retry-After past the limit is not waited for, and the next call has the same tokens", async (t) => {
      t.after(() => mock.restoreAll());
      const replies = [limited(46), limited(45), Response.json(answer(2).body)];
      const { session, starts, forms } = onFakeClock(() => replies.shift()!, 0);
      const error = await failure(session.accessToken());
      assert.ok(error instanceof OAuthError && !(error instanceof SignInRequiredError));
      assert.deepEqual([error.code, error.retryAfter], ["temporarily_unavailable", 46]);
      assert.equal(await session.accessToken(), access(2));
      assert.deepEqual(starts, [0, 0, 45]);
      assert.deepEqual(forms, [refresh(1), refresh(1), refresh(1)]);
    });

    test("a wait that took much longer than asked (a computer asleep) ends the retries", async (t) => {
      t.after(() => mock.restoreAll());
      const { session, starts } = onFakeClock(() => "lost", 0, { oversleepMs: 60_000 });
      await assert.rejects(session.accessToken(), APIConnectionError);
      assert.deepEqual(starts, [0]);
    });
  });

  test("callers that share a failed refresh get their own errors: each keeps its idempotency key", async () => {
    const api = await server({ [TOKEN]: invalidGrant });
    const client = new TaskToHuman({ tokenSource: new OAuthSession(api.oauth(), tokens(0)), baseUrl: api.url });
    const keys = ["refund-1", "refund-2"];
    const errors = await Promise.all(keys.map((idempotencyKey) => failure(client.createTask({ task_type: "t" }, { idempotencyKey }))));
    assert.deepEqual(errors.map((e) => (e as TaskToHumanError).idempotencyKey), keys);
    assert.equal(api.to(TOKEN).length, 1);
  });

  test("bad tokens are refused, and neither the client nor the session shows its secrets", async () => {
    const api = await server({ [TOKEN]: "drop" });
    const oauth = api.oauth({ maxRetries: 0 });
    for (const bad of [{ accessToken: "" }, { refreshToken: undefined }, { expiresAt: "SECRET" }]) {
      assert.throws(
        () => new OAuthSession(oauth, { ...tokens(), ...bad } as TokenSet),
        (error: unknown) => error instanceof TypeError && !/SECRET/.test(String(error)),
      );
    }
    const session = new OAuthSession(oauth, tokens(0));
    const error = (await failure(session.accessToken())) as Error;
    noSecrets(session, oauth, error, error.cause, new TaskToHuman({ tokenSource: session }));
  });
});

describe("the client's credential", () => {
  test("exactly one of apiKey, accessToken and tokenSource", () => {
    const source: TokenSource = { accessToken: () => access(1) };
    const bad = [
      {},
      { apiKey: undefined },
      { apiKey: API_KEY, accessToken: access(1) },
      { apiKey: API_KEY, tokenSource: source },
      { accessToken: access(1), tokenSource: source },
    ];
    for (const options of bad) assert.throws(() => new TaskToHuman(options), /exactly one of/);
    assert.throws(() => new TaskToHuman({ tokenSource: {} as never }), /accessToken\(\) method/);
    assert.throws(
      () => new TaskToHuman({ accessToken: `${access(1)}\nx` }),
      (error: unknown) => error instanceof TypeError && !/SECRET/.test(error.message),
    );
  });

  test("a fixed access token is sent, and its 401 is the error at once; so is an API key's", async () => {
    const api = await server({ "/v1/me": invalidToken });
    for (const credential of [{ accessToken: access(1) }, { apiKey: API_KEY }]) {
      const error = await failure(new TaskToHuman({ ...credential, baseUrl: api.url }).getMe());
      assert.ok(error instanceof AuthenticationError);
      noSecrets(error);
    }
    assert.deepEqual(api.requests.map((r) => r.headers.authorization), [`Bearer ${access(1)}`, `Bearer ${API_KEY}`]);
  });

  test("the source is asked before every request, retries included", async () => {
    let n = 0;
    const api = await server({ "/v1/me": [{ status: 503, headers: { "Retry-After": "0" } }, ok] });
    const client = new TaskToHuman({ tokenSource: { accessToken: () => access(++n) }, baseUrl: api.url });
    assert.deepEqual(await client.getMe(), me);
    await client.getMe();
    assert.deepEqual(api.requests.map((r) => r.headers.authorization), [1, 2, 3].map((i) => `Bearer ${access(i)}`));
  });

  test("after a 401 invalid_token the source is asked once, with the token that was refused", async () => {
    const asked: unknown[] = [];
    const api = await server({ "/v1/me": [invalidToken, { status: 503, headers: { "Retry-After": "0" } }, ok] });
    const source: TokenSource = { accessToken: (options) => access(asked.push(options)) };
    await new TaskToHuman({ tokenSource: source, baseUrl: api.url }).getMe();
    assert.deepEqual(asked, [{}, { refusedToken: access(1) }, {}]);
    assert.deepEqual(api.requests.map((r) => r.headers.authorization), [1, 2, 3].map((i) => `Bearer ${access(i)}`));
  });

  test("another caller's refresh that finishes just before the source is asked is not repeated", async () => {
    const api = await server({
      [TOKEN]: [answer(2), answer(3)],
      "/v1/me": (req) => (req.headers.authorization === `Bearer ${access(2)}` ? ok : invalidToken),
    });
    const session = new OAuthSession(api.oauth(), tokens());
    const source: TokenSource = {
      accessToken: async (options) => {
        if (options?.refusedToken) await session.accessToken({ refusedToken: access(1) }); // the other caller
        return session.accessToken(options);
      },
    };
    assert.deepEqual(await new TaskToHuman({ tokenSource: source, baseUrl: api.url }).getMe(), me);
    assert.equal(api.to(TOKEN).length, 1);
  });

  test("a 401 invalid_token renews once and sends the request once more, with maxRetries 0 too", async () => {
    const api = await server({ [TOKEN]: answer(2), "/v1/me": [invalidToken, ok] });
    const stored: string[] = [];
    const session = new OAuthSession(api.oauth(), tokens(900), (set) => void stored.push(set.refreshToken));
    const client = new TaskToHuman({ tokenSource: session, baseUrl: api.url, maxRetries: 0 });
    assert.deepEqual(await client.getMe(), me);
    assert.deepEqual(api.to("/v1/me").map((r) => r.headers.authorization), [`Bearer ${access(1)}`, `Bearer ${access(2)}`]);
    assert.deepEqual(stored, [refresh(2)]);
  });

  test("the request sent again is the same: body and idempotency key, and a cancel too", async () => {
    const id = "01a1e3a7-6489-7106-aa3a-c976287f9999";
    const finished: Reply = { status: 409, body: { title: "Finished.", status: 409, code: "task_already_finished" } };
    const api = await server({
      [TOKEN]: [answer(2), answer(3)],
      "/v1/tasks": [invalidToken, { status: 201, body: fixture("create").response.body }],
      [`/v1/tasks/${id}/cancel`]: [invalidToken, finished],
    });
    const client = new TaskToHuman({ tokenSource: new OAuthSession(api.oauth(), tokens()), baseUrl: api.url });
    await client.createTask({ task_type: "approve_refund" });
    const [first, second] = api.to("/v1/tasks");
    assert.equal(first?.body, second?.body);
    assert.equal(first?.headers["idempotency-key"], second?.headers["idempotency-key"]);
    await assert.rejects(client.cancelTask(id), ConflictError);
    assert.equal(api.to(`/v1/tasks/${id}/cancel`).length, 2);
  });

  test("a second 401 is the error", async () => {
    const api = await server({ [TOKEN]: [answer(2), answer(3)], "/v1/me": invalidToken });
    const client = new TaskToHuman({ tokenSource: new OAuthSession(api.oauth(), tokens()), baseUrl: api.url });
    const error = await failure(client.getMe());
    assert.ok(error instanceof AuthenticationError);
    noSecrets(error);
    assert.equal(api.to("/v1/me").length, 2);
    assert.equal(api.to(TOKEN).length, 1);
  });

  test("a 401 without invalid_token does not renew", async () => {
    const api = await server({ "/v1/me": { status: 401, headers: { "WWW-Authenticate": "Bearer" } } });
    const client = new TaskToHuman({ tokenSource: new OAuthSession(api.oauth(), tokens()), baseUrl: api.url });
    await assert.rejects(client.getMe(), AuthenticationError);
    assert.equal(api.requests.length, 1);
  });

  test("requests refused together renew once, also one whose 401 comes after the renewal", async () => {
    const slow: Handler = async (req) => {
      if (req.headers.authorization !== `Bearer ${access(1)}`) return ok;
      if (api.to("/v1/me").length % 5 === 0) await new Promise((resolve) => setTimeout(resolve, 150));
      return invalidToken;
    };
    const api = await server({ [TOKEN]: [answer(2), answer(3)], "/v1/me": slow });
    const client = new TaskToHuman({ tokenSource: new OAuthSession(api.oauth(), tokens()), baseUrl: api.url });
    await Promise.all([...Array(20)].map(() => client.getMe()));
    assert.equal(api.to(TOKEN).length, 1);
    assert.equal(api.to("/v1/me").filter((r) => r.headers.authorization === `Bearer ${access(2)}`).length, 20);
  });

  test("a revoked connection ends in SignInRequiredError", async () => {
    const api = await server({ [TOKEN]: invalidGrant, "/v1/me": invalidToken });
    const client = new TaskToHuman({ tokenSource: new OAuthSession(api.oauth(), tokens()), baseUrl: api.url });
    await assert.rejects(client.getMe(), SignInRequiredError);
    await assert.rejects(client.getMe(), SignInRequiredError);
    assert.equal(api.to("/v1/me").length, 1);
  });

  test("a source that gives no token is a TypeError, and a signal ends the wait for one", async () => {
    const api = await server();
    const empty = new TaskToHuman({ tokenSource: { accessToken: () => undefined as never }, baseUrl: api.url });
    await assert.rejects(empty.getMe(), TypeError);
    const never = new TaskToHuman({ tokenSource: { accessToken: () => new Promise(() => {}) }, baseUrl: api.url });
    const controller = new AbortController();
    setTimeout(() => controller.abort(new Error("cancelled by caller")), 20);
    await assert.rejects(never.getMe({ signal: controller.signal }), /cancelled by caller/);
    assert.equal(api.requests.length, 0);
  });
});
