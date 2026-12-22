import { APIConnectionError, OAuthError, SignInRequiredError } from "./errors.js";
import {
  abortable,
  exchange,
  httpSettings,
  isSecure,
  normalizeBaseUrl,
  parseJson,
  type HttpOptions,
  type HttpSettings,
  type RetryMode,
} from "./http.js";
import type { CallOptions } from "./client.js";

const DEFAULT_ISSUER = "https://api.tasktohuman.com";
/** The one scope there is: create and read tasks in the connected workspace. */
const SCOPE = "tasks";
/** An access token with less than this left is renewed before it is used. */
const RENEW_BEFORE_MS = 60_000;
/**
 * A replaced refresh token works for 60 more seconds; sent later, it ends the connection. An attempt whose answer was
 * lost may have replaced it, so every attempt of one refresh must reach the server well within that time.
 */
const REFRESH_TIMEOUT_MS = 15_000;
const REFRESH_START_WITHIN_MS = 45_000;
/** What the server accepts as `state`. */
const STATE = /^[\x20-\x7e]{1,1024}$/;

/** Anything that gives the current access token: an `OAuthSession`, or your own. */
export interface TokenSource {
  /**
   * The access token to send now; asked before every request. `refusedToken` is set when the API just refused that
   * token (401 `invalid_token`): return another one. If it is still the current one, renew it, whatever its age; if a
   * request running at the same time already renewed it, return the current one.
   */
  accessToken(options?: { refusedToken?: string }): string | Promise<string>;
}

/**
 * The tokens of one connection: plain JSON, so `JSON.stringify` and `JSON.parse` are all you need to store it. It is a
 * secret, like an API key: store it encrypted or in a secret store, and never log it.
 */
export interface TokenSet {
  /** Sent on every request; lasts 15 minutes. */
  accessToken: string;
  /** Gets the next tokens. It works once: every refresh gives a new one. */
  refreshToken: string;
  /** When the access token expires, ISO 8601 in UTC. */
  expiresAt: string;
  scope: string;
}

/** What a sign-in starts with: send the browser to `url`, keep `state` and `codeVerifier` for the callback. */
export interface AuthorizationRequest {
  url: string;
  state: string;
  /** A secret of this one sign-in: keep it on the server or in an encrypted, http-only cookie. */
  codeVerifier: string;
}

export interface OAuthClientOptions extends HttpOptions {
  /** From `OAuthClient.registerClient` (tth_oac_…), or the https URL of your client ID metadata document. */
  clientId: string;
  /** Where the browser comes back: one of the client's registered redirect URIs. */
  redirectUri: string;
  /** Default https://api.tasktohuman.com. Plain http is accepted only for localhost. */
  issuer?: string;
  /** What the tokens are for. Default `<issuer>/v1`, the API this SDK calls. */
  resource?: string;
}

export interface RegisterClientOptions extends HttpOptions, CallOptions {
  /** Default https://api.tasktohuman.com. */
  issuer?: string;
}

/** The registration's answer. Keep `clientId`: register once, not at every sign-in. It is not a secret. */
export interface RegisteredClient {
  clientId: string;
  clientName: string;
  redirectUris: string[];
  /** Unix seconds, or null when the server did not say. */
  clientIdIssuedAt: number | null;
}

interface Endpoints {
  authorization: string;
  token: string;
  registration: string;
  revocation: string;
}

/**
 * The OAuth sign-in of a public client (authorization code with PKCE, no client secret). Make one and keep it: it
 * reads the server's metadata once.
 */
export class OAuthClient {
  readonly clientId: string;
  readonly redirectUri: string;
  readonly issuer: string;
  readonly resource: string;
  readonly #http: HttpSettings;
  #endpoints: Promise<Endpoints> | undefined;

  constructor(options: OAuthClientOptions) {
    const { clientId, redirectUri } = options ?? {};
    if (typeof clientId !== "string" || clientId.trim() === "") throw new TypeError("OAuthClient: clientId is required.");
    if (typeof redirectUri !== "string" || !URL.canParse(redirectUri)) {
      throw new TypeError("OAuthClient: redirectUri must be an absolute URL.");
    }
    this.clientId = clientId.trim();
    this.redirectUri = redirectUri;
    this.issuer = normalizeBaseUrl(options.issuer ?? DEFAULT_ISSUER, "OAuthClient: issuer");
    this.resource = options.resource ?? `${this.issuer}/v1`;
    this.#http = httpSettings(options, "OAuthClient");
  }

  /**
   * Registers a client and returns its `clientId`. Do it once, when you set your app up, and store the id: a client
   * that is not used for 30 days is deleted, unless a connection made with it can still refresh. Redirect URIs are https,
   * or http on localhost, 127.0.0.1 or [::1]; at most 10. The person sees `name` when they are asked to allow access.
   */
  static async registerClient(
    name: string,
    redirectUris: readonly string[],
    options: RegisterClientOptions = {},
  ): Promise<RegisteredClient> {
    const http = httpSettings(options, "registerClient");
    const issuer = normalizeBaseUrl(options.issuer ?? DEFAULT_ISSUER, "registerClient: issuer");
    const { registration } = await discover(http, issuer, options.signal);
    const { status, json } = await call(http, "POST", registration, {
      type: "application/json",
      body: JSON.stringify({ client_name: name, redirect_uris: redirectUris }),
      retry: "rate-limit-only",
      signal: options.signal,
    });
    const clientId = json["client_id"];
    if (typeof clientId !== "string" || clientId === "") throw invalidResponse(status);
    const uris = json["redirect_uris"];
    const issuedAt = json["client_id_issued_at"];
    return {
      clientId,
      clientName: typeof json["client_name"] === "string" ? json["client_name"] : name,
      redirectUris: Array.isArray(uris) ? uris.map(String) : [...redirectUris],
      clientIdIssuedAt: typeof issuedAt === "number" ? issuedAt : null,
    };
  }

  /**
   * Starts a sign-in: the URL to send the person's browser to, with a new PKCE pair and, unless you give one, a random
   * `state`. Keep `state` and `codeVerifier` in the person's session until the callback.
   */
  async createAuthorization(state?: string, options: CallOptions = {}): Promise<AuthorizationRequest> {
    const usedState = state ?? randomText();
    if (typeof usedState !== "string" || !STATE.test(usedState)) {
      throw new TypeError("createAuthorization: state must be 1 to 1024 printable ASCII characters.");
    }
    const codeVerifier = randomText();
    const digest = await globalThis.crypto.subtle.digest("SHA-256", new TextEncoder().encode(codeVerifier));
    const url = new URL((await this.#discover(options.signal)).authorization);
    const parameters = {
      response_type: "code",
      client_id: this.clientId,
      redirect_uri: this.redirectUri,
      state: usedState,
      scope: SCOPE,
      resource: this.resource,
      code_challenge: base64Url(new Uint8Array(digest)),
      code_challenge_method: "S256",
    };
    for (const [name, value] of Object.entries(parameters)) url.searchParams.set(name, value);
    return { url: url.href, state: usedState, codeVerifier };
  }

  /**
   * Reads the callback and returns its `code`. Give it the callback's URL (`req.url` works too), its query string or
   * its `URLSearchParams`, and the `state` you kept.
   *
   * Throws an OAuthError with the code `state_mismatch` (not the sign-in this person started), `issuer_mismatch`
   * (not an answer from TaskToHuman), `access_denied` (the person cancelled) or `invalid_callback` (no code).
   */
  parseCallback(callback: string | URL | URLSearchParams, expectedState: string): string {
    if (typeof expectedState !== "string" || expectedState === "") {
      throw new TypeError("parseCallback: expectedState is required (the state of createAuthorization).");
    }
    const query = queryOf(callback);
    // A repeated parameter is no value (RFC 6749, 3.1).
    const one = (name: string) => (query.getAll(name).length === 1 ? query.get(name) : null);
    if (one("state") !== expectedState) {
      throw new OAuthError("The callback's state is not the one this sign-in started with. Start again.", "state_mismatch");
    }
    if (one("iss") !== this.issuer) {
      throw new OAuthError(`The callback's iss is not ${this.issuer}: the answer is not from it.`, "issuer_mismatch");
    }
    if (query.has("error")) {
      const code = errorCode(one("error")) ?? "invalid_callback";
      const what = code === "access_denied" ? "The person did not allow access" : "The sign-in failed";
      throw new OAuthError(`${what} (${code}).`, code);
    }
    const code = one("code");
    if (!code) throw new OAuthError("The callback has no code.", "invalid_callback");
    return code;
  }

  /**
   * Exchanges the callback's code for the first tokens. A code lasts 2 minutes and works once, so this is retried only
   * after a 429; after any other failure, start the sign-in again.
   */
  async exchangeCode(code: string, codeVerifier: string, options: CallOptions = {}): Promise<TokenSet> {
    const form = {
      grant_type: "authorization_code",
      code: required(code, "exchangeCode: code"),
      code_verifier: required(codeVerifier, "exchangeCode: codeVerifier"),
      client_id: this.clientId,
      redirect_uri: this.redirectUri,
      resource: this.resource,
    };
    const { token } = await this.#discover(options.signal);
    const { status, json } = await call(this.#http, "POST", token, {
      ...formBody(form),
      retry: "rate-limit-only",
      signal: options.signal,
    });
    return tokenSet(status, json);
  }

  /**
   * Gets the next tokens. The refresh token you pass is replaced: store the answer before you use it, and never use the
   * old one again (it works for 60 more seconds, for a lost answer; later it ends the connection). An `OAuthSession`
   * does all this for you. Throws SignInRequiredError when the connection is over.
   *
   * An attempt takes at most 15 seconds (or `timeoutMs`, if shorter) and none starts more than 45 seconds after the
   * first, so a retry never comes too late for a replaced refresh token. A longer Retry-After is not waited for. It
   * takes no `signal`: an aborted refresh could lose the new tokens.
   */
  async refresh(refreshToken: string): Promise<TokenSet> {
    const form = {
      grant_type: "refresh_token",
      refresh_token: required(refreshToken, "refresh: refreshToken"),
      client_id: this.clientId,
    };
    const { token } = await this.#discover();
    try {
      const http = { ...this.#http, timeoutMs: Math.min(this.#http.timeoutMs, REFRESH_TIMEOUT_MS) };
      const { status, json } = await call(http, "POST", token, {
        ...formBody(form),
        retry: "safe",
        startWithinMs: REFRESH_START_WITHIN_MS,
      });
      return tokenSet(status, json, refreshToken);
    } catch (error) {
      if (error instanceof OAuthError && error.code === "invalid_grant") throw signInRequired(error.status);
      throw error;
    }
  }

  /** Ends the connection. Either of its tokens does; the server answers the same when it had already ended. */
  async revoke(token: string, options: CallOptions = {}): Promise<void> {
    const form = { token: required(token, "revoke: token"), client_id: this.clientId };
    const { revocation } = await this.#discover(options.signal);
    await call(this.#http, "POST", revocation, { ...formBody(form), retry: "safe", signal: options.signal });
  }

  /** The endpoints, read once. The request is shared, so one caller's `signal` only ends that caller's wait. */
  #discover(signal?: AbortSignal): Promise<Endpoints> {
    if (this.#endpoints === undefined) {
      const reading = discover(this.#http, this.issuer);
      this.#endpoints = reading;
      reading.catch(() => {
        this.#endpoints = undefined; // the next call tries again
      });
    }
    return abortable(this.#endpoints, signal);
  }
}

/**
 * The tokens of one connection, renewed by themselves: pass it as `tokenSource` to `TaskToHuman`. Use one session per
 * connection in a process. Several processes that use the same connection must share the stored tokens: a refresh
 * replaces the refresh token, and an old copy used more than 60 seconds later ends the connection.
 */
export class OAuthSession implements TokenSource {
  readonly #client: OAuthClient;
  readonly #onTokens: ((tokens: TokenSet) => void | Promise<void>) | undefined;
  #tokens: TokenSet;
  /** Renewed tokens that `onTokens` has not stored yet. They are not used before it has. */
  #unsaved: TokenSet | undefined;
  #renewal: Promise<string> | undefined;
  /** The status of the refusal that ended the connection. */
  #over: { status: number | null } | undefined;

  /**
   * `onTokens` is called with the new tokens after every refresh, and awaited before the new access token is used:
   * store them there, in place of the old ones. If they are lost, the person must sign in again. When it throws, the
   * call that needed the token fails with that error and the next one calls `onTokens` again with the same tokens. Do
   * not use this session inside it.
   */
  constructor(client: OAuthClient, tokens: TokenSet, onTokens?: (tokens: TokenSet) => void | Promise<void>) {
    required(tokens?.accessToken, "OAuthSession: tokens.accessToken");
    required(tokens.refreshToken, "OAuthSession: tokens.refreshToken");
    if (Number.isNaN(new Date(tokens.expiresAt).getTime())) {
      throw new TypeError("OAuthSession: tokens.expiresAt must be an ISO 8601 time.");
    }
    this.#client = client;
    this.#tokens = { ...tokens };
    this.#onTokens = onTokens;
  }

  /**
   * The access token while it has more than 60 seconds left; otherwise a new one. With `refusedToken`, also a new one
   * when that is still the current token. Callers at the same time share one refresh. Throws SignInRequiredError, from then on, when the connection is over.
   */
  async accessToken(options: { refusedToken?: string } = {}): Promise<string> {
    if (this.#over) throw signInRequired(this.#over.status);
    const current = this.#tokens.accessToken;
    if (options.refusedToken !== current && this.#unsaved === undefined && this.#isFresh()) return current;
    this.#renewal ??= this.#renew().finally(() => {
      this.#renewal = undefined;
    });
    try {
      return await this.#renewal;
    } catch (error) {
      throw ownCopy(error);
    }
  }

  async #renew(): Promise<string> {
    if (this.#unsaved !== undefined) {
      await this.#save(this.#unsaved);
      if (this.#isFresh()) return this.#tokens.accessToken;
    }
    try {
      this.#unsaved = await this.#client.refresh(this.#tokens.refreshToken);
    } catch (error) {
      if (error instanceof SignInRequiredError) this.#over = { status: error.status };
      throw error;
    }
    await this.#save(this.#unsaved);
    return this.#tokens.accessToken;
  }

  async #save(tokens: TokenSet): Promise<void> {
    await this.#onTokens?.({ ...tokens });
    this.#tokens = tokens;
    this.#unsaved = undefined;
  }

  #isFresh(): boolean {
    return new Date(this.#tokens.expiresAt).getTime() - Date.now() > RENEW_BEFORE_MS;
  }
}

/** Reads the authorization server's metadata (RFC 8414) and checks that it is the issuer's own. */
async function discover(http: HttpSettings, issuer: string, signal?: AbortSignal): Promise<Endpoints> {
  const url = `${issuer}/.well-known/oauth-authorization-server`;
  const { status, json } = await call(http, "GET", url, { retry: "safe", signal });
  if (json["issuer"] !== issuer) {
    throw new OAuthError(`The metadata at ${url} is of another issuer.`, "issuer_mismatch", status);
  }
  const { protocol, origin } = new URL(issuer);
  const endpoint = (name: string, where: (url: URL) => boolean): string => {
    const value = json[name];
    if (typeof value !== "string" || !URL.canParse(value) || !where(new URL(value))) throw invalidResponse(status);
    return value;
  };
  // Codes and tokens go only to the issuer's own origin. That is https, or http when the issuer itself is on this
  // computer (the only http issuer there can be). The page the person signs in on may be on another host.
  const own = (url: URL) => url.origin === origin;
  const secure = (url: URL) => url.protocol === "https:" || (protocol === "http:" && isSecure(url));
  return {
    authorization: endpoint("authorization_endpoint", secure),
    token: endpoint("token_endpoint", own),
    registration: endpoint("registration_endpoint", own),
    revocation: endpoint("revocation_endpoint", own),
  };
}

interface Call {
  /** The body and its Content-Type. */
  body?: string;
  type?: string;
  retry: RetryMode;
  startWithinMs?: number;
  signal?: AbortSignal | undefined;
}

/** One request to the authorization server, without an Authorization header. `json` is empty when there is none. */
async function call(
  http: HttpSettings,
  method: "GET" | "POST",
  url: string,
  { body, type, ...sending }: Call,
): Promise<{ status: number; json: Record<string, unknown> }> {
  const headers: Record<string, string> = { Accept: "application/json" };
  if (type !== undefined) headers["Content-Type"] = type;
  const { status, value } = await exchange(http, {
    method,
    url,
    headers,
    body,
    ...sending,
    read: (response) => response.text(),
    toError: serverError,
  });
  const json = parseJson(value);
  return { status, json: typeof json === "object" && json !== null ? (json as Record<string, unknown>) : {} };
}

function formBody(fields: Record<string, string>): { type: string; body: string } {
  return { type: "application/x-www-form-urlencoded", body: new URLSearchParams(fields).toString() };
}

/** OAuth's `{ error }`, or the `code` of a problem document. Only the code is shown, never the rest of the answer. */
function serverError(status: number, body: unknown, retryAfter: number | null): OAuthError {
  const { error, code } = (typeof body === "object" && body !== null ? body : {}) as { error?: unknown; code?: unknown };
  const name = errorCode(error) ?? errorCode(code) ?? (status >= 500 ? "server_error" : `http_${status}`);
  return new OAuthError(`The sign-in server refused the request (${status} ${name}).`, name, status, retryAfter);
}

/** An error code as OAuth and the API write them; undefined for anything else, which could be any text. */
function errorCode(value: unknown): string | undefined {
  return typeof value === "string" && /^[a-z_]{1,64}$/.test(value) ? value : undefined;
}

function invalidResponse(status: number): OAuthError {
  return new OAuthError(`The sign-in server's answer (${status}) is not what the SDK expects.`, "invalid_response", status);
}

function signInRequired(status: number | null): SignInRequiredError {
  return new SignInRequiredError(
    "The connection to TaskToHuman is over (invalid_grant): the person must sign in again.",
    "invalid_grant",
    status,
  );
}

/** Callers that shared one refresh each get an error of their own: createTask puts its idempotency key on it. */
function ownCopy(error: unknown): unknown {
  if (error instanceof SignInRequiredError) return signInRequired(error.status);
  if (error instanceof OAuthError) return new OAuthError(error.message, error.code, error.status, error.retryAfter);
  if (error instanceof APIConnectionError) return new APIConnectionError(error.message, { cause: error.cause });
  return error;
}

/** The token endpoint's answer. `refreshToken` is kept when a refresh gives no new one. */
function tokenSet(status: number, json: Record<string, unknown>, refreshToken?: string): TokenSet {
  const accessToken = json["access_token"];
  const expiresIn = json["expires_in"];
  const nextRefreshToken = json["refresh_token"] ?? refreshToken;
  if (
    typeof accessToken !== "string" ||
    accessToken === "" ||
    typeof nextRefreshToken !== "string" ||
    nextRefreshToken === "" ||
    typeof expiresIn !== "number" ||
    !(expiresIn > 0 && expiresIn < 1e9)
  ) {
    throw invalidResponse(status);
  }
  return {
    accessToken,
    refreshToken: nextRefreshToken,
    expiresAt: new Date(Date.now() + expiresIn * 1000).toISOString(),
    scope: typeof json["scope"] === "string" ? json["scope"] : SCOPE,
  };
}

/** The query of a callback given as a URL, a path with a query (`req.url`), a query string or its parameters. */
function queryOf(callback: string | URL | URLSearchParams): URLSearchParams {
  if (callback instanceof URLSearchParams) return callback;
  if (callback instanceof URL) return callback.searchParams;
  if (typeof callback !== "string") throw new TypeError("parseCallback: give the callback's URL or query.");
  const text = callback.replace(/#.*$/s, "");
  if (!/^(?:[a-z][a-z0-9+.-]*:|[/?])/i.test(text)) return new URLSearchParams(text);
  const start = text.indexOf("?");
  return new URLSearchParams(start < 0 ? "" : text.slice(start + 1));
}

/** Refuses a missing value without showing what was given. */
function required(value: unknown, name: string): string {
  if (typeof value !== "string" || value === "") throw new TypeError(`${name} is required.`);
  return value;
}

/** 43 characters from 32 random bytes: a PKCE verifier or a state. */
function randomText(): string {
  return base64Url(globalThis.crypto.getRandomValues(new Uint8Array(32)));
}

function base64Url(bytes: Uint8Array): string {
  return btoa(String.fromCharCode(...bytes)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}
