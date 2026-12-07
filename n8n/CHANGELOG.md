# Changelog

## 0.3.0 (2026-12-07)

- Create and Create and Wait for Decision: option **Files (Input Binary Fields)**, the item's binary fields
  (comma-separated, up to 10) uploaded as task files (`POST /v1/attachments`) and named in the task's `files`; the
  output lists them in `files`. Plan feature `page.task_files`. Hints for a full storage, a refused type and a file
  that is too large.
- **Download Attachment** also downloads a task's own files (`files[].id`).

## 0.2.0 (2026-12-02)

- Operation **Download Attachment** (resource Task): a file a person sent with their decision, by Task ID and
  Attachment ID (both UUIDs, checked before any request), as binary data in **Put Output File in Field** (default
  `data`), named and typed from the file's details, which come in the item's JSON. A removed file (410
  `attachment_removed`) says so.

## 0.1.0 (2026-11-27)

- Credential "TaskToHuman API": API key, base URL, signing secret; tested with `GET /v1/me`.
- TaskToHuman node, resource Task: Create, Create and Wait for Decision, Get, Get Many (with paging), Cancel.
- TaskToHuman Trigger: polls for finished tasks, with task type, outcome and automatic-outcome filters.
- A refusal for credits (402 `not_enough_credits`) explains what the task needs, what is free and held, and how the
  organization gets credits; other 402 codes keep the allowance hint.
