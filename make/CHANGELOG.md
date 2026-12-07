# Changelog

The version of the Make app (`app/metadata.json` `versionFull`, `package.json`, the `User-Agent` it sends). Make keeps
one live definition per app, so changes are additive: new optional inputs, new modules. A breaking change becomes a
new module and the old one is hidden.

## 1.0.0 (unreleased)

- Connection by signing in to TaskToHuman (OAuth 2 with PKCE) and choosing the workspace and Test or Live; Make renews
  the access token two minutes before it expires. Its label shows the workspace and Test or Live. The upload script's
  `--set-common` sets the connection's client id and secret (the secret pasted hidden).
- Modules: Create a Task (the task type's fields, approvers for open steps, deadline, urgency, callback URL,
  Idempotency Key), Get a Task, Cancel a Task, Search Tasks, Watch Finished Tasks (polling),
  Watch Finished Tasks (Instant), Make an API Call.
- Module Download an Attachment: one file a person sent with a decision, by task ID and attachment ID (both UUIDs), as
  File Name and Data for the next modules, with its field, size, type and SHA-256. A removed file stops with a
  DataError that says so.
- Task files: Create a Task takes **Files** (up to 10, each File Name and Data, Make's file shape), uploaded first with
  `POST /v1/attachments` (one request per file), then sent as the task's `files`. Every task module outputs the
  task's own `files`; Download an Attachment also downloads them. A 413 (`attachment_too_large`) is a DataError.
- A refusal for credits (402 `not_enough_credits`) says what the task needs, what is free and held, the reason and
  how the organization gets credits; other 402 codes keep the API's message.
