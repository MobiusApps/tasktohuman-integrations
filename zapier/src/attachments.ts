// The files a person sent with their answer (decision.attachments). Each file that is still there gets a `file`
// field: a dehydrated file that Zapier turns into the real file only when a later step uses it. The hydrator then
// downloads it with the connection's access token from GET /v1/tasks/{id}/attachments/{attachmentId}, built from the
// two ids (UUIDs only), never from the `url` in the data.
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

/** The task with a dehydrated `file` on each attachment that can still be downloaded. */
export function withFiles<T extends Task>(z: ZObject, task: T): T {
  const list = task.decision?.attachments;
  if (!Array.isArray(list) || list.length === 0 || typeof task.id !== 'string') return task;
  const attachments = (list as Attachment[]).map((attachment) => {
    if (attachment.removed === true || typeof attachment.id !== 'string') return attachment;
    const input: AttachmentInput = { task_id: task.id, attachment_id: attachment.id };
    if (typeof attachment.name === 'string') input.name = attachment.name;
    if (typeof attachment.content_type === 'string') input.content_type = attachment.content_type;
    return { ...attachment, file: z.dehydrateFile(attachmentFile, input) };
  });
  return { ...task, decision: { ...task.decision, attachments } } as T;
}
