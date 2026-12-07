# TaskToHuman for Make

A custom app for [Make](https://www.make.com): ask a person to approve, edit or do a task from a scenario, and start
another scenario when the task is finished. Status: **1.0.0, not available in Make yet**. Licence: MIT ([LICENSE](LICENSE)).

The app is kept here as files (`app/`, layout in [app/README.md](app/README.md)); `scripts/upload.mjs` sends them to
Make. Nothing here runs on TaskToHuman's servers, and the app calls only the public API, `https://api.tasktohuman.com/v1`.

## What it offers

| Module | Type | API |
| --- | --- | --- |
| Create a Task | action | `POST /v1/attachments` for each of Files (up to 10), then `POST /v1/tasks`: task type (a list), the type's fields, title, deadline, urgent, approvers for open steps, files, callback URL, Idempotency Key |
| Get a Task | action | `GET /v1/tasks/{id}` |
| Cancel a Task | action | `POST /v1/tasks/{id}/cancel`; a task that is already finished stops the run with a DataError (add an Ignore or Resume error handler if that is expected) |
| Download an Attachment | action | `GET /v1/tasks/{id}` (the file's name, type, size and SHA-256), then `GET /v1/tasks/{id}/attachments/{attachmentId}`: one file a person sent with the decision, or one the task was created with, as File Name and Data for the next modules |
| Search Tasks | search | `GET /v1/tasks`: state, task type, created after/before, Limit; follows `next_cursor` |
| Watch Finished Tasks | polling trigger | `GET /v1/tasks?finished_after=…&expand=details`: task type, Limit, "Choose where to start" (filter outcomes with a Make filter after it) |
| Watch Finished Tasks (Instant) | instant trigger | a dedicated webhook you paste as the task's callback URL; each task is read again with `GET /v1/tasks/{id}` |
| Make an API Call | universal | any path under `/v1/`, with the connection's access token |

The connection signs in to TaskToHuman (OAuth 2 with PKCE): Make opens TaskToHuman's consent page, where you choose
the workspace and **Test** or **Live** and allow Make (this needs the right to manage API keys in that workspace).
It is checked with `GET /v1/me`; its label shows the workspace and the mode, for example `Shop · Test`. Start with
Test: its tasks notify only you and end quickly. Make renews the access token (15 minutes) on its own two minutes
before it expires; each sign-in is its own connection, revoked in TaskToHuman → Developers → Connected apps (deleting
the connection in Make revokes it too).

### Out of credits

When credits are enforced for your organization, every task holds, at creation, the most its messages could cost in
credits (texts and emails sent for it); what it does not use comes back when it ends. If the free credits cannot
cover that, TaskToHuman answers `402 not_enough_credits` and the task is **refused at creation** (nothing is created).
**Create a Task** then stops with an InvalidConfigurationError (as for every 402: Make turns the scenario off, since
running it again cannot succeed) whose message says how many credits the task needs, how many are free and how many
open tasks hold, with the reason (`no_credits`, `auto_buy_off`, `spending_cap`, `top_up_failed` or
`purchases_disabled`).

An owner or billing member buys a credit pack or turns on automatic buying in TaskToHuman (Plan > Credits); credits
held by open tasks also come back as those tasks end. Then turn the scenario on again. The other 402 refusals (a
monthly task limit, a cap, the test task allowance) keep the API's own message.

### Files sent with a decision

When a task type asks for files, a finished task lists them in `decision.attachments` (in Get a Task and both Watch
Finished Tasks triggers; Search Tasks leaves them out). To use a file in the scenario, add **Download an Attachment** with
the task's **Task ID** and the file's **Attachment ID** (`decision.attachments[].id`); for every file of a task, put an
Iterator on `decision.attachments` before it. It outputs **File Name** and **Data** (Make's file shape: map them into
any module that takes a file, such as an email attachment or a cloud-storage upload), plus the file's field, size,
type and SHA-256.

The module builds both requests from the two IDs only (each must be a UUID), never from the `url` in the data, and
uses the connection's access token. Files are up to about 25 MB and are not virus-scanned. Make's own limit on the
size of a file in a scenario depends on the scenario owner's Make plan (Free 5 MB, Core 100 MB, Pro 250 MB, Teams 500
MB, Enterprise 1,000 MB; source: Make's help, "Working with files", help.make.com): a file above it fails on Make's
side, not in TaskToHuman. A file removed to fit the organization's storage allowance (`removed: true`) stops with a
DataError that says so; an ID of another workspace or mode is a 404.

### Files for the people answering (task files)

**Files** on Create a Task attaches up to 10 files that the people answering see and download on the task page: add
one entry per file and map **File Name** and **Data** from any module that outputs a file (an HTTP "Get a file", a
cloud-storage download, an email attachment). The module uploads each with `POST /v1/attachments` (one request per
file, in order), then creates the task with their ids in `files`. TaskToHuman never fetches a link: to attach a file
from a URL, download it with Make's HTTP module first. Needs the plan feature `page.task_files` (Team and Agency); the
same types and size as the files people send with an answer (PDF, PNG, JPEG, GIF, WebP, HEIC, text, CSV, DOCX, XLSX,
PPTX, ODT, ODS; 10 MB unless the organization changed it), checked by name and content; at most 60 uploads per hour.
A refused upload (plan or full storage: InvalidConfigurationError; type or size: DataError) stops the module before
the task is created. With an Idempotency Key, running the scenario again uploads the files again and still returns
the one task (TaskToHuman matches the files by content and name).

The task's own files are listed in `files` (ID, file name, size, type, SHA-256, removed) by Create a Task, Get a Task,
Cancel a Task and both Watch Finished Tasks triggers (Search Tasks leaves them out, like the decision's files). To
use a task file in the scenario, give **Download an Attachment** the Task ID and the file's ID (`files[].id`).

### Waiting for a decision: two scenarios

A Make run cannot wait for a person (Sleep stops at 300 seconds), and a module cannot read a webhook address. So:

1. **Scenario B** starts with **Watch Finished Tasks (Instant)**. Make shows its address; turn scenario B on.
2. **Scenario A** ends with **Create a Task**, with **Callback URL** = scenario B's address (pasted once; it stays the
   same). Or paste the address into the task type's callback URL in TaskToHuman: every task of the type then reports
   there.

Put the id you need later (an order number) in one of the task type's fields: scenario B gets it back in `payload`.
Act only when `decision.automatic` is false: when it is true, nobody decided (the deadline passed or the task type's
default action applied).

**Why the instant trigger reads the task again.** Make cannot check TaskToHuman's callback signature: the webhook
body arrives already parsed, without the raw bytes the signature covers. So the webhook keeps only the task id from
the posted body, and the module fetches that task through the API with your connection and outputs the API's answer.
The module outputs only a finished task whose id is the posted one. A made-up id or another workspace's id gets a 404
and nothing enters the scenario; the id of a task that is not finished yet stops with a DataError and nothing enters
the scenario. So a forged post cannot invent a task or change its data: it can only make an already finished task of
your workspace arrive again.

Duplicates are therefore possible, from such a post or from TaskToHuman's retries (it retries a callback for 24 hours
until it gets a 2xx). For a scenario that must run once per task, check the task id in a Make Data store first.

Make turns off a webhook that no scenario has used for 5 days and then answers 410: TaskToHuman keeps retrying and
the task shows a failing callback. Keep scenario B on while tasks may still report to it.

### Polling instead

**Watch Finished Tasks** checks on scenario A's or B's schedule, oldest finished first. It starts each check 2 minutes
before the last finished time it has seen and skips the tasks it already returned. A run returns at most Limit tasks
(default 10, at most 100); the rest come in the next runs. Make stops a trigger at 3,200 records per run, so a backlog
larger than that (for example "All" on a busy workspace) never reaches the newest tasks: choose "From now on" or a
date. The trigger returns every finished task (of the chosen task type): to keep only some outcomes, add a Make filter
right after it on `decision.action`, and on `decision.automatic` = false to skip tasks nobody decided. Filtering inside
the trigger would hold back its last finished time and make every run re-read the tasks it skipped.

## Developing

```sh
cd make
npm ci --ignore-scripts
npm test               # node:test, files only: no Make account, no network
node scripts/upload.mjs --dry-run   # what an upload would send, without any request to Make
```

To try the app in your own Make account:

1. Create a Make API token in the zone you use (your profile → **API** → **Add token**), with the scopes
   `sdk-apps:read` and `sdk-apps:write`. A token works in one zone only.
2. `MAKE_ZONE` is the host in your browser's address bar when you are signed in to Make, for example `eu2.make.com`
   or `us2.make.com`.
3. See what an upload would do (reads only): `MAKE_API_KEY=<token> MAKE_ZONE=<zone> node scripts/upload.mjs --check`
4. Upload: `MAKE_API_KEY=<token> MAKE_ZONE=<zone> node scripts/upload.mjs`
5. Give the connection its OAuth client: `MAKE_API_KEY=<token> MAKE_ZONE=<zone> node scripts/upload.mjs --set-common`,
   then paste TaskToHuman's Make client secret (admin → Secrets → `oauth_make`) when asked. Nothing is shown while you
   paste; the script sends `{ clientId: "make", clientSecret }` as the connection's Common data and never reads the
   secret from a file or an environment variable, prints it or writes it to disk.

If the upload stops because the connection "TaskToHuman" in Make still has the old type `basic` (the API-key
connection), delete that connection in Make (Custom apps → TaskToHuman → Connections) and run the upload again: Make
cannot change a connection's type in place.

The script lists your custom apps, updates the TaskToHuman app it finds there or creates a private one, never deletes
and never publishes anything; run it again after a change. Make may give a new app another name than `tasktohuman`
(for example with a suffix): the script uses the name Make returns and remembers it, per zone, in `make/.makeapp`
(not tracked by git). If you have several candidate apps, it lists them and stops: choose one with
`MAKE_APP_NAME=<name>`. If Make refuses a call, the script prints Make's own message and code and the usual causes.

### Owner setup (CI uploads)

CI uploads the app (`sdk-ci`, job `publish-make`, on the self-hosted runner, after every package job passed): on a
push to `main` that changes `app/` or `scripts/upload.mjs` here, and on a run by hand on `main` (Actions → sdk-ci →
Run workflow) with `publish` = `make`, which is also how to retry an upload that failed or was rejected. It runs
`node scripts/upload.mjs --check --update-only` (the log shows what will change), then
`node scripts/upload.mjs --update-only`. Make has no staging: an upload changes the live app at once. CI never creates
the app: the first upload, which creates it, is done by hand (above). Once:

1. In Make (the zone of the app), your profile → **API** → **Add token**, with the scopes `sdk-apps:read` and
   `sdk-apps:write`. Use the account that owns the TaskToHuman app.
2. In GitHub, the repository → Settings → Environments → **New environment** `make`. Add a required reviewer there,
   so each upload waits for approval in GitHub. Environment secrets (pasted hidden):

   ```sh
   gh secret set MAKE_API_KEY --env make --repo MobiusApps/tasktohuman-integrations   # the token from step 1
   gh secret set MAKE_ZONE --env make --repo MobiusApps/tasktohuman-integrations      # for example eu2.make.com
   ```

3. Optional: the environment variable `MAKE_APP_NAME` (Settings → Environments → make → Environment variables; a
   secret of that name works too) with the app's name in Make, as **Custom apps** shows it. CI has no `make/.makeapp`,
   so without it the script picks the one app of the token's account labelled TaskToHuman or named `tasktohuman` /
   `tasktohuman-…`. If several match, or none does, or `MAKE_APP_NAME` names an app the token's account does not
   have, the check step fails before anything changes (`--update-only`): check that the token and `MAKE_ZONE` belong
   to the account and zone that own the app, or set `MAKE_APP_NAME`.

Without `MAKE_API_KEY` or `MAKE_ZONE` the job ends green with the notice "the make environment has no secret …" and
uploads nothing. Make gives API tokens only to organizations on a paid plan (the **Add token** dialog lists no
organization otherwise), so on a free plan neither this job nor `scripts/upload.mjs` can upload. CI never runs `--set-common`: give the connection its client secret by hand (step 5 above, once per app),
and run the acceptance scenarios in Make after an upload ("What only Make can prove"). Uploading by hand as above
stays possible.

The tests check, without Make:

- every file parses and passes Make's own editor schemas (`test/editor-schemas/`, vendored, MIT);
- every request maps to an operation of `../openapi/public-v1.json`, with query parameters, headers and body
  properties that exist there (a renamed API field fails CI); `GET /v1/task-types/{key}` and `expand=details` are
  accepted ahead of the OpenAPI document (`PENDING` in `test/contract.test.mjs`);
- Make's review rules: limits and pagination on searches, triggers and listing RPCs, a universal module, samples and
  interfaces everywhere, error handling in the base and the connection;
- the connection's OAuth 2 flow (`api-oauth.json` schema): consent page with PKCE S256, form-encoded token, refresh
  and revoke requests with the client secret in the body, the refresh 2 minutes before expiry;
- the access token, refresh token, code, verifier and client secret are sanitized in Make's logs wherever they are
  sent and appear nowhere else; no absolute URL outside the base and the connection; no key-like string in the files;
- every sample equals a fixture body (`../fixtures/api/`), every interface names only task properties;
- the upload script against a fake of Make's API, including `--set-common` (with a fake prompt) and the refusal of an
  old `basic` connection.

### What only Make can prove

IML (the `{{…}}` expressions) runs only inside Make, so the tests cannot run it. The expressions are kept small and
every one beyond a plain path is listed here, and acceptance scenarios run in Make exercise each of them. Things
Make's documentation does not settle, to confirm in those scenarios:

- the task type's fields: `taskTypeFields` returns one `payload` collection through `response.wrapper`, nested under
  Task Type (`options.nested`);
- empty inputs are left out of the request (Make's default since its platform version 2), including an empty
  Approvers list and an empty Idempotency Key header;
- the polling trigger's `data.lastDate` and the "Choose where to start" options;
- a dedicated, not attached webhook can carry the connection for the instant trigger's request (if Make refuses it,
  use **Get a Task** after the trigger instead);
- the error message lists the fields of a `validation_failed` answer;
- the 402 message of an out-of-credits refusal shows the counts as numbers in the text;
- Download an Attachment: that Make applies `validate.pattern` (the UUID rule) to mapped values when the module runs,
  that the first request's `response.temp` reaches the second request's output, that `response.type`
  `{"*": "json", "200-299": "binary"}` gives Data as a file buffer and the error entries a parsed problem body (Make's
  docs: the `*` entry should always be present, and the smallest matching range wins), that its own `401` entry (a copy
  of the base's, since a module's `response.error` may replace the base's rather than merge) applies, and
  that File Name and Data (`semantic` `file:name` and `file:data`) map into a file input of another app;
- the sign-in: that `{{uuid}}{{uuid}}` and `base64url(sha256(…, 'base64'))` give a verifier and an S256 challenge
  TaskToHuman accepts (Make's own PKCE example uses one uuid), that the connection type `oauth` is Make's OAuth 2
  type, and that a refused refresh asks the user to reconnect.

IML expressions to check in Make:

- `base.imljson` (the same message in each status entry and in Cancel a Task's error):
  `ifempty(body.title, 'TaskToHuman answered with an error.')`, `ifempty(body.detail, '')`, `ifempty(body.code, '')`,
  `if(body.errors, ' Fields: ' + join(keys(body.errors), ', '), '')`; the 402 entry puts the title in a branch for
  `not_enough_credits` (confirm that the numbers join the text, for example "It needs 468 credits, 120 are free"):
  `if(body.code === 'not_enough_credits', 'Your organization is out of credits, so the task was not created. It needs ' + body.needed + ' credits, ' + body.available + ' are free and ' + body.held + ' are held by open tasks (reason: ' + body.reason + '). Buy a credit pack or turn on automatic buying in TaskToHuman (Plan > Credits), then turn the scenario on again (Make turned it off).', ifempty(body.title, 'TaskToHuman answered with an error.'))`
- `connections/tasktohuman/api.json`: `base64url(sha256(temp.code_verifier, 'base64'))`,
  `addSeconds(now, body.expires_in)`, `data.expires < addMinutes(now, 2)`,
  `ifempty(body.refresh_token, data.refreshToken)`, `ifempty(body.error, 'unknown_error')`,
  `if(body.key.mode === 'test', 'Test', 'Live')`, `ifempty(body.title, 'TaskToHuman refused the connection.')`
- `rpcs/taskTypeFields/api.json`: `encodeURL(parameters.task_type)`, `if(item.sensitive, ' (sensitive)', '')`,
  `switch(item.type, 'number', 'number', 'boolean', 'boolean', 'email', 'email', 'url', 'url', 'text')`,
  `item.type === 'long_text'`,
  `if(item.sensitive, 'Shown only on the task page, masked until revealed. Make keeps what you map here in its run history.', '')`
- `modules/createTask/api.json`: `if(parameters.urgent, 'high', undefined)`; the file uploads, one request per file
  (confirm with 0, 1, 2 and 10 files that each request runs only for an existing file, that the module still outputs
  the created task when later uploads are skipped, and that `files` is left out of the body without files), each
  request's condition: `length(parameters.files) >= 1`, `length(parameters.files) >= 2`, `length(parameters.files) >= 3`, `length(parameters.files) >= 4`, `length(parameters.files) >= 5`, `length(parameters.files) >= 6`, `length(parameters.files) >= 7`, `length(parameters.files) >= 8`, `length(parameters.files) >= 9`, `length(parameters.files) >= 10`; its file (Make's arrays count from 1): `parameters.files[1].data`, `parameters.files[2].data`, `parameters.files[3].data`, `parameters.files[4].data`, `parameters.files[5].data`, `parameters.files[6].data`, `parameters.files[7].data`, `parameters.files[8].data`, `parameters.files[9].data`, `parameters.files[10].data`; its name: `parameters.files[1].name`, `parameters.files[2].name`, `parameters.files[3].name`, `parameters.files[4].name`, `parameters.files[5].name`, `parameters.files[6].name`, `parameters.files[7].name`, `parameters.files[8].name`, `parameters.files[9].name`, `parameters.files[10].name`; and the list of ids
  that the first upload's request-level `temp` starts as `[]` (confirm that the ids reach `files` in order):
  `add(temp.files, body.id)`
- `modules/downloadAttachment/api.json`: `encodeURL(lower(parameters.task_id))`,
  `encodeURL(lower(parameters.attachment_id))`, `lower(parameters.task_id)`, `lower(parameters.attachment_id)` (the
  API's ids are lower case; the input pattern also accepts upper case); the file's metadata from the task read (also
  when the task has no files, or the id is not one of them):
  `first(map(body.decision.attachments, 'name', 'id', lower(parameters.attachment_id)))`,
  `first(map(body.decision.attachments, 'field', 'id', lower(parameters.attachment_id)))`,
  `first(map(body.decision.attachments, 'size', 'id', lower(parameters.attachment_id)))`,
  `first(map(body.decision.attachments, 'content_type', 'id', lower(parameters.attachment_id)))`,
  `first(map(body.decision.attachments, 'sha256', 'id', lower(parameters.attachment_id)))`, each but `field` with the task's
  own files as the fallback (confirm with a task file's id that File Name and Content Type are filled):
  `ifempty(first(map(body.decision.attachments, 'name', 'id', lower(parameters.attachment_id))), first(map(body.files, 'name', 'id', lower(parameters.attachment_id))))`,
  `ifempty(first(map(body.decision.attachments, 'size', 'id', lower(parameters.attachment_id))), first(map(body.files, 'size', 'id', lower(parameters.attachment_id))))`,
  `ifempty(first(map(body.decision.attachments, 'content_type', 'id', lower(parameters.attachment_id))), first(map(body.files, 'content_type', 'id', lower(parameters.attachment_id))))`,
  `ifempty(first(map(body.decision.attachments, 'sha256', 'id', lower(parameters.attachment_id))), first(map(body.files, 'sha256', 'id', lower(parameters.attachment_id))))`
- `modules/getTask/api.json`, `modules/cancelTask/api.json`: `encodeURL(parameters.id)`;
  cancel's 409 message: `ifempty(body.state, 'finished')`
- `modules/watchFinishedTasks/api.json`: `if(data.lastDate, addMinutes(data.lastDate, -2), '2000-01-01T00:00:00Z')`,
  `parseDate(item.finished_at)`
- `modules/watchFinishedTasks/epoch.json`: `addDays(now, -30)`, `formatDate(item.finished_at, 'YYYY-MM-DD HH:mm')`,
  `parseDate(item.finished_at)`
- `modules/watchFinishedTasksInstant/api.json`: `encodeURL(payload.id)`, and its `response.valid` (an object with
  `condition`, `message` and `type`, as Make's editor schema allows): `body.id === payload.id && !!body.finished_at`;
  confirm in an instant-trigger scenario that a valid task passes and, by posting `{"id":"<an open task's id>"}` to the address,
  that an unfinished task stops with the DataError
- `modules/makeApiCall/api.json`: `toCollection(parameters.headers, 'key', 'value')`,
  `toCollection(parameters.qs, 'key', 'value')`

Make's TypeScript SDK (`@makehq/sdk`) and CLI (`@makehq/cli`) were checked for an offline validator: neither has one
(both only call Make's API with a token). The upload script makes the same API calls as the SDK without depending on
it; the editor schemas are the offline check.

## Data and privacy

Make is a service you choose and contract with. When you connect TaskToHuman to it, it receives your tasks, including
fields marked sensitive, the decisions and the names of the people who decided, and keeps them in its run history
under its own terms. It is not a TaskToHuman sub-processor. Map only the fields you need, and use Make's
data-retention settings.
