import assert from 'node:assert/strict';
import { test } from 'node:test';

import { ACCESS_TOKEN, App, appTester, bundle, fixture, json, problem, rejection, withApi } from './helpers.mjs';
import { baseUrl } from '../dist/api.js';
import { MAX_ENCODED_NAME, attachmentFile, fetchAttachment, stashName } from '../dist/attachments.js';

const resolved = fixture('get-resolved').response.body;
const TASK = resolved.id;
const FILE = '01a1e3a8-0b6e-7c1d-9f0a-3c5d2e8b4a11';
const attachment = (extra = {}) => ({
  id: FILE,
  field: 'photo',
  name: 'damage.jpg',
  size: 5,
  content_type: 'image/jpeg',
  sha256: 'a'.repeat(64),
  url: `https://api.tasktohuman.com/v1/tasks/${TASK}/attachments/${FILE}`,
  ...extra,
});
const withAttachments = (list) => ({ ...resolved, decision: { ...resolved.decision, attachments: list } });

/** The JSON inside a dehydrated value (`hydrate|||{…}|||hydrate`; tests run without Zapier's signing secret). */
const dehydrated = (value) => {
  const match = /^hydrate\|\|\|(.*)\|\|\|hydrate$/.exec(value);
  assert.ok(match, value);
  return JSON.parse(match[1]);
};

const fileBytes = { status: 200, body: 'JPEG!', headers: { 'Content-Type': 'application/octet-stream', 'Content-Disposition': 'attachment; filename=damage.jpg' } };

test('the app registers the hydrator', () => {
  assert.equal(App.hydrators.attachmentFile, attachmentFile);
});

test('Find Task: each file still there gets a dehydrated file built from the task id and the attachment id only', async () => {
  const removed = attachment({ id: '01a1e3a8-0b6e-7c1d-9f0a-3c5d2e8b4a12', name: '', size: 0, removed: true });
  await withApi(() => json(200, withAttachments([attachment(), removed])), async () => {
    const [task] = await appTester(App.searches.find_task.operation.perform, bundle({ inputData: { task_id: TASK } }));
    const [kept, gone] = task.decision.attachments;
    const payload = dehydrated(kept.file);
    assert.equal(payload.type, 'file');
    assert.equal(payload.method, 'hydrators.attachmentFile');
    assert.deepEqual(payload.bundle, { task_id: TASK, attachment_id: FILE, name: 'damage.jpg', content_type: 'image/jpeg' });
    assert.equal(kept.url, attachment().url, 'the data is kept as the API sent it');
    assert.equal(gone.file, undefined, 'a removed file has nothing to download');
    assert.ok(!JSON.stringify(task).includes(ACCESS_TOKEN));
  });
});

test('Task Finished and the resumed wait carry the same files; a task without files is returned as it is', async () => {
  const listed = { ...withAttachments([attachment()]), finished_at: new Date().toISOString() };
  await withApi(() => json(200, { data: [listed] }), async () => {
    const [task] = await appTester(App.triggers.task_finished.operation.perform, bundle());
    assert.equal(dehydrated(task.decision.attachments[0].file).bundle.attachment_id, FILE);
  });
  await withApi(() => json(200, withAttachments([attachment()])), async () => {
    const task = await appTester(App.creates.create_task_wait.operation.performResume, bundle({ outputData: { id: TASK } }));
    assert.equal(dehydrated(task.decision.attachments[0].file).bundle.task_id, TASK);
  });
  await withApi(() => json(200, resolved), async () => {
    const [task] = await appTester(App.searches.find_task.operation.perform, bundle({ inputData: { task_id: TASK } }));
    assert.deepEqual(task, resolved);
  });
});

test('the download: GET /v1/tasks/{id}/attachments/{attachmentId} with the access token, asking for the bytes', async () => {
  await withApi(() => fileBytes, async (api) => {
    const result = await appTester(
      async (z, b) => {
        const response = await fetchAttachment(z, b);
        return { status: response.status, text: await response.text() };
      },
      bundle({ inputData: { task_id: TASK, attachment_id: FILE } }),
    );
    assert.deepEqual(result, { status: 200, text: 'JPEG!' });
    assert.equal(api.requests.length, 1);
    assert.equal(api.requests[0].path, `/v1/tasks/${TASK}/attachments/${FILE}`);
    assert.equal(api.requests[0].headers.authorization, `Bearer ${ACCESS_TOKEN}`);
    assert.equal(api.requests[0].headers.accept, 'application/octet-stream, application/problem+json');
  });
});

/** Runs the hydrator with z.stashFile recorded; returns what it was given. */
async function hydrate(inputData) {
  return appTester(
    async (z, b) => {
      const calls = [];
      const stub = {
        ...z,
        stashFile: (input, length, name, type) => {
          calls.push({ response: typeof input.body?.pipe === 'function' && input.status === 200, disposition: input.headers.get('content-disposition'), length, name, type });
          return Promise.resolve('https://zapier.example.test/stash/1');
        },
      };
      const url = await attachmentFile(stub, b);
      return { url, calls };
    },
    bundle({ inputData }),
  );
}

test('the hydrator hands the streamed response to z.stashFile with the file name and type of the metadata', async () => {
  await withApi(() => fileBytes, async () => {
    const stashed = await hydrate({ task_id: TASK, attachment_id: FILE, name: 'damage.jpg', content_type: 'image/jpeg' });
    assert.deepEqual(stashed, {
      url: 'https://zapier.example.test/stash/1',
      calls: [{ response: true, disposition: 'attachment; filename=damage.jpg', length: undefined, name: 'damage.jpg', type: 'image/jpeg' }],
    });
  });
});

test('without a name or type, the response goes to z.stashFile as it is (core reads its headers)', async () => {
  await withApi(() => fileBytes, async () => {
    const { calls } = await hydrate({ task_id: TASK, attachment_id: FILE });
    assert.deepEqual(calls.map(({ name, type }) => [name, type]), [[undefined, undefined]]);
    assert.equal(calls[0].response, true);
  });
});

test('a very long file name is shortened under Zapier\'s limit, keeping the extension; short names stay', async () => {
  assert.equal(stashName('damage.jpg'), 'damage.jpg');
  for (const long of ['a'.repeat(5000) + '.pdf', 'ñ'.repeat(3000) + '.docx', '日本'.repeat(2000), '😀'.repeat(1000) + '.png']) {
    const name = stashName(long);
    assert.ok(encodeURIComponent(name).length <= MAX_ENCODED_NAME, `${encodeURIComponent(name).length}`);
    assert.ok(encodeURIComponent(name).length < 1000, 'core refuses 1000 and more');
    const dot = long.lastIndexOf('.');
    if (dot > 0) assert.ok(name.endsWith(long.slice(dot)), name.slice(-8));
    assert.ok(long.startsWith(name.slice(0, 10)));
    assert.doesNotThrow(() => decodeURIComponent(encodeURIComponent(name)), 'no split surrogate pair');
  }
  await withApi(() => fileBytes, async () => {
    const { calls } = await hydrate({ task_id: TASK, attachment_id: FILE, name: `${'x'.repeat(4000)}.jpg`, content_type: 'image/jpeg' });
    assert.ok(calls[0].name.endsWith('.jpg') && calls[0].name.length <= MAX_ENCODED_NAME);
  });
});

test('a malformed id, a URL or a path instead of an id is refused before any request', async () => {
  const bad = [
    { task_id: '', attachment_id: FILE },
    { task_id: TASK, attachment_id: undefined },
    { task_id: 'not-a-uuid', attachment_id: FILE },
    { task_id: TASK, attachment_id: `https://evil.example.test/v1/tasks/${TASK}/attachments/${FILE}` },
    { task_id: `${TASK}/attachments/${FILE}`, attachment_id: FILE },
    { task_id: TASK, attachment_id: `../../${FILE}` },
    { task_id: TASK, attachment_id: `${FILE}?x=1` },
    { task_id: TASK, attachment_id: 42 },
  ];
  await withApi(() => fileBytes, async (api) => {
    for (const inputData of bad) {
      const error = await rejection(appTester(App.hydrators.attachmentFile, bundle({ inputData })));
      assert.equal(error.name, 'HaltedError', JSON.stringify(inputData));
      assert.match(error.message, /is not a TaskToHuman ID \(a UUID\)/);
    }
    assert.equal(api.requests.length, 0);
  });
});

test('refused downloads: removed (410), not found (404), refused token (401) and the rest of the error table', async () => {
  const cases = [
    [problem(410, 'attachment_removed'), 'HaltedError', /removed to fit the organization's storage allowance/],
    [{ status: 404, body: '' }, 'HaltedError', /not found in this workspace and mode/i],
    [problem(401, 'unauthorized'), 'RefreshAuthError', /./],
    [problem(429, 'rate_limited'), 'ThrottledError', /wait 60 seconds/],
    [problem(503, 'unavailable'), 'AppError', /HTTP 503/],
  ];
  for (const [reply, name, message] of cases) {
    await withApi(() => reply, async () => {
      const error = await rejection(appTester(App.hydrators.attachmentFile, bundle({ inputData: { task_id: TASK, attachment_id: FILE } })));
      assert.equal(error.name, name, `${reply.status}`);
      assert.match(error.message, message, `${reply.status}`);
      assert.ok(!error.message.includes(ACCESS_TOKEN));
    });
  }
});

test('a request to another host never gets the access token; only the app\'s own Accept is kept', () => {
  const result = App.beforeRequest[0]({ url: 'https://elsewhere.example.test/file', headers: { Accept: 'application/octet-stream' } }, {}, bundle());
  assert.equal(result.headers.Authorization, undefined);
  const own = App.beforeRequest[0]({ url: `${baseUrl()}/v1/me`, headers: { accept: 'text/html' } }, {}, bundle());
  assert.equal(own.headers.Accept, 'application/json');
  assert.equal(own.headers.accept, undefined);
});
