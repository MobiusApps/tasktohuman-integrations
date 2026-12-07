// Create Task: POST /v1/tasks with the chosen type's fields, the people of its open steps and the options. Returns
// the created task at once.
import { defineCreate, type Bundle, type ZObject } from 'zapier-platform-core';
import { send, failure, type Task } from '../api.js';
import { uploadInputFiles, withFiles } from '../attachments.js';
import { buildCreateBody, idempotencyHeaders, taskTypeChoices, taskTypeInputFields } from '../fields.js';
import { createdTask, taskFileOutputFields, taskOutputFields } from '../samples.js';

export const taskTypeInput = {
  key: 'task_type',
  label: 'Task Type',
  required: true,
  altersDynamicFields: true,
  choices: { perform: taskTypeChoices },
  helpText: 'The kind of task to create. Its fields appear below once you choose it.',
};

export const titleInput = {
  key: 'title',
  label: 'Title',
  required: false,
  helpText: 'Shown in notifications. Keep sensitive data out of it.',
};

export const deadlineInput = {
  key: 'deadline_minutes',
  label: 'Deadline (Minutes)',
  type: 'integer' as const,
  required: false,
  helpText: 'Minutes until the task type\'s default action applies. Empty: the task type\'s deadline.',
};

export const urgentInput = {
  key: 'urgent',
  label: 'Urgent',
  type: 'boolean' as const,
  required: false,
  helpText: 'Marks the task as urgent.',
};

export const callbackInput = {
  key: 'callback_url',
  label: 'Callback URL',
  required: false,
  helpText: 'A public https address that receives the decision.',
};

export const filesInput = {
  key: 'files',
  label: 'Files',
  type: 'file' as const,
  list: true,
  required: false,
  helpText: 'Up to 10 files for the people answering to download. Needs a Team or Agency plan.',
};

export const idempotencyInput = {
  key: 'idempotency_key',
  label: 'Idempotency Key',
  required: false,
  helpText: 'A unique value, such as an order ID, that prevents duplicate tasks.',
};

/**
 * POST /v1/tasks, after uploading the Files input (POST /v1/attachments) and naming them in `files`; the task with
 * `replayed: true` when the Idempotency Key returned an earlier task, and `files` (each with a dehydrated `file`) when
 * it was created with files: the create answer's own, or else those the uploads answered. `conflictMessage` replaces the usual message for
 * 409 idempotency_conflict. The API matches a repeated request by the files' content and names, not their ids, so a
 * replayed run uploads again and still gets the one task.
 */
export async function createTaskRequest(z: ZObject, bundle: Bundle, body: Record<string, unknown>, conflictMessage?: string) {
  const files = await uploadInputFiles(z, bundle);
  if (files.length > 0) body.files = files.map((file) => file.id);
  const response = await send(z, 'POST', '/v1/tasks', { body, headers: idempotencyHeaders(bundle) });
  const code = (response.data as { code?: unknown } | null)?.code;
  if (conflictMessage && response.status === 409 && code === 'idempotency_conflict') {
    throw new z.errors.HaltedError(conflictMessage);
  }
  if (response.status < 200 || response.status >= 300) throw failure(z, response);
  const task = { ...(response.data as Task), replayed: response.header('idempotent-replayed') === 'true' };
  // The API's own `files` when the answer has them; else the uploads' answers (an API that leaves them out of create).
  return withFiles(z, Array.isArray((response.data as Task).files) || files.length === 0 ? task : { ...task, files });
}

export async function perform(z: ZObject, bundle: Bundle) {
  return createTaskRequest(z, bundle, buildCreateBody(bundle));
}

export const createTask = defineCreate({
  key: 'create_task',
  noun: 'Task',
  display: {
    label: 'Create Task',
    description: 'Creates a task for a person and returns at once.',
  },
  operation: {
    inputFields: [
      taskTypeInput,
      titleInput,
      taskTypeInputFields,
      deadlineInput,
      urgentInput,
      filesInput,
      callbackInput,
      idempotencyInput,
    ],
    perform,
    sample: { ...createdTask, replayed: false },
    outputFields: [...taskOutputFields, ...taskFileOutputFields, { key: 'replayed', label: 'Returned an Earlier Task', type: 'boolean' as const }],
  },
});
