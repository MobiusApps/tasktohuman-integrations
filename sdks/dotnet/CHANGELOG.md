# Changelog

## 0.1.0 (2026-12-22)

- `TaskToHumanClient` (`ITaskToHumanClient`): create, get, list and cancel tasks, `ListAllTasksAsync`, upload and
  download files, task types, humans, `GetMeAsync`, `GetEntitlementsAsync` and `WaitForDecisionAsync`.
- Bring your own `HttpClient`: the SDK never changes or disposes it, and its own retries and timeout can be turned off.
- Sign-in with OAuth: `OAuthClient` (authorization code with PKCE, refresh, revoke, client registration) and
  `OAuthSession`, which renews the tokens by itself.
- `CallbackVerifier` for signed callbacks, with secret rotation.
- An exception class for each kind of failure; idempotency keys on every create.
- No package dependencies. Targets .NET 8; trimming and AOT compatible.
