// Task files: the Files input of Create Task and Create Task and Wait for Decision (downloaded from what Zapier hands
// over, uploaded with POST /v1/attachments, named in files) and the task's own files in the outputs. Fake API only.
import assert from 'node:assert/strict';
import { test } from 'node:test';

import { ACCESS_TOKEN, App, appTester, bundle, fixture, json, problem, rejection, withApi } from './helpers.mjs';
import { inputFileName } from '../dist/attachments.js';

const createTask = App.creates.create_task.operation;
const createTaskWait = App.creates.create_task_wait.operation;
const created = fixture('create').response.body;
const resolved = fixture('get-resolved').response.body;
const staged = fixture('upload-file').response.body;
const SECOND = '01a1e3b2-77c4-7d21-9a0e-5b2f6c3d0002';

/** The JSON inside a dehydrated value (`hydrate|||{…}|||hydrate`). */
const dehydrated = (value) => JSON.parse(/^hydrate\|\|\|(.*)\|\|\|hydrate$/.exec(value)[1]);

/** The fake API also serves the files Zapier hands over, under /zapier-files/. */
const routes = (task = created) => (request, index) => {
  if (request.path === '/zapier-files/contract') {
    return { status: 200, body: '%PDF-1.7 x', headers: { 'Content-Disposition': 'attachment; filename="contract.pdf"' } };
  }
  if (request.path === '/zapier-files/notes.txt') return { status: 200, body: 'notes' };
  if (request.path.startsWith('/zapier-files/')) return { status: 404, body: 'gone' };
  if (request.path === '/v1/attachments') return json(201, index === 1 ? staged : { ...staged, id: SECOND, name: 'notes.txt' });
  return json(201, task);
};

test('Files is a list of Zapier files on both creates', () => {
  for (const operation of [createTask, createTaskWait]) {
    const input = operation.inputFields.find((field) => field.key === 'files');
    assert.equal(input.type, 'file');
    assert.equal(input.list, true);
    assert.equal(input.required, false);
  }
});

test('Create Task downloads each file, uploads it, then creates the task with their ids; the output lists them with a File', async () => {
  await withApi(routes(), async (api) => {
    const base = process.env.TTH_BASE_URL;
    const result = await appTester(
      createTask.perform,
      bundle({ inputData: { task_type: 'approve_contract', files: [`${base}/zapier-files/contract`, `${base}/zapier-files/notes.txt`], idempotency_key: 'contract-7' } }),
    );
    assert.deepEqual(api.requests.map((r) => `${r.method} ${r.path}`), [
      'GET /zapier-files/contract',
      'POST /v1/attachments',
      'GET /zapier-files/notes.txt',
      'POST /v1/attachments',
      'POST /v1/tasks',
    ]);
    const upload = api.requests[1];
    const boundary = /^multipart\/form-data; boundary=(.+)$/.exec(upload.headers['content-type'])[1];
    assert.equal(
      upload.text,
      `--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="contract.pdf"\r\nContent-Type: application/octet-stream\r\n\r\n%PDF-1.7 x\r\n--${boundary}--\r\n`,
    );
    assert.equal(upload.headers.authorization, `Bearer ${ACCESS_TOKEN}`);
    assert.match(api.requests[3].text, /filename="notes.txt"/, 'the name from the URL without Content-Disposition');
    assert.deepEqual(api.requests[4].body.files, [staged.id, SECOND]);
    assert.equal(api.requests[4].headers['idempotency-key'], 'contract-7');
    assert.equal(result.id, created.id);
    assert.equal(result.files.length, 2);
    assert.equal(result.files[0].expires_at, undefined);
    assert.deepEqual(dehydrated(result.files[0].file).bundle, { task_id: created.id, attachment_id: staged.id, name: 'contract.pdf', content_type: 'application/pdf' });
  });
});

test('without Files nothing is uploaded and the body and output have no files', async () => {
  await withApi(routes(), async (api) => {
    const result = await appTester(createTask.perform, bundle({ inputData: { task_type: 'approve_refund' } }));
    assert.equal(api.requests.length, 1);
    assert.equal('files' in api.requests[0].body, false);
    assert.equal('files' in result, false);
  });
});

test('text instead of a file, more than 10 files or a failed download stop before anything is created', async () => {
  await withApi(routes(), async (api) => {
    const text = await rejection(appTester(createTask.perform, bundle({ inputData: { task_type: 'a', files: ['just text'] } })));
    assert.equal(text.name, 'HaltedError');
    const many = await rejection(appTester(createTask.perform, bundle({ inputData: { task_type: 'a', files: Array(11).fill('https://x.example/f') } })));
    assert.match(many.message, /at most 10 files/);
    const missing = await rejection(
      appTester(createTask.perform, bundle({ inputData: { task_type: 'a', files: [`${process.env.TTH_BASE_URL}/zapier-files/gone`] } })),
    );
    assert.match(missing.message, /could not be downloaded/);
    assert.ok(api.requests.every((r) => r.path !== '/v1/tasks' && r.path !== '/v1/attachments'));
  });
});

test('refused uploads stop the run with the API\'s reason; the task is not created', async () => {
  const cases = [
    [problem(403, 'feature_not_in_plan', { feature: 'page.task_files' }), /page\.task_files/],
    [problem(403, 'attachment_storage_full'), /attachment_storage_full/],
    [problem(400, 'attachment_type_not_allowed'), /attachment_type_not_allowed/],
    [problem(413, 'attachment_too_large'), /attachment_too_large/],
  ];
  for (const [reply, message] of cases) {
    await withApi((request) => (request.path === '/v1/attachments' ? reply : routes()(request, 1)), async (api) => {
      const error = await rejection(
        appTester(createTask.perform, bundle({ inputData: { task_type: 'a', files: [`${process.env.TTH_BASE_URL}/zapier-files/contract`] } })),
      );
      assert.equal(error.name, 'HaltedError');
      assert.match(error.message, message);
      assert.ok(api.requests.every((r) => r.path !== '/v1/tasks'));
    });
  }
});

test('Create Task and Wait uploads first; the resumed task carries its files with a File each', async () => {
  await withApi(routes(), async (api) => {
    const result = await appTester(
      createTaskWait.perform,
      bundle({ inputData: { task_type: 'approve_contract', deadline_minutes: 60, files: [`${process.env.TTH_BASE_URL}/zapier-files/contract`] } }),
    );
    assert.deepEqual(api.requests.at(-1).body.files, [staged.id]);
    assert.ok(api.requests.at(-1).body.callback_url);
    assert.equal(result.callback_received, false);
    assert.equal(result.files[0].id, staged.id);
  });
  const file = { id: staged.id, name: 'contract.pdf', size: 10, content_type: 'application/pdf', sha256: staged.sha256, url: 'u' };
  await withApi(() => json(200, { ...resolved, files: [file] }), async () => {
    const task = await appTester(createTaskWait.performResume, bundle({ outputData: { id: resolved.id } }));
    assert.deepEqual(dehydrated(task.files[0].file).bundle, { task_id: resolved.id, attachment_id: staged.id, name: 'contract.pdf', content_type: 'application/pdf' });
    assert.equal(task.files[0].url, 'u', 'the data is kept as the API sent it');
  });
});

test('Find Task and Task Finished dehydrate the task\'s files; a removed one gets no File', async () => {
  const kept = { id: staged.id, name: 'contract.pdf', size: 10, content_type: 'application/pdf', sha256: staged.sha256, url: 'u' };
  const gone = { ...kept, id: SECOND, name: '', size: 0, removed: true };
  await withApi(() => json(200, { ...resolved, files: [kept, gone] }), async () => {
    const [task] = await appTester(App.searches.find_task.operation.perform, bundle({ inputData: { task_id: resolved.id } }));
    assert.equal(dehydrated(task.files[0].file).bundle.attachment_id, staged.id);
    assert.equal(task.files[1].file, undefined);
  });
  const listed = { ...resolved, files: [kept], finished_at: new Date().toISOString() };
  await withApi(() => json(200, { data: [listed] }), async () => {
    const [task] = await appTester(App.triggers.task_finished.operation.perform, bundle());
    assert.equal(dehydrated(task.files[0].file).bundle.task_id, resolved.id);
  });
});

test('the file name: Content-Disposition (filename* first), else the URL\'s last segment, else "file"', () => {
  assert.equal(inputFileName("attachment; filename=a.pdf; filename*=UTF-8''r%C3%A9sum%C3%A9.pdf", 'https://x/y'), 'résumé.pdf');
  assert.equal(inputFileName('attachment; filename="q \\"x\\".txt"', 'https://x/y'), 'q "x".txt');
  assert.equal(inputFileName(undefined, 'https://files.example/a/b/report%201.csv?sig=1'), 'report 1.csv');
  assert.equal(inputFileName(undefined, 'https://files.example/'), 'file');
});

test('when the create answer has its own files, Create Task keeps them (with url) and adds a File to each', async () => {
  const apiFiles = [{ id: staged.id, name: 'contract.pdf', size: 10, content_type: 'application/pdf', sha256: staged.sha256, url: 'u' }];
  await withApi(routes({ ...created, files: apiFiles }), async () => {
    const result = await appTester(
      createTask.perform,
      bundle({ inputData: { task_type: 'approve_contract', files: [`${process.env.TTH_BASE_URL}/zapier-files/contract`] } }),
    );
    assert.equal(result.files.length, 1);
    assert.equal(result.files[0].url, 'u');
    assert.equal(dehydrated(result.files[0].file).bundle.attachment_id, staged.id);
  });
});
