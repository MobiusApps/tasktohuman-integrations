# Changelog

## 0.3.0 (2026-12-22)

- OAuth sign-in for products that connect to other people's workspaces: `OAuthClient` (`registerClient`,
  `createAuthorization`, `parseCallback`, `exchangeCode`, `refresh`, `revoke`), with PKCE and no client secret.
- `OAuthSession` renews a connection's tokens by itself, one refresh at a time, and gives them to `onTokens` to store
  before they are used.
- `TaskToHuman` takes `accessToken` or `tokenSource` instead of `apiKey` (exactly one). With a `tokenSource`, a 401
  `invalid_token` passes the refused token to the source (`refusedToken`) and sends the request once more. In TypeScript, `TaskToHumanOptions.apiKey` is now
  optional.
- `OAuthError` and `SignInRequiredError`.

## 0.2.0 (2026-12-07)

- Task files: `uploadAttachment({ name, content })` (POST /v1/attachments) returns a `StagedFile`; `createTask` takes
  `files`, ids or `{ name, content }` files that it uploads first, under one idempotency key that stays safe on retry.
- `files` (`TaskFile[]`) on `Task` and `CallbackTask`; `downloadTaskAttachment` downloads them too.
- A 413 (`attachment_too_large`) is a `ValidationError`.

## 0.1.0 (2026-11-27)

- `TaskToHuman` client: `createTask`, `getTask`, `listTasks`, `cancelTask`, `getMe`, `getEntitlements`,
  `waitForDecision`.
- `verifyCallback` for signed callbacks, with secret rotation.
- Typed errors by API `code`; retries with backoff and `Retry-After`; idempotency keys on every create.
- Consensus `quorum` and `payload_sha256` on task views.
- `finished_at` on every task; `listTasks({ finished_after, cursor })` for tasks finished since a time, with
  `next_cursor` on the list.
- `listTasks` pages its default order with `cursor` / `next_cursor` too; `listAllTasks` iterates over every page.
- `urgency` on `createTask` and on every task, with the `tags` a routing rule added.
- The decision's response `fields` and `attachments`; `downloadTaskAttachment` returns a file's bytes and name.
- `urgency`, `tags` and the matched routing rule (`routing`) on `CallbackTask`.
- `fields` and `default_deadline_minutes` on every `TaskType`; `getTaskType(key)` reads one task type.
- `listTasks({ finished_after, expand: "details" })` returns each task as `getTask` does (at most 25 per page).
- `NotEnoughCreditsError` (a `LimitReachedError`) for 402 `not_enough_credits`, with `needed`, `available`,
  `held`, `reason` and `autoBuy`; never retried. `Problem` gains the same fields.
