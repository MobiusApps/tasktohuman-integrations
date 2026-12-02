// Download Attachment: the task read, then the file as n8n binary data; ids checked before any request.
import assert from 'node:assert/strict';
import { test } from 'node:test';

import { API_KEY, fakeContext, fixture, json, load } from './helpers.mjs';

const { TaskToHuman } = load('nodes/TaskToHuman/TaskToHuman.node.js');
const { dispositionFilename } = load('nodes/TaskToHuman/shared/api.js');
const node = new TaskToHuman();
const resolved = fixture('api/get-resolved.json').response.body;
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
const withFiles = (list) => ({ ...resolved, decision: { ...resolved.decision, attachments: list } });
const bytes = Buffer.from('JPEG!');

/** A fake context for the operation, with n8n's prepareBinaryData recorded. */
function downloadContext({ params = {}, routes, continueOnFail = false } = {}) {
	const ctx = fakeContext({
		params: { operation: 'downloadAttachment', taskId: TASK, attachmentId: FILE, binaryPropertyName: 'data', ...params },
		routes,
		continueOnFail,
	});
	ctx.prepared = [];
	ctx.helpers.prepareBinaryData = async (buffer, fileName, mimeType) => {
		ctx.prepared.push({ buffer, fileName, mimeType });
		return { data: buffer.toString('base64'), fileName, mimeType: mimeType ?? 'application/octet-stream' };
	};
	return ctx;
}

const fileRoute = (taskBody = withFiles([attachment()]), file = json(200, bytes, { 'content-disposition': 'attachment; filename=other.bin' })) =>
	(options) => (options.url.endsWith('/attachments/' + FILE) ? file : json(200, taskBody));

test('the operation and its fields are in the description', () => {
	const operation = node.description.properties.find((p) => p.name === 'operation');
	assert.ok(operation.options.some((o) => o.value === 'downloadAttachment' && o.name === 'Download Attachment'));
	const field = (name) => node.description.properties.find((p) => p.name === name);
	assert.deepEqual(field('attachmentId').displayOptions.show.operation, ['downloadAttachment']);
	assert.ok(field('taskId').displayOptions.show.operation.includes('downloadAttachment'));
	assert.equal(field('binaryPropertyName').default, 'data');
	assert.equal(field('binaryPropertyName').displayName, 'Put Output File in Field');
});

test('reads the task, then downloads the file by the two ids; binary with the name and type of the metadata', async () => {
	const ctx = downloadContext({ routes: fileRoute() });
	const [[item]] = await node.execute.call(ctx);
	assert.deepEqual(ctx.calls.map((c) => `${c.method} ${c.url}`), [
		`GET https://api.example.test/v1/tasks/${TASK}`,
		`GET https://api.example.test/v1/tasks/${TASK}/attachments/${FILE}`,
	]);
	const download = ctx.calls[1];
	assert.equal(download.credentialType, 'taskToHumanApi', 'the credential adds the key');
	assert.equal(download.encoding, 'arraybuffer');
	assert.equal(download.json, false);
	assert.equal(download.headers.Accept, 'application/octet-stream, application/problem+json');
	assert.deepEqual(ctx.prepared, [{ buffer: bytes, fileName: 'damage.jpg', mimeType: 'image/jpeg' }]);
	assert.equal(item.binary.data.fileName, 'damage.jpg');
	assert.equal(item.json.id, FILE);
	assert.equal(item.json.task_id, TASK);
	assert.equal(item.json.sha256, 'a'.repeat(64));
	assert.deepEqual(item.pairedItem, { item: 0 });
	assert.ok(!JSON.stringify(item.json).includes(API_KEY));
});

test('Put Output File in Field names the binary property; an ArrayBuffer body works too', async () => {
	const arrayBuffer = bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength);
	const ctx = downloadContext({ params: { binaryPropertyName: 'photo' }, routes: fileRoute(undefined, json(200, arrayBuffer)) });
	const [[item]] = await node.execute.call(ctx);
	assert.deepEqual(Object.keys(item.binary), ['photo']);
	assert.deepEqual(ctx.prepared[0].buffer, bytes);
});

test('without a name in the metadata, the name of Content-Disposition (filename* first)', async () => {
	const file = json(200, bytes, { 'content-disposition': "attachment; filename=fallback.jpg; filename*=UTF-8''f%C3%B3to.jpg" });
	const ctx = downloadContext({ routes: fileRoute(withFiles([attachment({ name: '', content_type: '' })]), file) });
	await node.execute.call(ctx);
	assert.deepEqual(ctx.prepared[0], { buffer: bytes, fileName: 'fóto.jpg', mimeType: undefined });
	assert.equal(dispositionFilename({ 'Content-Disposition': 'attachment; filename="a \\"b\\".pdf"' }), 'a "b".pdf');
	assert.equal(dispositionFilename({}), undefined);
});

test('a malformed id, a URL or a path instead of an id is refused before any request', async () => {
	const bad = [
		{ taskId: '' },
		{ taskId: 'not-a-uuid' },
		{ taskId: `${TASK}/attachments/${FILE}` },
		{ attachmentId: `https://evil.example.test/v1/tasks/${TASK}/attachments/${FILE}` },
		{ attachmentId: `../../${FILE}` },
		{ attachmentId: `${FILE}?x=1` },
		{ attachmentId: 42 },
	];
	for (const params of bad) {
		const ctx = downloadContext({ params, routes: fileRoute() });
		await assert.rejects(
			node.execute.call(ctx),
			(e) => e.constructor.name === 'NodeOperationError' && /is not a TaskToHuman ID \(a UUID\)/.test(e.message),
			JSON.stringify(params),
		);
		assert.equal(ctx.calls.length, 0, JSON.stringify(params));
	}
});

test('an attachment id that is not one of the task\'s files stops before the download', async () => {
	const ctx = downloadContext({ routes: fileRoute(resolved) });
	await assert.rejects(node.execute.call(ctx), /no file with that Attachment ID/);
	assert.equal(ctx.calls.length, 1);
});

test('a removed file (410) and an unknown one (404) stop with the API\'s message and a hint; never the key', async () => {
	const removed = json(410, { title: 'Gone', status: 410, code: 'attachment_removed' });
	const ctx = downloadContext({ routes: fileRoute(undefined, { ...removed, body: Buffer.from(JSON.stringify(removed.body)) }) });
	await assert.rejects(node.execute.call(ctx), (e) => {
		assert.equal(e.constructor.name, 'NodeApiError');
		assert.equal(e.httpCode, '410');
		assert.match(e.description, /removed to fit the organization's storage allowance/);
		assert.ok(!JSON.stringify(e).includes(API_KEY));
		return true;
	});

	const notFound = downloadContext({ routes: () => json(404, { title: 'Not found', status: 404, code: 'not_found' }) });
	await assert.rejects(node.execute.call(notFound), (e) => e.httpCode === '404' && /workspace/.test(e.description));
	assert.equal(notFound.calls.length, 1, 'an unknown task stops at the task read');
});

test('Continue On Fail: the item carries error, code and status', async () => {
	const gone = { title: 'Gone', status: 410, code: 'attachment_removed' };
	const ctx = downloadContext({ continueOnFail: true, routes: fileRoute(undefined, json(410, Buffer.from(JSON.stringify(gone)))) });
	const [[item]] = await node.execute.call(ctx);
	assert.deepEqual(item.json, { error: 'Gone', status: 410, code: 'attachment_removed' });
});
