# tasktohuman-integrations

Official integrations for [TaskToHuman](https://tasktohuman.com).

## SDKs

| Package | Folder | Released versions |
| --- | --- | --- |
| `@tasktohuman/sdk` (TypeScript) | [`sdks/typescript`](sdks/typescript) | [npm](https://www.npmjs.com/package/@tasktohuman/sdk) |
| `tasktohuman` (Python) | [`sdks/python`](sdks/python) | [PyPI](https://pypi.org/project/tasktohuman/) |
| `TaskToHuman` (.NET) | [`sdks/dotnet`](sdks/dotnet) | [NuGet](https://www.nuget.org/packages/TaskToHuman) |
| `com.tasktohuman:tasktohuman` (Java) | [`sdks/java`](sdks/java) | [Maven Central](https://central.sonatype.com/artifact/com.tasktohuman/tasktohuman) |

The four SDKs cover the public API `/v1` (create, get, list and cancel tasks, naming the approvers of open steps,
listing and reading task types with their fields, listing humans, polling finished tasks with their details, uploading
files for a task and downloading a task's files, `me`, `entitlements`), waiting for a decision, and verifying signed
callbacks. Instead of an API key they also take an OAuth connection: people sign in and connect their own workspace to
your product, and the SDK renews the tokens.

- **TypeScript**: Node.js 22 or later; the platform's `fetch` and Web Crypto, no runtime dependencies.
- **Python**: 3.10 or later; the standard library, no dependencies.
- **.NET**: .NET 8 or later, no dependencies. It takes your own `HttpClient`, with your handlers and resilience pipeline.
- **Java**: 17 or later, with Jackson as its only runtime dependency. It takes your own `java.net.http.HttpClient`, or any
  HTTP client behind its small `HttpTransport` interface.

A `tth_test_…` key works exactly like a `tth_live_…` key and notifies only you: start with one.

### TypeScript quick start

```sh
npm install @tasktohuman/sdk
```

```ts
import { TaskToHuman } from "@tasktohuman/sdk";

const tth = new TaskToHuman({ apiKey: process.env.TTH_API_KEY! }); // tth_live_… or tth_test_…

const task = await tth.createTask(
  {
    task_type: "approve_refund",
    title: "Refund €249 to order #4821?",
    payload: { order_id: "4821", amount: 249, reason: "Arrived damaged" },
    deadline_minutes: 120,
  },
  // Identifies the real-world request: sending it again returns the same task instead of asking twice.
  { idempotencyKey: "refund-4821" },
);

const done = await tth.waitForDecision(task.id, { timeoutMs: 15 * 60_000 });
if (done.decision && !done.decision.automatic && ["approved", "edited"].includes(done.decision.action)) {
  // A person approved. For "edited", the changed values are in done.decision.payload.
}
```

More, including `verifyCallback`: [sdks/typescript/README.md](sdks/typescript/README.md).

### Python quick start

```sh
pip install tasktohuman
```

```python
import os

from tasktohuman import TaskToHuman

tth = TaskToHuman(os.environ["TTH_API_KEY"])  # tth_live_… or tth_test_…

order_id = "4821"
task = tth.create_task(
    "approve_refund",  # a task type of your workspace
    title=f"Refund €249 to order #{order_id}?",
    payload={"order_id": order_id, "amount": 249, "reason": "Arrived damaged"},
    deadline_minutes=120,
    idempotency_key=f"refund-{order_id}",  # names the real-world request
)

task = tth.wait_for_decision(task["id"], timeout=600)
decision = task["decision"]
if decision and not decision["automatic"] and decision["action"] in ("approved", "edited"):
    ...  # a person approved: refund (with decision["payload"] when edited)
```

More, including `verify_callback` and `AsyncTaskToHuman`: [sdks/python/README.md](sdks/python/README.md).

### .NET quick start

```sh
dotnet add package TaskToHuman
```

```csharp
using System.Text.Json.Nodes;
using TaskToHuman;

using var tth = new TaskToHumanClient(new TaskToHumanOptions
{
    ApiKey = Environment.GetEnvironmentVariable("TTH_API_KEY"), // tth_live_… or tth_test_…
});

var task = await tth.CreateTaskAsync(
    new CreateTaskRequest
    {
        TaskType = "approve_refund",
        Title = "Refund €249 to order #4821?",
        Payload = new JsonObject { ["order_id"] = "4821", ["amount"] = 249, ["reason"] = "Arrived damaged" },
        DeadlineMinutes = 120,
    },
    idempotencyKey: "refund-4821"); // names the real-world request

var done = await tth.WaitForDecisionAsync(task.Id, new WaitOptions { Timeout = TimeSpan.FromMinutes(15) });
if (done.Decision is { Automatic: false, Action: DecisionActions.Approved or DecisionActions.Edited })
{
    // A person approved. For "edited", the changed values are in done.Decision.Payload.
}
```

More, including `CallbackVerifier`, dependency injection and a circuit breaker:
[sdks/dotnet/README.md](sdks/dotnet/README.md).

### Java quick start

Add `com.tasktohuman:tasktohuman` with the [latest version](https://central.sonatype.com/artifact/com.tasktohuman/tasktohuman)
to your Maven or Gradle build.

```java
import com.tasktohuman.*;
import java.time.Duration;
import java.util.List;
import java.util.Map;

TaskToHuman tth = TaskToHuman.create(System.getenv("TTH_API_KEY")); // tth_live_… or tth_test_…

Task task = tth.createTask(
        CreateTaskRequest.builder("approve_refund")
                .title("Refund €249 to order #4821?")
                .payload(Map.of("order_id", "4821", "amount", 249, "reason", "Arrived damaged"))
                .deadlineMinutes(120)
                .build(),
        "refund-4821"); // names the real-world request

Decision decision = tth.waitForDecision(task.id(), WaitOptions.timeout(Duration.ofMinutes(15))).decision();
if (!decision.automatic() && List.of(Decision.APPROVED, Decision.EDITED).contains(decision.action())) {
    // A person approved. For "edited", the changed values are in decision.payload().
}
```

More, including `CallbackVerifier` and your own HTTP client: [sdks/java/README.md](sdks/java/README.md).

In every SDK, act on a decision only when `automatic` is false: a task type's default action can finish an
unanswered task as `approved` with state `expired`. In production, give the task a `callback_url` and verify the
signed callback instead of polling.

## n8n community node

| Package | Folder | Released versions |
| --- | --- | --- |
| `n8n-nodes-tasktohuman` (npm) | [`n8n`](n8n) | [npm](https://www.npmjs.com/package/n8n-nodes-tasktohuman) |

A TaskToHuman node for n8n (create a task, with files from the item's binary data, create one and wait for the
decision, get, list and cancel tasks, download a file of a task as binary data) and a trigger that starts a workflow when a task finishes. No runtime dependencies (n8n's rule for community nodes); it
calls `/v1` through n8n's own HTTP helpers. Install, credentials and every operation: [n8n/README.md](n8n/README.md).

## Zapier app

A Zapier CLI app in [`zapier`](zapier) (1.0.0 in Zapier's public beta since 2026-12-07; 1.1.0, with task files,
next; MIT): trigger Task Finished; actions Create Task, Create Task and Wait for Decision (both take files for the people answering), Cancel Task; search Find
Task. The files sent with a decision and the task's own files come as line items with a file field that later steps
can use (downloaded only when a step uses it). Connecting, operations and development:
[zapier/README.md](zapier/README.md).

## Make app

A Make custom app in [`make`](make) (1.0.0, not available in Make yet; MIT), kept as component files with an upload
script: Create a Task (with files), Get a Task, Cancel a Task, Search Tasks, Watch Finished Tasks (polling and instant), Download an
Attachment (a file of a task, in Make's file shape), Make an API Call. Modules, tests and what only Make can prove: [make/README.md](make/README.md).

## GitHub Action

| Action | Repository | Status |
| --- | --- | --- |
| TaskToHuman GitHub Action | [MobiusApps/tasktohuman-action](https://github.com/MobiusApps/tasktohuman-action); [GitHub Marketplace](https://github.com/marketplace/actions/tasktohuman) | 1.0.0; `uses: MobiusApps/tasktohuman-action@<full commit SHA> # v1.0.0` |

Creates a task from any GitHub Actions workflow (approvals, data entry, reviews) and outputs its id and link;
optionally waits for the decision, and can withdraw the task type's older open tasks first. It now lives in its own
repository, with its inputs, outputs, examples and releases. Using the old reference
`MobiusApps/tasktohuman-integrations/github-action@…` (tags `github-action-v1*`)? It keeps working at its pinned
commit but gets no updates: switch to `MobiusApps/tasktohuman-action@<full commit SHA> # v1.0.0`, with the same inputs.

## The contract they are tested against

- `openapi/public-v1.json`: the OpenAPI description of the public API `/v1`, from which the
  [API reference](https://docs.tasktohuman.com) is built. Each SDK's drift test checks its types against it.
- `fixtures/api/*.json`: the documentation's request/response examples, checked against the real API; the packages'
  unit tests replay them on a local fake server.
- `fixtures/callback-signature.json`: the callback signature test vectors, the same ones TaskToHuman's own signer is
  tested with.

The maintainers refresh these files when the API changes. The tests never call a real TaskToHuman host.

## Developing

### TypeScript (`sdks/typescript`)

```sh
cd sdks/typescript
npm ci --ignore-scripts
npm run check:edge   # no node: imports in src/, no runtime dependencies
npm run typecheck
npm test             # node:test, against a local fake API only
npm run build        # dist/
```

### n8n node (`n8n`)

```sh
cd n8n
npm ci --ignore-scripts
npm run lint         # n8n's community node rules (strict mode)
npm run typecheck
npm test             # builds, then node:test against fakes only
npm run build        # dist/
```

### Zapier app (`zapier`)

```sh
cd zapier
npm ci --ignore-scripts
npm run lint
npm run typecheck
npm test             # builds, then node:test with Zapier's app tester against a local fake API only
npm run validate     # Zapier's local schema check: no login, no network
```

### Make app (`make`)

```sh
cd make
npm ci --ignore-scripts
npm test                            # node:test on the files: Make's editor schemas, the OpenAPI contract, no network
node scripts/upload.mjs --dry-run   # what an upload to Make would send, without sending
```

### Python (`sdks/python`)

```sh
cd sdks/python
python3 -m venv .venv && .venv/bin/pip install build==1.6.1 mypy==2.4.1
.venv/bin/python -m mypy                                             # --strict, configured in pyproject.toml
PYTHONPATH=src .venv/bin/python -m unittest discover -s tests -v     # against a local fake API only
.venv/bin/python -m build --outdir dist .                            # sdist and wheel in dist/
```

### .NET (`sdks/dotnet`)

With the .NET 8 and .NET 10 SDKs:

```sh
cd sdks/dotnet
dotnet restore --locked-mode
dotnet build -c Release --no-restore
dotnet test -c Release --no-build      # on .NET 8 and .NET 10, against a local fake API only
dotnet pack src/TaskToHuman -c Release --no-build -o artifacts
```

### Java (`sdks/java`)

With a JDK 17 (the Maven Wrapper downloads Maven):

```sh
cd sdks/java
./mvnw -Prelease -Dgpg.skip verify     # build, tests against fakes only, sources and javadoc jars; unsigned
```

## CI

`.github/workflows/sdk-ci.yml` (pushes to `main`, pull requests from this repository's own branches, manual dispatch)
has one job per SDK, one for the n8n node, one for the Zapier app and one for the Make app, and runs the steps above;
the Python job runs on Python 3.10 and 3.14 and repeats the tests against the built wheel, and the .NET job tests on
.NET 8 and .NET 10. A check (`.github/scripts/check-runners.py`) keeps every job on the project's self-hosted runner
(`runs-on: [self-hosted, linux, x64, tasktohuman]`), except the two jobs that upload to npm, which run on a
GitHub-hosted runner because npm accepts provenance only from one; `actionlint` reads that label from
`.github/actionlint.yaml`.

Pull requests from forks skip the package jobs (the `if:` on each); a maintainer reviews the change before its checks
run. Changes to `.github/` from a fork are not accepted.

### CI and publishing

The SDKs (`@tasktohuman/sdk` on npm, `tasktohuman` on PyPI, `TaskToHuman` on NuGet, `com.tasktohuman:tasktohuman` on
Maven Central) and the n8n node (`n8n-nodes-tasktohuman` on npm) are published by `sdk-ci`. npm, PyPI and NuGet
get the very files its jobs built and tested, with trusted publishing (OIDC, no stored tokens): the npm packages carry
provenance, the PyPI files attestations. The Java SDK is built again from the same commit,
because Maven signs and uploads in one run.

A release:

1. In one commit, raise the package's version (`sdks/typescript/package.json` together with
   `sdks/typescript/src/version.ts`, `sdks/python/src/tasktohuman/_version.py`,
   `sdks/dotnet/src/TaskToHuman/TaskToHuman.csproj`, `sdks/java/pom.xml` together with `Version.java` and the
   `<version>` in its README, or `n8n/package.json`) and give its `CHANGELOG.md` a top entry `## <version> (<YYYY-MM-DD>)`.
2. Push to `main`. The package jobs run; the `plan` job asks npm, PyPI, NuGet and Maven Central whether each
   version is already there and writes a table to the run's summary (`@tasktohuman/sdk | 0.1.1 | not on npm: publish`,
   `tasktohuman | 0.1.0 | already on PyPI`).
3. When every package job has passed, the publish jobs upload only the packages the plan marked. A push that does not
   change a published version publishes nothing.

The plan fails, and nothing is published, when a registry gives no clean answer (after a few tries), when a version
is lower than the registry's latest, when a package to publish has no dated changelog entry for its version, or when
`src/version.ts` and `package.json` disagree. Pre-releases (`0.2.0-rc.1`, `0.2.0rc1`) are never published
automatically: a maintainer publishes them deliberately. Pull requests, other branches and forks never publish.

Each publish job uses a protected environment (`npm`, `pypi`, `nuget` or `maven`). With a required reviewer there,
every publish waits for a maintainer's approval in GitHub (approve each publish); without one, publishing is fully automatic. The
registries add their own protection: a version can be published only once.

A run by hand on `main` chooses with its `publish` input: `no` (default: test only), `auto` (as a push does), or
`npm`, `pypi`, `both` (npm and PyPI: the TypeScript and Python SDKs), `n8n`, `nuget`, `maven` (exactly those packages,
without asking the registries; the changelog check still applies), `zapier` (the Zapier app only), or `make` (the Make
app only).

The Zapier app is pushed to Zapier by the `publish-zapier` job, on the self-hosted runner, after every package job
passed: on a push to `main` that changes `zapier/src`, `zapier/package.json` or `zapier/package-lock.json`, and on a
run by hand with `publish` = `zapier`. It builds the app without a Zapier login and uploads it as the version in
`zapier/package.json`, with the deploy key in the `zapier` environment's secret `ZAPIER_DEPLOY_KEY` (set-up and what
stays by hand: [zapier/README.md](zapier/README.md), "Owner setup"). `auto` on a run by hand does not push it.

The Make app is uploaded to Make by the `publish-make` job, on the self-hosted runner, after every package job passed:
on a push to `main` that changes `make/app` or `make/scripts/upload.mjs`, and on a run by hand with `publish` = `make`
(also the way to retry a failed upload). It runs `make/scripts/upload.mjs --check --update-only`, then the upload with
`--update-only`, with the `make` environment's secrets `MAKE_API_KEY` and `MAKE_ZONE` (and the optional
`MAKE_APP_NAME`); it only updates an existing app and never creates one. Make has no staging, so give that
environment a required reviewer. The first upload (which creates the app), `--set-common` and the acceptance
scenarios in Make stay by hand (set-up:
[make/README.md](make/README.md), "Owner setup (CI uploads)"). `auto` on a run by hand does not upload it.

### Owner setup for NuGet and Maven Central (once)

Until the settings below exist, `publish-nuget` and `publish-maven` stay green with a notice and publish nothing.
Once they exist, the next push to `main` (or a run by hand with `publish` = `auto`, `nuget` or `maven`) publishes.
Create both environments in the repository's **Settings**, **Environments**, with a required reviewer and only the
`main` branch allowed.

**NuGet** (environment `nuget`):

1. Create an account on [nuget.org](https://www.nuget.org) (sign in with a Microsoft account): the one that
   will own the package, or a member of the organization that will.
2. Under your user name, **Trusted Publishing**, add a policy and choose that account or organization as its owner:

   | Field | Value |
   | --- | --- |
   | Repository Owner | `MobiusApps` |
   | Repository | `tasktohuman-integrations` |
   | Workflow File | `sdk-ci.yml` |
   | Environment | `nuget` |

   If it asks for scopes, allow new packages as well as new versions, with the glob pattern `TaskToHuman`.

3. In the `nuget` environment, add the **variable** (not a secret) `NUGET_USER`: the nuget.org profile name of the person
   who made the policy, not the e-mail address.
4. The repository runs only the actions on its allow-list (**Settings**, **Actions**, **General**): add
   `NuGet/login@*` there, next to `pypa/gh-action-pypi-publish@*`. Without it the whole workflow is refused at start
   ("startup failure"), and no job runs.

There is no API key to store: each publish gets its own, which lives one hour.

**Maven Central** (environment `maven`):

1. Create an account on [central.sonatype.com](https://central.sonatype.com). Under your user name, **View Namespaces**,
   **Add Namespace**: `com.tasktohuman`.
2. Copy its verification key into a DNS TXT record on `tasktohuman.com` itself (not a subdomain). When the record is
   visible, choose **Verify Namespace** and wait for "Verified".
3. On [central.sonatype.com/usertoken](https://central.sonatype.com/usertoken), **Generate User Token**. Save its two
   values as the secrets `CENTRAL_TOKEN_USERNAME` and `CENTRAL_TOKEN_PASSWORD`. They are shown once, and the token can
   expire.
4. Make a signing key with a passphrase and publish its public half. Sign with the primary key, as below:
   Maven Central verifies signatures only against a primary key, not a signing subkey.

   ```sh
   gpg --quick-gen-key "TaskToHuman <support@tasktohuman.com>" rsa4096 sign 2y   # asks for the passphrase
   gpg --list-keys support@tasktohuman.com                                       # shows the key id
   gpg --keyserver keyserver.ubuntu.com --send-keys <key id>
   gpg --armor --export-secret-keys <key id>                                     # the secret half
   ```

5. Save the whole output of the last command as the secret `MAVEN_GPG_KEY` and the passphrase as `MAVEN_GPG_PASSPHRASE`.
   Keep a copy of both in your password manager. Before the key expires, extend it and send it to the key server again.

A version on Maven Central can never be changed or removed, and one on NuGet can only be hidden.

### Releases on GitHub

When `sdk-ci` runs on `main` and every package job passes, its last job creates a GitHub Release of that commit:

- **Name:** `YYYYMMDD-xx`, the UTC date and a counter from `00` for the first release of that day (`20261120-00`,
  `20261120-01`); the tag has the same name, on the released commit. One commit gets one release: running the
  workflow again on the same commit creates no second one.
- **Notes:** the commit, the CI run, the version of each SDK (`sdks/typescript/package.json`,
  `sdks/python/src/tasktohuman/_version.py`, `sdks/dotnet/src/TaskToHuman/TaskToHuman.csproj`, `sdks/java/pom.xml`), of
  the n8n node (`n8n/package.json`), of the Zapier app
  (`zapier/package.json`, not attached) and of the Make app (`make/package.json`; its files are attached as
  `make-app-<version>.zip`), and the commits since the previous release (subject lines only).
- **Attached:** the packages the jobs built and tested: the npm tarballs (`tasktohuman-sdk-<version>.tgz`,
  `n8n-nodes-tasktohuman-<version>.tgz`), the Python sdist and wheel, the NuGet package
  (`TaskToHuman.<version>.nupkg`) and the Java jars (`tasktohuman-<version>.jar`, `-sources.jar`, `-javadoc.jar`,
  unsigned), each with its SHA-256 in the notes. They are the files a publish would send, except the Java jars, which
  `publish-maven` builds again and signs; the release itself publishes nothing to a package registry. The packages have
  no runtime dependencies except the Java SDK's Jackson (declared in its `pom.xml`), so there is no SBOM.

"Previous release" in the notes is the newest release of a commit this one descends from. If a newer run of the
workflow cancels this job halfway, at most a draft is left; a later release finishes or (after a day) deletes it.

The release number is not the SDK version: several releases can carry the same `0.1.0` until the version is raised.
The script is `.github/scripts/github_release.py` (tests: `python3 .github/scripts/github_release_test.py`); it uses
the job's `GITHUB_TOKEN` with `contents: write`.

## Contributing and security

Issues and pull requests are welcome. Before opening a pull request, run the checks of the package you changed
(above); the tests must not call a real TaskToHuman host. Report vulnerabilities privately to
security@tasktohuman.com, not in a public issue.

## Licence

The n8n node (`n8n/`) is licensed under the MIT licence ([n8n/LICENSE.md](n8n/LICENSE.md)), as n8n requires for
community nodes. The Zapier app (`zapier/`) and the Make app (`make/`) are licensed under the MIT licence too ([zapier/LICENSE](zapier/LICENSE), [make/LICENSE](make/LICENSE)). The four SDKs are licensed under the Apache License, Version 2.0 (see [LICENSE](./LICENSE), [NOTICE](./NOTICE) and
the copy inside each package). You may use them freely in free or commercial projects without publishing your own
source code.

No warranty: the software is provided "AS IS", without warranties or conditions of any kind and without liability;
see sections 7 and 8 of the licence.

The licence covers the code only: the TaskToHuman name and logo are not licensed (see section 6).
