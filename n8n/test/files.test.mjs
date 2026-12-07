// Option Files on Create and Create and Wait: the item's binary fields uploaded (POST /v1/attachments), then named in
// files; Download Attachment also downloads a task's own files. Fakes only, no network.
import assert from 'node:assert/strict';
import { test } from 'node:test';

import { API_KEY, fakeContext, fixture, json, load } from './helpers.mjs';

const { TaskToHuman } = load('nodes/TaskToHuman/TaskToHuman.node.js');
const node = new TaskToHuman();
const created = fixture('api/create.json').response.body;
const staged = fixture('api/upload-file.json').response.body;
const SECOND = '01a1e3b2-77c4-7d21-9a0e-5b2f6c3d0002';

const binaries = {
	data: { fileName: 'contract.pdf', mimeType: 'application/pdf', bytes: Buffer.from('%PDF-1.7 x') },
	notes: { fileName: 'Notas "finais".txt', mimeType: 'text/plain', bytes: Buffer.from('ok') },
};

/** A context whose item has binary fields, with n8n's binary helpers faked over them. */
function filesContext({ operation = 'create', files = 'data', routes, continueOnFail = false } = {}) {
	const ctx = fakeContext({
		params: { operation, taskType: { mode: 'key', value: 'approve_contract' }, payload: '{}', options: { files } },
		routes,
		continueOnFail,
	});
	ctx.helpers.assertBinaryData = (_i, name) => {
		if (!binaries[name]) throw new Error(`This operation expects the node's input data to contain a binary file '${name}'`);
		return binaries[name];
	};
	ctx.helpers.getBinaryDataBuffer = async (_i, name) => binaries[name].bytes;
	return ctx;
}

const uploadsThenCreate = (task = created) => (options, index) =>
	options.url.endsWith('/v1/attachments')
		? json(201, JSON.stringify(index === 1 ? staged : { ...staged, id: SECOND, name: 'Notas "finais".txt' }))
		: json(201, task);

test('the Files option is in the create options', () => {
	const options = node.description.properties.find((p) => p.name === 'options');
	const files = options.options.find((o) => o.name === 'files');
	assert.equal(files.type, 'string');
	assert.match(files.description, /separated by commas/);
});

test('Create uploads each named binary field, then creates the task with their ids; the output lists the files', async () => {
	const ctx = filesContext({ files: ' data , notes ', routes: uploadsThenCreate() });
	const [[item]] = await node.execute.call(ctx);
	assert.deepEqual(ctx.calls.map((c) => `${c.method} ${c.url}`), [
		'POST https://api.example.test/v1/attachments',
		'POST https://api.example.test/v1/attachments',
		'POST https://api.example.test/v1/tasks',
	]);
	const [upload] = ctx.calls;
	assert.equal(upload.credentialType, 'taskToHumanApi', 'the credential adds the key');
	assert.equal(upload.json, false);
	const boundary = /^multipart\/form-data; boundary=(.+)$/.exec(upload.headers['Content-Type'])[1];
	assert.equal(
		upload.body.toString('utf8'),
		`--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="contract.pdf"\r\nContent-Type: application/octet-stream\r\n\r\n%PDF-1.7 x\r\n--${boundary}--\r\n`,
	);
	assert.match(ctx.calls[1].body.toString('utf8'), /filename="Notas %22finais%22.txt"/);
	assert.deepEqual(ctx.calls[2].body.files, [staged.id, SECOND]);
	assert.equal(ctx.calls[2].headers['Idempotency-Key'], 'n8n-exec-42-node-1-0');
	const { expires_at: _drop, ...metadata } = staged;
	assert.deepEqual(item.json.files, [metadata, { ...metadata, id: SECOND, name: 'Notas "finais".txt' }]);
	assert.equal(item.json.id, created.id);
});

test('without Files nothing is uploaded and the body has no files', async () => {
	const ctx = filesContext({ files: '', routes: () => json(201, created) });
	const [[item]] = await node.execute.call(ctx);
	assert.equal(ctx.calls.length, 1);
	assert.equal('files' in ctx.calls[0].body, false);
	assert.equal('files' in item.json, false);
});

test('a missing binary field or more than 10 stop before anything is created', async () => {
	const missing = filesContext({ files: 'nope', routes: uploadsThenCreate() });
	await assert.rejects(node.execute.call(missing), /binary file 'nope'/);
	assert.equal(missing.calls.length, 0);

	const many = filesContext({ files: Array.from({ length: 11 }, () => 'data').join(','), routes: uploadsThenCreate() });
	await assert.rejects(node.execute.call(many), /at most 10 files/);
	assert.equal(many.calls.length, 0);
});

test('a refused upload stops with the API\'s message and a hint; the task is not created; never the key', async () => {
	const refusals = [
		[403, { title: 'Not in your plan.', status: 403, code: 'feature_not_in_plan', feature: 'page.task_files' }, /page\.task_files/],
		[403, { title: 'Storage full.', status: 403, code: 'attachment_storage_full' }, /storage is full/],
		[400, { title: 'Type not allowed.', status: 400, code: 'attachment_type_not_allowed' }, /does not take this type/],
		[413, { title: 'Too large.', status: 413, code: 'attachment_too_large' }, /larger than/],
	];
	for (const [status, problem, hint] of refusals) {
		const ctx = filesContext({ routes: () => json(status, JSON.stringify(problem)) });
		await assert.rejects(node.execute.call(ctx), (e) => {
			assert.equal(e.constructor.name, 'NodeApiError');
			assert.equal(e.httpCode, String(status));
			assert.match(e.description, hint);
			assert.ok(!JSON.stringify(e).includes(API_KEY));
			return true;
		});
		assert.equal(ctx.calls.length, 1, problem.code);
	}
});

test('Create and Wait uploads first, waits, and the timeout output lists the files', async () => {
	const ctx = filesContext({ operation: 'sendAndWait', routes: uploadsThenCreate() });
	const [[item]] = await node.execute.call(ctx);
	assert.deepEqual(ctx.calls.map((c) => c.url.split('/v1/')[1]), ['attachments', 'tasks']);
	assert.deepEqual(ctx.calls[1].body.files, [staged.id]);
	assert.match(ctx.calls[1].body.callback_url, /webhook-waiting/);
	assert.equal(ctx.waits.length, 1);
	assert.equal(item.json.files[0].id, staged.id);
	assert.equal(item.json.callback_received, false);
});

test('Download Attachment downloads one of the task\'s own files', async () => {
	const resolved = fixture('api/get-resolved.json').response.body;
	const file = { id: staged.id, name: 'contract.pdf', size: 10, content_type: 'application/pdf', sha256: staged.sha256, url: 'x' };
	const ctx = fakeContext({
		params: { operation: 'downloadAttachment', taskId: resolved.id, attachmentId: staged.id, binaryPropertyName: 'data' },
		routes: (options) => (options.url.endsWith(`/attachments/${staged.id}`) ? json(200, Buffer.from('%PDF')) : json(200, { ...resolved, files: [file] })),
	});
	ctx.helpers.prepareBinaryData = async (buffer, fileName, mimeType) => ({ data: buffer.toString('base64'), fileName, mimeType });
	const [[item]] = await node.execute.call(ctx);
	assert.equal(item.binary.data.fileName, 'contract.pdf');
	assert.equal(item.binary.data.mimeType, 'application/pdf');
	assert.equal(item.json.id, staged.id);
});

test('when the create answer has its own files, the output keeps them (with url) instead of the uploads\' answers', async () => {
	const apiFiles = [{ id: staged.id, name: 'contract.pdf', size: 10, content_type: 'application/pdf', sha256: staged.sha256, url: 'u' }];
	for (const operation of ['create', 'sendAndWait']) {
		const ctx = filesContext({ operation, routes: uploadsThenCreate({ ...created, files: apiFiles }) });
		const [[item]] = await node.execute.call(ctx);
		assert.deepEqual(item.json.files, apiFiles, operation);
	}
});
