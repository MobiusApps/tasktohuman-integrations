// The files of a task: those a person sent with their answer (decision.attachments) and those the task was created
// with (files). Each file that is still there gets a `file` field: a dehydrated file that Zapier turns into the real
// file only when a later step uses it. The hydrator then downloads it with the connection's access token from
// GET /v1/tasks/{id}/attachments/{attachmentId}, built from the two ids (UUIDs only), never from the `url` in the data.
// Files for a new task go the other way: uploadInputFiles downloads what Zapier hands over and uploads the bytes.
import type { Bundle, HttpRequestOptions, RawHttpResponse, ZObject } from 'zapier-platform-core';
import { baseUrl, failure, type Task } from './api.js';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** An id that goes into the download path: a UUID, or the step stops before any request. */
export function uuid(value: unknown, label: string, z: ZObject): string {
  const text = typeof value === 'string' ? value.trim() : '';
  if (!UUID.test(text)) throw new z.errors.HaltedError(`${label} is not a TaskToHuman ID (a UUID).`);
  return text;
}

/** What a dehydrated file carries: the two ids, and the name and type to give the file. */
export type AttachmentInput = { task_id: string; attachment_id: string; name?: string; content_type?: string };

/** The download answer, or the Zapier error for a refused one (a removed file and an unknown one say so). */
export async function fetchAttachment(z: ZObject, bundle: Bundle) {
  const taskId = uuid(bundle.inputData?.task_id, 'The task ID', z);
  const attachmentId = uuid(bundle.inputData?.attachment_id, 'The attachment ID', z);
  const request: HttpRequestOptions & { url: string; raw: true; throwForThrottlingEarly: boolean } = {
    url: `${baseUrl()}/v1/tasks/${taskId}/attachments/${attachmentId}`,
    method: 'GET',
    headers: { Accept: 'application/octet-stream, application/problem+json' },
    raw: true,
    skipThrowForStatus: true,
    // 429 goes through failure() like in api.ts, so the message names Retry-After the same way.
    throwForThrottlingEarly: false,
  };
  const response = await z.request(request);
  if (response.status >= 200 && response.status < 300) return response;

  let data: unknown = null;
  try {
    data = JSON.parse(await response.text());
  } catch {
    data = null;
  }
  if (response.status === 410) {
    throw new z.errors.HaltedError('This file was removed to fit the organization\'s storage allowance. The task and its decision are kept.');
  }
  if (response.status === 404) {
    throw new z.errors.HaltedError('File not found in this workspace and mode (a test connection sees only test tasks).');
  }
  throw failure(z, { status: response.status, data, header: (name) => response.getHeader(name) });
}

/** Zapier's limit on a stashed file's name, URI-encoded (core's ENCODED_FILENAME_MAX_LENGTH is 1000); with room to spare. */
export const MAX_ENCODED_NAME = 900;

/** A file name z.stashFile accepts: a long one is shortened, keeping its extension (as long as that is short). */
export function stashName(name: string): string {
  if (encodeURIComponent(name).length <= MAX_ENCODED_NAME) return name;
  const dot = name.lastIndexOf('.');
  const extension = dot > 0 && name.length - dot <= 16 ? name.slice(dot) : '';
  const budget = MAX_ENCODED_NAME - encodeURIComponent(extension).length;
  let base = '';
  for (const char of Array.from(extension ? name.slice(0, dot) : name)) {
    if (encodeURIComponent(base + char).length > budget) break;
    base += char;
  }
  return base + extension;
}

/** z.stashFile as core runs it: a raw response with a name and type (its published types allow only one argument then). */
type StashResponse = (input: RawHttpResponse, knownLength?: number, filename?: string, contentType?: string) => Promise<string>;

/**
 * The hydrator: downloads the file and hands the streamed response to Zapier (z.stashFile), named as the person named
 * it. Without a name or type, core reads them from the response's Content-Disposition and Content-Type.
 */
export async function attachmentFile(z: ZObject, bundle: Bundle) {
  // Downloaded (and refused) before z.stashFile asks Zapier for an upload slot.
  const response = await fetchAttachment(z, bundle);
  const text = (value: unknown) => (typeof value === 'string' && value !== '' ? value : undefined);
  const name = text(bundle.inputData?.name);
  const stash = z.stashFile as unknown as StashResponse;
  return stash(response, undefined, name === undefined ? undefined : stashName(name), text(bundle.inputData?.content_type));
}

interface Attachment {
  id?: unknown;
  name?: unknown;
  content_type?: unknown;
  removed?: unknown;
  [key: string]: unknown;
}

/** The list with a dehydrated `file` on each entry that can still be downloaded. */
function dehydrated(z: ZObject, taskId: string, list: Attachment[]): Attachment[] {
  return list.map((attachment) => {
    if (attachment.removed === true || typeof attachment.id !== 'string') return attachment;
    const input: AttachmentInput = { task_id: taskId, attachment_id: attachment.id };
    if (typeof attachment.name === 'string') input.name = attachment.name;
    if (typeof attachment.content_type === 'string') input.content_type = attachment.content_type;
    return { ...attachment, file: z.dehydrateFile(attachmentFile, input) };
  });
}

/** The task with a dehydrated `file` on each of its files and each attachment of its decision that can still be downloaded. */
export function withFiles<T extends Task>(z: ZObject, task: T): T {
  if (typeof task.id !== 'string') return task;
  let result: T = task;
  const files = task.files;
  if (Array.isArray(files) && files.length > 0) result = { ...result, files: dehydrated(z, task.id, files as Attachment[]) };
  const list = task.decision?.attachments;
  if (Array.isArray(list) && list.length > 0) {
    result = { ...result, decision: { ...task.decision, attachments: dehydrated(z, task.id, list as Attachment[]) } };
  }
  return result;
}

/** The most files a task takes (the API's limit, checked before anything is downloaded or uploaded). */
export const MAX_FILES = 10;

/** A staged file as POST /v1/attachments answers it. */
export interface StagedFile {
  id: string;
  name: string;
  size: number;
  content_type: string;
  sha256: string;
  expires_at?: string;
  [key: string]: unknown;
}

/** The file name from a Content-Disposition header (`filename*` first), else the URL's last path segment. */
export function inputFileName(disposition: string | undefined, url: string): string {
  if (disposition) {
    const extended = /(?:^|;)\s*filename\*\s*=\s*UTF-8''([^;\s]+)/i.exec(disposition);
    if (extended?.[1]) {
      try {
        return decodeURIComponent(extended[1]);
      } catch {
        // Not valid percent-encoding: fall back to the plain name.
      }
    }
    const plain = /(?:^|;)\s*filename\s*=\s*(?:"((?:[^"\\]|\\.)*)"|([^;\s]+))/i.exec(disposition);
    const name = plain?.[1] !== undefined ? plain[1].replace(/\\(.)/g, '$1') : plain?.[2];
    if (name) return name;
  }
  try {
    const last = new URL(url).pathname.split('/').filter(Boolean).pop();
    if (last) return decodeURIComponent(last);
  } catch {
    // Not a URL we can read a name from.
  }
  return 'file';
}

/** One part named `file`, as browsers encode it: the name in UTF-8 with `"`, CR and LF percent-encoded. */
export function multipart(fileName: string, content: Buffer): { body: Buffer; contentType: string } {
  const boundary = `tasktohuman-${Date.now().toString(36)}${Math.random().toString(36).slice(2)}`;
  const name = fileName.replace(/"/g, '%22').replace(/\r/g, '%0D').replace(/\n/g, '%0A');
  const head = `--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="${name}"\r\nContent-Type: application/octet-stream\r\n\r\n`;
  return {
    body: Buffer.concat([Buffer.from(head, 'utf8'), content, Buffer.from(`\r\n--${boundary}--\r\n`, 'utf8')]),
    contentType: `multipart/form-data; boundary=${boundary}`,
  };
}

/**
 * The Files input: each value is what Zapier hands over for a file field (a URL to the file). The app downloads the
 * bytes (TaskToHuman never fetches a URL) and uploads them (POST /v1/attachments), one at a time, and returns the
 * staged files. The connection's token goes only to TaskToHuman's own base URL (addHeaders), never to the file's host.
 */
export async function uploadInputFiles(z: ZObject, bundle: Bundle): Promise<StagedFile[]> {
  const raw = bundle.inputData?.files;
  const values = (Array.isArray(raw) ? raw : [raw]).filter((value) => typeof value === 'string' && value.trim() !== '') as string[];
  if (values.length > MAX_FILES) throw new z.errors.HaltedError(`A task takes at most ${MAX_FILES} files; Files has ${values.length}.`);
  const staged: StagedFile[] = [];
  for (const value of values) {
    const url = value.trim();
    if (!/^https?:\/\//i.test(url)) throw new z.errors.HaltedError('Files takes files (map a file field from an earlier step), not text.');
    const download = await z.request({ url, method: 'GET', raw: true, skipThrowForStatus: true });
    if (download.status < 200 || download.status >= 300) {
      throw new z.errors.HaltedError(`A file in Files could not be downloaded (HTTP ${download.status}).`);
    }
    const content = await download.buffer();
    const { body, contentType } = multipart(inputFileName(download.getHeader('content-disposition'), url), content);
    const request: HttpRequestOptions & { url: string; throwForThrottlingEarly: boolean } = {
      url: `${baseUrl()}/v1/attachments`,
      method: 'POST',
      headers: { 'Content-Type': contentType },
      body,
      skipThrowForStatus: true,
      throwForThrottlingEarly: false,
    };
    const response = await z.request(request);
    let data: unknown = null;
    try {
      data = response.content ? JSON.parse(response.content) : null;
    } catch {
      data = null;
    }
    if (response.status < 200 || response.status >= 300) {
      throw failure(z, { status: response.status, data, header: (name) => response.getHeader(name) });
    }
    const file = data as StagedFile;
    delete file.expires_at; // bound to the task now: it no longer expires
    staged.push(file);
  }
  return staged;
}
