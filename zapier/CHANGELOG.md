# Changelog

## 1.1.0 (2026-12-07)

- Task files: **Files** on Create Task and Create Task and Wait for Decision (up to 10 Zapier files): each is
  downloaded by the app and uploaded with `POST /v1/attachments`, then named in the task's `files`. The task's own
  files come as line items (`files[]…`) with a dehydrated **Task File**, on both creates, Find Task and Task Finished.
  A 413 (`attachment_too_large`) stops the run with its message.

## 1.0.0 (2026-12-07)

- Authentication: sign in to TaskToHuman (OAuth 2 with PKCE) and choose the workspace and Test or Live; Zapier
  refreshes the access token after a 401 and retries. Tested with `GET /v1/me`; the connection label names the
  workspace and Test or Live.
- Trigger **Task Finished** (polling): task type, outcome and automatic-outcome filters; de-duplicated on task ID and
  finish time.
- Actions **Create Task**, **Create Task and Wait for Decision** (pauses the Zap up to 30 days) and **Cancel Task**.
- Search **Find Task** by ID.
- Files sent with a decision: Task Finished, Create Task and Wait for Decision and Find Task return them as line
  items (`decision__attachments[]…`), each with a **File** that later steps can use (a dehydrated file, downloaded with the connection's
  token only when a step uses it, from the task ID and file ID). A removed file stays listed without a File.
- A refusal for credits (402 `not_enough_credits`) stops the run with what the task needs, what is free and held,
  why no credits were bought and how the organization gets credits; other 402 codes keep their messages.
