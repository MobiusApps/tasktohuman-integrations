# Changelog

The version of the TaskToHuman GitHub Action (`package.json`, the `User-Agent` it sends). Each version is tagged
`github-action-v<version>` on the commit released with it, and `github-action-v<major>` moves to the newest version of
that major. Within a major, changes are additive: new optional inputs and outputs, never a changed meaning.

## 1.0.0 (2026-11-30)

- Creates a task of a task type from any workflow: title, payload as JSON or as `key=value` fields (numbers and
  yes/no values typed from the task type's fields), deadline, owner, approvers, chain, urgency, callback URL,
  idempotency key; outputs the task's id, its link in the app, its state and whether an idempotency key replayed it.
- `cancel-previous`: withdraws the task type's open tasks created before the new one.
- Wait mode: reads the task until it is finished or the wait times out (up to 355 minutes), optionally withdraws it
  on a timeout, and fails the step unless a person approved, approved with changes or completed it; outputs the
  decision, who made it and when, the response fields, the edited values and the comment.
- The API key is masked first and never logged; a 429 waits for its `Retry-After`, a 5xx is retried with the same
  idempotency key; redirects are never followed; `api-url` must be https.
