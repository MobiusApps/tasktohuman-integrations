import { APIConnectionError, TaskToHumanError, errorFromResponse } from "./errors.js";
import type { TokenSource } from "./oauth.js";
import { VERSION } from "./version.js";

/** How requests are sent: the same options on `TaskToHuman`, `OAuthClient` and `OAuthClient.registerClient`. */
export interface HttpOptions {
  /** Per attempt, not in total: a retried call can take longer (see the README). Default 30 000. */
  timeoutMs?: number;
  /** Retries after the first attempt. Default 2. */
  maxRetries?: number;
  /** A fetch implementation, for tests, proxies or special runtimes. Default: the global fetch. */
  fetch?: typeof fetch;
}

/**
 * Which failures a call may retry.
 * - "safe": reads, and createTask (always sent with an Idempotency-Key, so a retry returns the same task):
 *   429, 500, 502, 503, 504 and network errors or timeouts. Also uploadAttachment: a retry after a lost answer can
 *   leave one more unused copy, which the API deletes after 24 hours.
 * - "rate-limit-only": cancelTask. A lost success followed by a retry would come back as a misleading 409, so only
 *   a 429 (which the API refused before doing anything) is retried. Also the exchange of a sign-in code, which works
 *   once, and a client registration.
 */
export type RetryMode = "safe" | "rate-limit-only";

export type HttpSettings = Required<HttpOptions>;

export interface HttpConfig extends HttpSettings {
  baseUrl: string;
  /** An API key or a fixed access token, or the source that is asked for an access token before every request. */
  credential: string | TokenSource;
}

export interface HttpRequest {
  method: "GET" | "POST";
  path: string;
  query?: URLSearchParams;
  body?: unknown;
  /** A multipart body instead of JSON (uploads). Its parts are Blobs, so every attempt can send it again. */
  form?: FormData;
  headers?: Record<string, string>;
  retry: RetryMode;
  signal?: AbortSignal | undefined;
}

const RETRYABLE_STATUS = new Set([429, 500, 502, 503, 504]);
/** A Retry-After longer than this is not waited for: the error is thrown at once, with `retryAfter` set. */
const MAX_RETRY_AFTER_SECONDS = 60;

/** Checks the HTTP options and fills in their defaults. `owner` starts the error messages. */
export function httpSettings(options: HttpOptions, owner: string): HttpSettings {
  const timeoutMs = options.timeoutMs ?? 30_000;
  const maxRetries = options.maxRetries ?? 2;
  if (!Number.isFinite(timeoutMs) || timeoutMs <= 0) throw new TypeError(`${owner}: timeoutMs must be > 0.`);
  if (!Number.isInteger(maxRetries) || maxRetries < 0) {
    throw new TypeError(`${owner}: maxRetries must be a whole number >= 0.`);
  }
  const fetchImpl = options.fetch ?? globalThis.fetch?.bind(globalThis);
  if (typeof fetchImpl !== "function") throw new TypeError(`${owner}: no fetch available; pass options.fetch.`);
  return { timeoutMs, maxRetries, fetch: fetchImpl };
}

/** https, or plain http on this computer only. */
export function isSecure(url: URL): boolean {
  const host = url.hostname;
  const local = host === "localhost" || host.endsWith(".localhost") || host === "127.0.0.1" || host === "[::1]";
  return url.protocol === "https:" || (url.protocol === "http:" && local);
}

/** A base URL without its trailing slashes. `name` (such as `TaskToHuman: baseUrl`) starts the error messages. */
export function normalizeBaseUrl(value: string, name: string): string {
  let url: URL;
  try {
    url = new URL(value);
  } catch {
    throw new TypeError(`${name} is not a valid URL.`);
  }
  if (!isSecure(url)) throw new TypeError(`${name} must use https (plain http only for localhost).`);
  if (url.username || url.password || url.search || url.hash) {
    throw new TypeError(`${name} must not contain credentials, a query or a fragment.`);
  }
  return `${url.origin}${url.pathname.replace(/\/+$/, "")}`;
}

/** An API key or access token as it may go in a header; undefined when it may not. Never put `value` in an error. */
export function headerSafe(value: unknown): string | undefined {
  const text = typeof value === "string" ? value.trim() : "";
  return /^[\x21-\x7e]+$/.test(text) ? text : undefined;
}

/** Sends one API call with the retry rules above and returns its JSON answer. Each attempt has its own `timeoutMs`. */
export async function send<T>(config: HttpConfig, req: HttpRequest): Promise<T> {
  const { status, value: text } = await exchangeApi(config, req, (response) => response.text());
  const json = parseJson(text);
  if (json === undefined) throw new TaskToHumanError(`The API answered ${status} with a body that is not JSON.`);
  return json as T;
}

/** Sends one API call like `send` and returns its body as bytes, with the answer's headers (for downloads). */
export async function sendForBytes(
  config: HttpConfig,
  req: HttpRequest,
): Promise<{ content: Uint8Array; headers: Headers }> {
  const { value } = await exchangeApi(config, req, async (response) => ({
    content: new Uint8Array(await response.arrayBuffer()),
    headers: response.headers,
  }));
  return value;
}

/** One API call as an exchange: the URL, the headers and the body from the request, and the API's errors. */
function exchangeApi<R>(
  config: HttpConfig,
  req: HttpRequest,
  read: (response: Response) => Promise<R>,
): Promise<{ status: number; value: R }> {
  const query = req.query?.toString();
  const url = `${config.baseUrl}${req.path}${query ? `?${query}` : ""}`;
  const headers: Record<string, string> = {
    Accept: "application/json",
    ...req.headers,
  };
  let body: string | FormData | undefined;
  if (req.form !== undefined) {
    body = req.form; // fetch sets the multipart Content-Type with its boundary
  } else if (req.body !== undefined) {
    headers["Content-Type"] = "application/json";
    body = JSON.stringify(req.body);
  }
  const { method, retry, signal } = req;
  const { credential } = config;
  return exchange(config, { method, url, headers, body, retry, signal, credential, read, toError: errorFromResponse });
}

export interface Exchange<R> {
  method: "GET" | "POST";
  url: string;
  headers: Record<string, string>;
  body?: string | FormData | undefined;
  retry: RetryMode;
  signal?: AbortSignal | undefined;
  /** No attempt starts later than this after the first one did, whatever `maxRetries` and Retry-After say. */
  startWithinMs?: number;
  /** Left out: no Authorization header (the sign-in endpoints). */
  credential?: string | TokenSource;
  /** Reads a 2xx answer's body. */
  read: (response: Response) => Promise<R>;
  /** The error for any other status; `body` is the parsed JSON, or undefined when it was not JSON. */
  toError: (status: number, body: unknown, retryAfter: number | null) => Error;
}

/**
 * The retry loop. With a token source, a 401 `invalid_token` makes it tell the source once which token was refused and
 * send the request again with the one it returns; that is not one of the `maxRetries`.
 */
export async function exchange<R>(config: HttpSettings, req: Exchange<R>): Promise<{ status: number; value: R }> {
  const { url, method, body, credential } = req;
  const headers: Record<string, string> = { "User-Agent": `tasktohuman-js/${VERSION}`, ...req.headers };
  let refused: string | undefined; // the access token that the attempt just before this one was refused for
  let renewed = false;
  const started = Date.now();
  const mayStartIn = (ms: number) => req.startWithinMs === undefined || Date.now() - started + ms <= req.startWithinMs;
  /** Waits for the next attempt; throws `failure` when that one would start too late, also after an overlong wait. */
  const waitOrThrow = async (ms: number, failure: Error) => {
    if (!mayStartIn(ms)) throw failure;
    await sleep(ms, req.signal);
    if (!mayStartIn(0)) throw failure;
  };

  for (let attempt = 0; ; attempt++) {
    req.signal?.throwIfAborted();
    let token: string | undefined;
    if (credential !== undefined) {
      token = typeof credential === "string" ? credential : await askToken(credential, refused, req.signal);
      refused = undefined;
      headers["Authorization"] = `Bearer ${token}`;
    }
    const timeout = AbortSignal.timeout(config.timeoutMs);
    const signal = req.signal ? AbortSignal.any([req.signal, timeout]) : timeout;
    const canRetry = attempt < config.maxRetries;

    let status: number;
    let retryAfterHeader: string | null;
    let challenge: string | null;
    let text: string;
    try {
      // "manual", not "error": Cloudflare Workers refuses "error". Any redirect is refused below, so the key is
      // never sent to another host.
      const response = await config.fetch(url, { method, headers, body, redirect: "manual", signal });
      if (response.type === "opaqueredirect" || (response.status >= 300 && response.status < 400)) {
        await response.body?.cancel().catch(() => undefined);
        throw new APIConnectionError(
          `The API answered with a redirect (${response.status}); the SDK does not follow redirects. Check baseUrl or issuer.`,
        );
      }
      status = response.status;
      if (status >= 200 && status < 300) return { status, value: await req.read(response) };
      retryAfterHeader = response.headers.get("retry-after");
      challenge = response.headers.get("www-authenticate");
      text = await response.text();
    } catch (error) {
      if (req.signal?.aborted) throw req.signal.reason;
      if (error instanceof APIConnectionError) throw error;
      const failure = timeout.aborted
        ? new APIConnectionError(`The API did not answer within ${config.timeoutMs} ms.`)
        : new APIConnectionError("The request to the API failed before an answer arrived.", { cause: error });
      if (canRetry && req.retry === "safe") {
        await waitOrThrow(backoffMs(attempt), failure);
        continue;
      }
      throw failure;
    }

    // The API refused the token before doing anything, so any request may be sent again, whatever its retry mode.
    if (status === 401 && typeof credential === "object" && !renewed && INVALID_TOKEN.test(challenge ?? "")) {
      renewed = true;
      refused = token;
      attempt--;
      continue;
    }

    const retryAfter = parseRetryAfter(retryAfterHeader);
    const error = req.toError(status, parseJson(text), retryAfter);
    const retryable = req.retry === "safe" ? RETRYABLE_STATUS.has(status) : status === 429;
    if (canRetry && retryable && (retryAfter === null || retryAfter <= MAX_RETRY_AFTER_SECONDS)) {
      await waitOrThrow(retryAfter === null ? backoffMs(attempt) : retryAfter * 1000, error);
      continue;
    }
    throw error;
  }
}

/** `WWW-Authenticate: Bearer error="invalid_token"`: the access token expired, was replaced or was revoked. */
const INVALID_TOKEN = /^\s*Bearer\b.*\berror\s*=\s*"?invalid_token\b/i;

/** The access token for the next attempt; `refused` is the one the API just refused, if it did. */
async function askToken(source: TokenSource, refused: string | undefined, signal?: AbortSignal): Promise<string> {
  const answer = source.accessToken(refused === undefined ? {} : { refusedToken: refused });
  const token = headerSafe(await abortable(Promise.resolve(answer), signal));
  if (token === undefined) throw new TypeError("TaskToHuman: tokenSource.accessToken() did not return an access token.");
  return token;
}

/** `promise`, or a rejection with the signal's reason as soon as it aborts; the promise itself goes on. */
export function abortable<T>(promise: Promise<T>, signal: AbortSignal | undefined): Promise<T> {
  if (!signal) return promise;
  return new Promise((resolve, reject) => {
    const onAbort = () => reject(signal.reason);
    if (signal.aborted) onAbort();
    signal.addEventListener("abort", onAbort, { once: true });
    promise.then(resolve, reject).finally(() => signal.removeEventListener("abort", onAbort));
  });
}

/** 0.5 s, then 1 s, then 2 s, … */
function backoffMs(attempt: number): number {
  return 500 * 2 ** attempt;
}

/** Retry-After in whole seconds; anything else (absent, an HTTP date, garbage) gives null and the normal backoff. */
function parseRetryAfter(value: string | null): number | null {
  if (value === null) return null;
  const trimmed = value.trim();
  return /^\d{1,6}$/.test(trimmed) ? Number(trimmed) : null;
}

export function parseJson(text: string): unknown {
  if (text === "") return undefined;
  try {
    return JSON.parse(text);
  } catch {
    return undefined;
  }
}

/** Waits `ms`, or rejects with the signal's reason as soon as it aborts. */
export function sleep(ms: number, signal?: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    if (signal?.aborted) {
      reject(signal.reason);
      return;
    }
    const onAbort = () => {
      clearTimeout(timer);
      reject(signal?.reason);
    };
    const timer = setTimeout(() => {
      signal?.removeEventListener("abort", onAbort);
      resolve();
    }, ms);
    signal?.addEventListener("abort", onAbort, { once: true });
  });
}
