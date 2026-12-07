# TaskToHuman for Zapier

The [TaskToHuman](https://tasktohuman.com) app for Zapier, built with Zapier's CLI (`zapier-platform`, TypeScript).
TaskToHuman sends a task to a person (by email, with a secure link) and gives your Zap their decision: approved,
rejected, edited, done or handed back, or what happened when nobody answered in time.

Status: 1.0.0 approved by Zapier and in its public beta since 2026-12-07; 1.1.0 (task files) is the next version. Not published to npm (`"private": true`).

| Operation | Key | What it does |
| --- | --- | --- |
| Trigger **Task Finished** | `task_finished` | Polls `GET /v1/tasks?finished_after=…&expand=details` (the last 30 minutes, newest first). Filters: Task Type, Outcomes, Include Automatic Outcomes. |
| Action **Create Task** | `create_task` | `POST /v1/tasks` with the chosen task type's fields, the people of its open steps, Deadline, Urgent, Files, Callback URL and Idempotency Key. Returns at once. |
| Action **Create Task and Wait for Decision** | `create_task_wait` | Creates the task with a Zapier callback URL as its `callback_url` and pauses the Zap until the person decides (at most 30 days). When the callback arrives, the app reads the task again with `GET /v1/tasks/{id}` and never trusts the posted body. |
| Action **Cancel Task** | `cancel_task` | `POST /v1/tasks/{id}/cancel`. A task that already finished is returned as it is with `cancelled: false`. |
| Search **Find Task** | `find_task` | `GET /v1/tasks/{id}`; "nothing found" for a task of another workspace or of the other mode. |

Task Finished, Create Task and Wait for Decision and Find Task also return the files the person sent with the
decision and the files the task was created with, ready for the next step; both creates take files for the people
answering: see [Files](#files).

## Connecting

The connection signs in to TaskToHuman (OAuth 2 with PKCE): Zapier opens TaskToHuman's consent page, where you choose
the workspace and **Test** or **Live** and allow Zapier. Start with Test: its tasks notify only you and end quickly.
Allowing a connection needs the right to manage API keys in that workspace. The connection's label shows the workspace
and the mode, for example `Shop · Test`; every task the app returns carries `test: true` or `false`. Each sign-in is
its own connection; revoke one in TaskToHuman → Developers → Connected apps.

Zapier keeps the access token (15 minutes) and the refresh token. This app sends the access token only as the
`Authorization` header to `https://api.tasktohuman.com/v1`, never in a URL, a log line or an error message; when an
answer is 401, Zapier refreshes the token and retries the call (`autoRefresh`). Token requests go form-encoded to
`/api/auth/oauth/token` with the app's client id and secret in the body.

### Owner setup (once per Zapier app version)

The client secret is TaskToHuman's `oauth_zapier` secret (admin → Secrets). Set it in Zapier's environment with a
hidden paste, so it never lands on disk or in the shell history:

```sh
cd zapier
npx zapier-platform push
read -rs S && [ -n "$S" ] && npx zapier-platform env:set 1.1.0 CLIENT_ID=zapier "CLIENT_SECRET=$S"; unset S
npx zapier-platform env:get 1.1.0   # two rows; it prints the secret, mind the screen
npx zapier-platform describe   # shows the OAuth redirect URI
```

Without `CLIENT_SECRET` (an empty paste sets nothing) every sign-in ends in Zapier with "TaskToHuman refused the
sign-in (invalid_client)".

After the first push, CI pushes the app (`sdk-ci`, job `publish-zapier`, on the self-hosted runner): on a push to
`main` that changes `src/`, `package.json` or `package-lock.json` here, and on a run by hand with `publish` =
`zapier`. It needs one secret, a Zapier deploy key of its own (Zapier developer platform → Settings → Deploy keys),
pasted hidden:

```sh
gh secret set ZAPIER_DEPLOY_KEY --env zapier --repo MobiusApps/tasktohuman-integrations
```

With a required reviewer on the `zapier` environment, each push to Zapier waits for approval in GitHub. CI uploads
only: the environment above (`env:set`), `promote` and `migrate` stay by hand. Zapier refuses an upload over a
promoted version: raise `version` in `package.json` first.

A new version of the live app (for example 1.1.0 after 1.0.0 was promoted): raise `version` in `package.json` and
give `CHANGELOG.md` a dated entry; CI pushes it on the push to `main` (or `npx zapier-platform push` by hand). Then, by
hand: `env:set` and `env:get` for the new version (above: the environment belongs to one version), test it in a Zap,
`npx zapier-platform promote 1.1.0` (Zapier may ask for review of a public app's changes first) and
`npx zapier-platform migrate 1.0.0 1.1.0` to move existing Zaps (same major only).

Before submitting the app for publishing, make the last test run of Task Finished (and of Find Task) in Zap History a
task with a file attached: Zapier's check T004 compares the static sample's keys, which include a file, with that run.

Copy the redirect URI that `describe` shows into TaskToHuman admin → Settings → "Zapier redirect addresses"
(`connectors.zapier_redirect_uris`). The URI changes when Zapier publishes the app: add the new line and keep the old
one until the published version is live.

## Acting on a decision

- **One Zap:** **Create Task and Wait for Decision**. Zapier resumes a waiting step for at most 30 days, so the step
  refuses (before creating anything) a Deadline above 43200 minutes, or an empty Deadline when the task type's own
  deadline is missing or longer than 30 days. Its Idempotency Key only stops a second task being created: a repeat
  run with the same key stops with an error instead of waiting (each run has its own callback URL); use **Find Task**
  or the two-Zap pattern for that task.
- **Two Zaps** (decisions that may take longer, or several Zaps reacting to one task type): Zap A creates the task with
  **Create Task**, with the business id in one of the task type's fields (for example `order_id`) and the same id as
  Idempotency Key. Zap B starts with **Task Finished** (same task type; Outcomes = Approved, Edited), then a Filter
  "decision automatic is false", then the action.

Act only when `decision automatic` is false: when it is true, nobody decided (the deadline passed or the task type's
default action applied).

**Limits of Task Finished:** Zapier polls every 1 to 15 minutes depending on the Zapier plan. Each poll reads at most 8
pages of 25 finished tasks (about 200 per 30 minutes per Zap); above that, point a task type's callback URL at
**Webhooks by Zapier → Catch Hook** and confirm each task with **Find Task** before anything that matters. Tasks that
finished before the Zap was turned on are not replayed.

## Files

When a task type asks for files, the person's files come with the decision as line items
(`decision__attachments[]file`, `decision__attachments[]name`, …): File, File Name, File Type, File Size (Bytes), File
Field, File ID, File SHA-256 and File Removed. Map **File** into any later step that takes a file (an email attachment, Google Drive, Dropbox…).

**File** is a Zapier dehydrated file: nothing is downloaded until a later step uses it. Zapier then runs the app's
`attachmentFile` hydrator, which downloads it from `GET /v1/tasks/{id}/attachments/{attachmentId}` with the
connection's access token and streams the response to Zapier (`z.stashFile`) with its name (a very long one is
shortened under Zapier's limit, keeping the extension) and type. The request is built from the
task ID and the file ID only (both must be UUIDs), never from the `url` in the data. Files are up to about 25 MB and are
not virus-scanned. A file removed to fit the organization's storage allowance stays listed with File Removed true and
has no File; a step that still asks for it stops with a message that says so.

### Files for the people answering (task files)

**Files** on Create Task and Create Task and Wait for Decision (a list of Zapier files, up to 10) attaches files the
people answering see and download on the task page. Zapier hands the app each file as a link; the app downloads the
bytes (TaskToHuman never fetches a link) and uploads them with `POST /v1/attachments`, then names them in the task's
`files`. The connection's token goes only to TaskToHuman, never to the file's host. The file's name comes from the
download's `Content-Disposition`, or else the link's last path segment; TaskToHuman checks the type by name and
content. Needs the plan feature `page.task_files` (Team and Agency); the same types and size as the files people send
with an answer (PDF, PNG, JPEG, GIF, WebP, HEIC, text, CSV, DOCX, XLSX, PPTX, ODT, ODS; 10 MB unless the organization
changed it); at most 60 uploads per hour. A refusal (plan, storage full, type, size) stops the run before the task is
created. A replayed run with the same Idempotency Key uploads again and still gets the one task (TaskToHuman matches
the files by content and name).

The task's own files come as line items under `files[]` (Task File, Task File Name, Task File Type, Task File Size
(Bytes), Task File ID, Task File SHA-256, Task File Removed): on Create Task (the create answer's own, or the uploads'
answers if it has none), and on Create Task and Wait for Decision, Find Task and Task Finished. **Task File** is a dehydrated file
like a decision's **File**, downloaded by the same hydrator.

## Out of credits

When credits are enforced for your organization, every task holds, at creation, the most its messages could cost in
credits (texts and emails sent for it); what it does not use comes back when it ends. If the free credits cannot
cover that, TaskToHuman answers `402 not_enough_credits` and the task is **refused at creation** (nothing is created).
The step stops the Zap run with a message instead of retrying, since a retry cannot succeed: it says how many credits
the task needs, how many are free and how many open tasks hold, and why none were bought (automatic buying off, the
monthly spending cap, a failed card payment, or purchases turned off for now).

An owner or billing member buys a credit pack or turns on automatic buying in TaskToHuman (Plan > Credits); credits
held by open tasks also come back as those tasks end. Then replay the run: the same Idempotency Key still creates the
task only once. The other 402 refusals (a monthly task limit, a cap, the test task allowance) also stop the run, as
before.

## Developing

Node.js 22 (Zapier runs apps on Node.js 22). The tests run against a local fake API only, never a real TaskToHuman
host or Zapier.

```sh
cd zapier
npm ci --ignore-scripts
npm run lint         # ESLint with typescript-eslint
npm run typecheck
npm test             # builds dist/, then node:test with Zapier's createAppTester against a fake API on 127.0.0.1
npm run validate     # zapier-platform validate --without-style: Zapier's schema check, local, no login, no network
```

`TTH_BASE_URL` (for example `http://127.0.0.1:5080`) points the app at another API for tests and local
`zapier-platform invoke` runs; http is accepted only for `127.0.0.1`, `localhost` and `*.localhost`. `TTH_APP_URL` does
the same for the web app with the consent page (default: the base URL with `api.` replaced by `app.`). Never set
either on the published app with `env:set`.

`zapier-platform-core` 19.3.0 is the only runtime dependency (Zapier bundles `node_modules`); the CLI is a dev
dependency, pinned exactly. Never install versions 18.0.2, 18.0.3 or 18.0.4 of any `zapier-platform-*` package (a
2025 supply-chain incident); a test checks the lockfile.

Versioning: `version` in `package.json` is the version pushed to Zapier. A breaking change (a removed field or a
changed key) needs a new major version; existing Zaps then move with `npx zapier-platform migrate` (same major only).

### What the tests cannot prove

These are checked only by an acceptance run in Zapier itself, not by the tests:

- that Zapier fills the dynamic dropdowns from the `{results, paging_token}` answer of `choices.perform`;
- that field `meta` reaches `bundle.meta.inputFields` at run time (the app uses it to send mapped numbers and booleans
  with the right type; without it, values are sent as Zapier passes them and the API names a field it refuses);
- what Zapier does with an error thrown in `performResume` (the app throws when the task is not finished yet), and
  what it answers to a second callback on a step that already resumed;
- whether Zapier's check T001 needs a live run of Create Task and Wait for Decision;
- files: that Zapier runs the `attachmentFile` hydrator when a later step uses **File**, with the connection's
  refreshed token, and shows a removed file's message on that step; and how a Zap maps several files (line items);
- task files: what Zapier hands over for a **Files** value (a link to the file, with or without `Content-Disposition`)
  from common apps and from typed text, and that a mapped list reaches the app as an array;
- the sign-in itself: that Zapier's PKCE uses S256 (TaskToHuman accepts only S256), and that a refresh refused with
  `invalid_grant` makes Zapier ask the user to reconnect.

## Licence

MIT ([LICENSE](LICENSE)). The TaskToHuman name and logo are not licensed.
