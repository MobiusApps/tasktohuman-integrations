# Changelog

## 0.1.0 (2026-12-22)

- `TaskToHuman` client for every `/v1` operation that takes credentials: create, get, list and cancel tasks, wait for a
  decision, upload and download files, task types, humans, `getMe` and `getEntitlements`.
- `CallbackVerifier` for signed callbacks, with secret rotation.
- OAuth sign-in: `OAuthClient` (PKCE, registration, exchange, refresh, revoke) and `OAuthSession`, which renews tokens by
  itself.
- Your own HTTP: `HttpTransport`, or your own `java.net.http.HttpClient`; the SDK's retries can be turned off.
- Typed exceptions by API status and code; idempotency keys on every create.
